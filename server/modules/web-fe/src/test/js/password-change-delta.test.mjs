// Flow tests for the password change: the sentences shown after a change request was sent, and the row ceiling,
// which is asked before the change request. The flow runs with fakes for the key work and the change net, except
// where a test names a real module: the row step on the real rows module, and the list and change nets over a fake
// fetch in the last test. Derive and bootstrap are fakes here, so no key work is timed.
import test from 'node:test';
import assert from 'node:assert/strict';
import { createPasswordChange } from '../../main/resources/web/js/password-change.js';
import { createPasswordChangeNet } from '../../main/resources/web/js/password-change-net.js';
import { createRowRekey, decodeRowFrame, encodeRowFrame } from '../../main/resources/web/js/password-change-rows.js';
import { createTranscriptionsNet } from '../../main/resources/web/js/transcriptions-net.js';
import { isStrictBody } from '../../main/resources/web/js/conversion-encrypt.js';
import { checkPassword } from '../../main/resources/web/js/register-policy.js';
import { MESSAGES } from '../../main/resources/web/js/password-change-words.js';
import { encodeBase64Padded, wipeBytes } from '../../main/resources/web/js/signin-link.js';
import { DEK, CLIENT_A, rowOf } from './transcriptions-fixtures.mjs';

const BASE = 'https://breaker.example';
const TOKEN = 'session sample text';
const USER = 'sample.user';
const OLD_TEXT = 'old sample phrase';
const NEW_TEXT = 'new sample phrase';
const OLD_VERSION = 3;
// The page cap of the row step, plus one page: the list answers more after every page, the last one included.
const PAGES_PAST_THE_CAP = 1001;
const KDF_WIRE = { memory_kib: 65536, iterations: 3, parallelism: 1 };
const NO_ROWS = { converted: 0, skipped: 0, failed: 0, listFailed: false, signedOut: false };

// Bytes from a short seed: byte i is (base + i) mod 256.
function ramp(base, size) {
  return Uint8Array.from({ length: size }, (_, i) => (base + i) & 255);
}

function saltBody() {
  return { salt: encodeBase64Padded(ramp(0x30, 16)), kdf_version: 1, kdf_params: KDF_WIRE };
}

function reply(status, body) {
  const text = JSON.stringify(body);
  return { status, text: async () => text, json: async () => JSON.parse(text) };
}

// The neighbours of the flow as fakes. The change net answers changeAnswer, or throws when it is 'throw'. Every
// change request is pushed to events.
function depsOf({ events, rows, changeAnswer = { status: 200, body: { key_version: 4 } } }) {
  return {
    net: {
      salt: async () => ({ status: 200, body: saltBody() }),
      changePassword: async () => {
        events.push('change');
        if (changeAnswer === 'throw') throw new Error('sample');
        return changeAnswer;
      },
    },
    rows,
    derive: async () => ({ kek: ramp(0x10, 32), verifier: ramp(0x50, 32) }),
    bootstrap: async () => ({
      dek: ramp(0x80, 32), boxPrivkey: ramp(0x90, 32), boxPubkey: ramp(0xa0, 32),
      wrappedDek: ramp(0xb0, 60), wrappedBoxPrivkey: ramp(0xf0, 60),
    }),
    randomBytes: () => ramp(0x60, 16),
    checkPassword,
    wrapPrevious: async () => ramp(0xc0, 60),
    wipe: wipeBytes,
  };
}

// The row step as a fake: its preflight answers the given status, and both calls are pushed to events.
function fakeRows(events, preflightStatus = 'ok') {
  return {
    preflight: async () => { events.push('preflight'); return { status: preflightStatus }; },
    run: async () => { events.push('rows'); return NO_ROWS; },
  };
}

function changeWith(deps) {
  return createPasswordChange(deps).run({
    token: TOKEN, username: USER, oldDek: Uint8Array.from(DEK), oldVersion: OLD_VERSION, oldText: OLD_TEXT, newText: NEW_TEXT,
  });
}

// The sentence of an outcome that can follow a sent change request: it says the password may or may not have gone
// through, and it does not say the password was not changed.
function assertMayHaveGone(key) {
  assert.match(MESSAGES[key], /may or may not have gone through/, key + ' does not say it may or may not have gone through');
  assert.doesNotMatch(MESSAGES[key], /not changed|nothing was changed/i, key + ' says the password was not changed');
}

test('a change request that throws answers network after it was sent, and the sentence says it may have gone through', async () => {
  const events = [];
  const outcome = await changeWith(depsOf({ events, rows: fakeRows(events), changeAnswer: 'throw' }));
  assert.equal(outcome, 'network');
  assert.deepEqual(events, ['preflight', 'change'], 'the change request was sent');
  assertMayHaveGone(outcome);
});

test('a change answer that is not a listed one answers server_error after it was sent, and the sentence says it may have gone through', async () => {
  const events = [];
  const outcome = await changeWith(depsOf({ events, rows: fakeRows(events), changeAnswer: { status: 500, body: null } }));
  assert.equal(outcome, 'server_error');
  assert.deepEqual(events, ['preflight', 'change'], 'the change request was sent');
  assertMayHaveGone(outcome);
});

test('a preflight answer of too_many sends no change request and answers too_many_rows', async () => {
  const events = [];
  const outcome = await changeWith(depsOf({ events, rows: fakeRows(events, 'too_many') }));
  assert.equal(outcome, 'too_many_rows');
  assert.deepEqual(events, ['preflight'], 'no change request and no row step');
});

test('a preflight that is signed out, failed or thrown stops the run before the change request', async () => {
  for (const [status, expected] of [['signed_out', 'signed_out'], ['list_failed', 'unavailable']]) {
    const events = [];
    const outcome = await changeWith(depsOf({ events, rows: fakeRows(events, status) }));
    assert.equal(outcome, expected, status);
    assert.deepEqual(events, ['preflight'], status + ': a change request was sent');
  }
  const events = [];
  const thrown = { preflight: async () => { events.push('preflight'); throw new Error('sample'); }, run: async () => NO_ROWS };
  assert.equal(await changeWith(depsOf({ events, rows: thrown })), 'unavailable');
  assert.deepEqual(events, ['preflight'], 'a change request was sent after a thrown preflight');
});

// The row step on the real rows module. The list and the upload are recorded in the order they are called.
function recordedRows(events, pages) {
  return createRowRekey({
    listPage: async (token, since) => {
      events.push('list');
      return pages[since === null ? 'first' : since];
    },
    upload: async () => {
      events.push('upload');
      return 'CONFIRMED';
    },
    decodeFrame: decodeRowFrame,
    encodeFrame: encodeRowFrame,
    strict: isStrictBody,
  });
}

test('the call order is the preflight list, then the change request, then the list for the rows, then the upload', async () => {
  const events = [];
  const row = rowOf({ clientId: CLIENT_A, keyVersion: OLD_VERSION, text: 'one row' });
  const pages = { first: { status: 200, body: { items: [row], more: false, next: null } } };
  const outcome = await changeWith(depsOf({ events, rows: recordedRows(events, pages) }));
  assert.equal(outcome, 'changed');
  assert.deepEqual(events, ['list', 'change', 'list', 'upload']);
});

test('over the ceiling the sequence has zero change requests and zero uploads, and the outcome is too_many_rows', async () => {
  const events = [];
  let lists = 0;
  const endless = createRowRekey({
    listPage: async () => {
      lists += 1;
      events.push('list');
      return { status: 200, body: { items: [], more: true, next: 'more-' + lists } };
    },
    upload: async () => {
      events.push('upload');
      return 'CONFIRMED';
    },
    decodeFrame: decodeRowFrame,
    encodeFrame: encodeRowFrame,
    strict: isStrictBody,
  });
  const outcome = await changeWith(depsOf({ events, rows: endless }));
  assert.equal(outcome, 'too_many_rows');
  assert.equal(lists, 1000, 'the preflight reads up to the page cap and no further');
  assert.deepEqual(events, new Array(1000).fill('list'), 'only list calls: no change request and no upload');
});

// A fake fetch for the real list net and the real change net. The list has PAGES_PAST_THE_CAP pages, each with more
// except the last; a change request is counted.
function capServer() {
  const server = { posts: [], lists: 0 };
  server.fetch = async (url, init) => {
    const u = new URL(url);
    if (u.pathname === '/v1/auth/salt') return reply(200, saltBody());
    if (init.headers.Authorization !== 'Bearer ' + TOKEN) return reply(401, { message: 'Invalid or missing user session token' });
    if (u.pathname === '/v1/auth/change-password') {
      server.posts.push(url);
      return reply(200, { key_version: 4 });
    }
    if (u.pathname === '/v1/transcriptions') {
      server.lists += 1;
      const since = u.searchParams.get('since');
      const index = since === null ? 1 : Number(since.slice(1)) + 1;
      const more = index < PAGES_PAST_THE_CAP;
      return reply(200, { items: [], more, next: more ? 'c' + index : null });
    }
    return reply(404, { message: 'no such route' });
  };
  return server;
}

test('a list of cap plus one pages, read through the real list net, makes zero requests to the change route', async () => {
  const server = capServer();
  const rows = createRowRekey({
    listPage: createTranscriptionsNet({ baseUrl: BASE, fetchFn: server.fetch }).listTranscriptions,
    upload: async () => { throw new Error('no upload may run past the ceiling'); },
    decodeFrame: decodeRowFrame,
    encodeFrame: encodeRowFrame,
    strict: isStrictBody,
  });
  const deps = { ...depsOf({ events: [], rows }), net: createPasswordChangeNet({ baseUrl: BASE, fetchFn: server.fetch }) };
  const outcome = await changeWith(deps);
  assert.equal(outcome, 'too_many_rows');
  assert.equal(server.lists, 1000, 'the preflight reads up to the page cap and no further');
  assert.deepEqual(server.posts, [], 'zero requests to the change route');
});
