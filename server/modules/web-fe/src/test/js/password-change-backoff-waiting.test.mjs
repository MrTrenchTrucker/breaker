// Tests for the waiting line of the password change. While a backoff wait runs, the status line of the form shows
// the waiting sentence and the submit button is disabled. When the wait ends, the line is cleared. The wait is a
// deferred promise that the test releases, so no test waits in real time.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { mountPasswordChangeSection } from '../../main/resources/web/js/password-change-mount.js';
import { MESSAGES as WORDS, WAITING_SENTENCE } from '../../main/resources/web/js/password-change-words.js';
import { encodeBase64Padded } from '../../main/resources/web/js/signin-link.js';
import { KEK, VERIFIER } from './signin-fixtures.mjs';
import { CLIENT_A, DEK, rowOf } from './transcriptions-fixtures.mjs';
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
const PRINTABLE_ASCII = /^[\x20-\x7e]+$/;
const DIGIT = /[0-9]/;
const JS_DIR = new URL('../../main/resources/web/js/', import.meta.url);
const FRAGMENT = 'before trying again';

// A rate-limited answer from the server: a too-many-requests status with the given Retry-After header, or none.
function response429(retryAfter) {
  return { status: 429, headers: { get: (name) => (name === 'Retry-After' ? retryAfter : null) }, text: async () => '' };
}

// The answer of a confirmed upload: a no-content status with no body.
const NO_CONTENT = { status: 204, headers: { get: () => null }, text: async () => '' };

function reply(status, body) {
  const text = body === undefined ? '' : JSON.stringify(body);
  return { status, text: async () => text, json: async () => JSON.parse(text) };
}

// The server: the salt, the change, one listed row, and the upload answers in order, then no-content.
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

function sessionWith(live) {
  return {
    getToken: () => TOKEN,
    username: () => USER,
    dek: () => live,
    keyVersion: () => OLD_VERSION,
  };
}

// Mounts the section with the given sync answers and wait, and returns the parts the tests drive and read.
function mountSection(syncReplies, wait) {
  globalThis.document = fakeDocument();
  const server = serverFor(syncReplies);
  const root = fakeElement('div');
  const ui = { server, ended: 0 };
  mountPasswordChangeSection(root, {
    session: sessionWith(Uint8Array.from(DEK)),
    fetchFn: server.fetch,
    crypto: fakeCrypto,
    onSignedOut: () => { ui.ended += 1; },
    document: globalThis.document,
    wait,
  });
  const nodes = walk(root);
  const byId = (id) => nodes.find((el) => el.getAttribute('id') === id);
  ui.form = nodes.find((el) => el.tag === 'form');
  ui.button = nodes.find((el) => el.tag === 'button');
  ui.status = nodes.find((el) => el.getAttribute('role') === 'status');
  ui.fields = { current: byId('password-change-current'), next: byId('password-change-new'), repeat: byId('password-change-repeat') };
  return ui;
}

function submit(ui) {
  ui.fields.current.value = OLD_TEXT;
  ui.fields.next.value = NEW_TEXT;
  ui.fields.repeat.value = NEW_TEXT;
  return ui.form.fire('submit');
}

// A wait that does not end until the test releases it. It records each argument, and resolves startedPromise when
// the first wait begins, so the test can look at the page while the wait runs.
function deferredWait() {
  const waits = [];
  let release = null;
  let markStarted = null;
  const startedPromise = new Promise((resolve) => { markStarted = resolve; });
  const wait = (ms) => {
    waits.push(ms);
    markStarted();
    return new Promise((resolve) => { release = resolve; });
  };
  return { wait, waits, startedPromise, release: () => release() };
}

// The paths, under the web js folder, of every file that holds the fragment, sorted.
function filesWith(fragment) {
  const hits = [];
  const scanDir = (dir, prefix) => {
    for (const entry of readdirSync(dir, { withFileTypes: true })) {
      const name = prefix + entry.name;
      if (entry.isDirectory()) scanDir(new URL(entry.name + '/', dir), name + '/');
      else if (readFileSync(new URL(entry.name, dir), 'utf8').includes(fragment)) hits.push(name);
    }
  };
  scanDir(JS_DIR, '');
  return hits.sort();
}

test('while a backoff wait is pending, the status line shows the waiting sentence and the submit button is disabled', async () => {
  const pause = deferredWait();
  const ui = mountSection([response429('7')], pause.wait);
  const pending = submit(ui);
  await pause.startedPromise;
  assert.equal(ui.status.text, WAITING_SENTENCE, 'the status line does not show the waiting sentence');
  assert.equal(ui.button.disabled, true, 'the submit button is enabled during the wait');
  pause.release();
  await pending;
  assert.deepEqual(pause.waits, [7000]);
});

test('after the wait ends the waiting sentence is cleared, and the run then ends in the changed outcome', async () => {
  const pause = deferredWait();
  const ui = mountSection([response429('7')], pause.wait);
  const pending = submit(ui);
  await pause.startedPromise;
  pause.release();
  await pending;
  assert.notEqual(ui.status.text, WAITING_SENTENCE, 'the waiting sentence is still shown after the wait');
  assert.deepEqual(ui.status.writes, [WAITING_SENTENCE, '', WORDS.changed]);
  assert.equal(ui.button.disabled, false);
});

test('the waiting sentence is one line of plain printable ASCII with no digit', () => {
  assert.equal(typeof WAITING_SENTENCE, 'string');
  assert.ok(WAITING_SENTENCE.length > 0, 'the waiting sentence is empty');
  assert.match(WAITING_SENTENCE, PRINTABLE_ASCII);
  assert.doesNotMatch(WAITING_SENTENCE, DIGIT);
});

test('the waiting sentence is written in one place only: the words file holds the fragment and no other file does', () => {
  assert.deepEqual(filesWith(FRAGMENT), ['password-change-words.js']);
});

test('with no rate-limited answer the waiting sentence is never shown and no wait is made', async () => {
  let waited = 0;
  const ui = mountSection([], async () => { waited += 1; });
  await submit(ui);
  assert.equal(waited, 0, 'no wait is made with no rate-limited answer');
  assert.equal(ui.status.writes.includes(WAITING_SENTENCE), false, 'the waiting sentence is not shown with no wait');
  assert.equal(ui.status.text, WORDS.changed);
});
