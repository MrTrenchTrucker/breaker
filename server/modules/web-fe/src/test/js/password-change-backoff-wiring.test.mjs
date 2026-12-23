// Tests for the backoff wiring. The row step resets an upload that has a reset method, once at the start of a run.
// The real record upload, the backoff and the row step run together over a fake fetch, and the wait is a fake that
// records its argument. The mount tests run the real flow from the settings section, and check the status the person
// sees. No test waits in real time.
import test from 'node:test';
import assert from 'node:assert/strict';
import { createRowRekey, decodeRowFrame, encodeRowFrame } from '../../main/resources/web/js/password-change-rows.js';
import { createRecordUpload } from '../../main/resources/web/js/conversion-upload.js';
import { createBackoffUpload, MAX_ATTEMPTS } from '../../main/resources/web/js/password-change-backoff.js';
import { isStrictBody } from '../../main/resources/web/js/conversion-encrypt.js';
import { mountPasswordChangeSection } from '../../main/resources/web/js/password-change-mount.js';
import { MESSAGES as WORDS } from '../../main/resources/web/js/password-change-words.js';
import { encodeBase64Padded } from '../../main/resources/web/js/signin-link.js';
import { KEK, VERIFIER } from './signin-fixtures.mjs';
import { CLIENT_A, CLIENT_B, DEK, OTHER_DEK, rowOf } from './transcriptions-fixtures.mjs';
import { fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';

const BASE = 'https://example.test';
const TOKEN = 'session sample text';
const USER = 'account one';
const OLD_TEXT = 'old sample phrase';
const NEW_TEXT = 'new sample phrase';
const OLD_VERSION = 3;
const SALT = Uint8Array.from({ length: 16 }, (_, i) => 0x30 + i);
const KDF_WIRE = { memory_kib: 65536, iterations: 3, parallelism: 1 };
const fakeCrypto = { derive: async () => ({ kek: Uint8Array.from(KEK), verifier: Uint8Array.from(VERIFIER) }) };

// A rate-limited answer from the server: a 429 with the given Retry-After header, or none.
function response429(retryAfter) {
  return { status: 429, headers: { get: (name) => (name === 'Retry-After' ? retryAfter : null) }, text: async () => '' };
}

// The answer of a confirmed upload: a 204 with no body.
const NO_CONTENT = { status: 204, headers: { get: () => null }, text: async () => '' };

// The real record upload over a fake fetch. The fetch answers the list in order, then 204 for every later call.
function uploadAnswering(list) {
  let index = 0;
  const fetchFn = async () => {
    const answer = index < list.length ? list[index] : NO_CONTENT;
    index += 1;
    return answer;
  };
  return createRecordUpload({ baseUrl: 'https://example.test', fetchFn, getToken: () => 'tok-abc' });
}

// The row step over the given rows, with the given upload.
function runOf(upload, items) {
  const rekey = createRowRekey({
    listPage: async () => ({ status: 200, body: { items, more: false, next: null } }),
    upload,
    decodeFrame: decodeRowFrame,
    encodeFrame: encodeRowFrame,
    strict: isStrictBody,
  });
  return rekey.run({ token: 'tok-abc', oldDek: DEK, newDek: OTHER_DEK, oldVersion: 1, newVersion: 2 });
}

test('the row step calls reset once at the start of a run, before the first upload', async () => {
  const events = [];
  const upload = async () => { events.push('upload'); return 'CONFIRMED'; };
  upload.reset = () => { events.push('reset'); };
  const items = [
    rowOf({ clientId: CLIENT_A, keyVersion: 1, text: 'first row' }),
    rowOf({ clientId: CLIENT_B, keyVersion: 1, text: 'second row' }),
  ];
  const result = await runOf(upload, items);
  assert.equal(result.converted, 2);
  assert.deepEqual(events, ['reset', 'upload', 'upload']);
});

test('an upload without a reset method still converts every row', async () => {
  const items = [
    rowOf({ clientId: CLIENT_A, keyVersion: 1, text: 'first row' }),
    rowOf({ clientId: CLIENT_B, keyVersion: 1, text: 'second row' }),
  ];
  const result = await runOf(async () => 'CONFIRMED', items);
  assert.equal(result.converted, 2);
  assert.equal(result.failed, 0);
});

test('a 429 with Retry-After 7, then a confirmed retry, counts the row converted and waits 7000 ms', async () => {
  const waits = [];
  const upload = createBackoffUpload({
    upload: uploadAnswering([response429('7')]),
    wait: async (ms) => { waits.push(ms); },
  });
  const result = await runOf(upload, [rowOf({ clientId: CLIENT_A, keyVersion: 1, text: 'first row' })]);
  assert.equal(result.converted, 1);
  assert.equal(result.failed, 0);
  assert.deepEqual(waits, [7000]);
});

test('a 429 that never clears counts the row failed, not converted, after MAX_ATTEMPTS tries and the schedule waits', async () => {
  const waits = [];
  const upload = createBackoffUpload({
    upload: uploadAnswering(Array(MAX_ATTEMPTS).fill(response429(null))),
    wait: async (ms) => { waits.push(ms); },
  });
  const result = await runOf(upload, [rowOf({ clientId: CLIENT_A, keyVersion: 1, text: 'first row' })]);
  assert.equal(result.listFailed, false);
  assert.equal(result.converted, 0);
  assert.equal(result.failed, 1);
  assert.deepEqual(waits, [2000, 4000, 8000, 16000]);
});

// The mount harness. The server answers the salt, the change, the list and the upload, and counts the uploads.
function reply(status, body) {
  const text = body === undefined ? '' : JSON.stringify(body);
  return { status, text: async () => text, json: async () => JSON.parse(text) };
}

function serverFor(syncReplies) {
  const server = { uploads: 0 };
  server.fetch = async (url) => {
    const u = new URL(url, BASE);
    if (u.pathname === '/v1/auth/salt') {
      return reply(200, { salt: encodeBase64Padded(SALT), kdf_version: 1, kdf_params: KDF_WIRE });
    }
    if (u.pathname === '/v1/sync/pending-sealed') return reply(200, []);
    if (u.pathname === '/v1/auth/change-password') return reply(200, { key_version: OLD_VERSION + 1 });
    if (u.pathname === '/v1/transcriptions') {
      return reply(200, { items: [rowOf({ clientId: CLIENT_A, keyVersion: OLD_VERSION, text: 'first row' })], more: false, next: null });
    }
    if (u.pathname === '/v1/sync') {
      server.uploads += 1;
      return syncReplies.length > 0 ? syncReplies.shift() : NO_CONTENT;
    }
    return reply(404, { message: 'no such route' });
  };
  return server;
}

function sessionWith() {
  const live = Uint8Array.from(DEK);
  return {
    getToken: () => TOKEN,
    username: () => USER,
    dek: () => live,
    keyVersion: () => OLD_VERSION,
  };
}

// Mounts the section with the given sync answers and wait, then returns the server, the status and the end count.
function mountSection(syncReplies, wait) {
  globalThis.document = fakeDocument();
  const server = serverFor(syncReplies);
  const root = fakeElement('div');
  const ui = { server, ended: 0 };
  mountPasswordChangeSection(root, {
    session: sessionWith(),
    fetchFn: server.fetch,
    crypto: fakeCrypto,
    onSignedOut: () => { ui.ended += 1; },
    document: globalThis.document,
    wait,
  });
  const nodes = walk(root);
  const byId = (id) => nodes.find((el) => el.getAttribute('id') === id);
  ui.form = nodes.find((el) => el.tag === 'form');
  ui.status = nodes.find((el) => el.getAttribute('role') === 'status');
  ui.fields = { current: byId('password-change-current'), next: byId('password-change-new'), repeat: byId('password-change-repeat') };
  return ui;
}

async function submit(ui) {
  ui.fields.current.value = OLD_TEXT;
  ui.fields.next.value = NEW_TEXT;
  ui.fields.repeat.value = NEW_TEXT;
  await ui.form.fire('submit');
}

test('through the mount, a 429 with Retry-After 7 then a confirmed retry ends in the changed outcome after one 7000 ms wait', async () => {
  const waits = [];
  const ui = mountSection([response429('7')], async (ms) => { waits.push(ms); });
  await submit(ui);
  assert.equal(ui.status.text, WORDS.changed);
  assert.deepEqual(waits, [7000]);
  assert.equal(ui.ended, 1, 'the session is not ended once after the change');
});

test('through the mount, a 429 that never clears ends in changed_rows_pending after MAX_ATTEMPTS uploads and the schedule waits', async () => {
  const waits = [];
  const ui = mountSection(Array(MAX_ATTEMPTS).fill(response429(null)), async (ms) => { waits.push(ms); });
  await submit(ui);
  assert.equal(ui.server.uploads, MAX_ATTEMPTS, 'the row is not tried exactly MAX_ATTEMPTS times');
  assert.deepEqual(waits, [2000, 4000, 8000, 16000]);
  assert.equal(ui.status.text, WORDS.changed_rows_pending);
  assert.equal(ui.ended, 1, 'the session is not ended once after the change');
});
