// Tests for the password change section on the settings page: the form, the session it reads, the end of the
// session after a committed change, the signed-out case, and one token on every request of a run. The server is a
// fake that keeps what each request carried. The flow and the row step are the real modules. The key derivation is
// a fake that answers fixed keys, so the old password is checked by the fake server against the fixed verifier.
import test from 'node:test';
import assert from 'node:assert/strict';
import { mountPasswordChangeSection } from '../../main/resources/web/js/password-change-mount.js';
import { MESSAGES as WORDS } from '../../main/resources/web/js/password-change-words.js';
import { createCipher } from '../../main/resources/web/js/aesgcm.js';
import { decodeBase64Padded, encodeBase64Padded } from '../../main/resources/web/js/signin-link.js';
import { KEK, VERIFIER } from './signin-fixtures.mjs';
import { CLIENT_A, DEK, rowOf } from './transcriptions-fixtures.mjs';
import { fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';

const BASE = 'https://breaker.example';
const TOKEN = 'session sample text';
const USER = 'account one';
const OLD_TEXT = 'old sample phrase';
const WRONG_TEXT = 'not the old phrase';
const NEW_TEXT = 'new sample phrase';
const OLD_VERSION = 3;
const SALT = Uint8Array.from({ length: 16 }, (_, i) => 0x30 + i);
const KDF_WIRE = { memory_kib: 65536, iterations: 3, parallelism: 1 };
const PREV_AAD = new TextEncoder().encode('breaker-prev-dek-v2\n3');

// Every password gives the same two keys, so the new key can be opened again in the test.
const fakeCrypto = { derive: async () => ({ kek: Uint8Array.from(KEK), verifier: Uint8Array.from(VERIFIER) }) };

function reply(status, body) {
  const text = body === undefined ? '' : JSON.stringify(body);
  return { status, text: async () => text, json: async () => JSON.parse(text) };
}

// The fake server. It answers the salt, the change, the list and the upload, and keeps what each call carried.
function serverFor({ oldAccepted = true } = {}) {
  const s = { salts: [], changes: [], calls: [], uploads: [] };
  s.fetch = async (url, init) => {
    const u = new URL(url, BASE);
    if (u.pathname === '/v1/auth/salt') {
      s.salts.push(JSON.parse(init.body));
      return reply(200, { salt: encodeBase64Padded(SALT), kdf_version: 1, kdf_params: KDF_WIRE });
    }
    if (u.pathname === '/v1/sync/pending-sealed') return reply(200, []);
    const bearer = init.headers.Authorization ?? null;
    if (u.pathname === '/v1/auth/change-password') {
      const body = JSON.parse(init.body);
      s.changes.push({ body, bearer });
      if (!oldAccepted || body.old_auth_verifier !== encodeBase64Padded(VERIFIER)) {
        return reply(401, { message: 'Invalid old verifier' });
      }
      return reply(200, { key_version: body.new_key_version });
    }
    if (u.pathname === '/v1/transcriptions') {
      s.calls.push({ path: 'list', bearer });
      return reply(200, {
        items: [rowOf({ clientId: CLIENT_A, keyVersion: OLD_VERSION, text: 'first row' })], more: false, next: null,
      });
    }
    if (u.pathname === '/v1/sync') {
      s.calls.push({ path: 'upload', bearer });
      s.uploads.push(JSON.parse(init.body));
      return reply(204);
    }
    return reply(404, { message: 'no such route' });
  };
  return s;
}

// A session as the page holds it: one live data key, and a token, username and key version that do not change.
function sessionWith({ signedIn = true } = {}) {
  const live = signedIn ? Uint8Array.from(DEK) : null;
  return {
    live,
    getToken: () => TOKEN,
    username: () => USER,
    dek: () => live,
    keyVersion: () => OLD_VERSION,
  };
}

// Mounts the section on a fake root with the fake document and the fake server. The view reads the global document.
function mountSection({ session = sessionWith(), oldAccepted = true } = {}) {
  globalThis.document = fakeDocument();
  const server = serverFor({ oldAccepted });
  const root = fakeElement('div');
  const ui = { root, server, ended: 0 };
  mountPasswordChangeSection(root, {
    session,
    fetchFn: server.fetch,
    crypto: fakeCrypto,
    onSignedOut: () => { ui.ended += 1; },
    document: globalThis.document,
  });
  const nodes = walk(root);
  const byId = (id) => nodes.find((el) => el.getAttribute('id') === id);
  ui.form = nodes.find((el) => el.tag === 'form');
  ui.status = nodes.find((el) => el.getAttribute('role') === 'status');
  ui.fields = { current: byId('password-change-current'), next: byId('password-change-new'), repeat: byId('password-change-repeat') };
  ui.submit = async (current = OLD_TEXT, next = NEW_TEXT, repeat = next) => {
    ui.fields.current.value = current;
    ui.fields.next.value = next;
    ui.fields.repeat.value = repeat;
    await ui.form.fire('submit');
  };
  return ui;
}

test('submitting the form sends the session token, username, old key and key version', async () => {
  const session = sessionWith();
  const ui = mountSection({ session });
  await ui.submit();
  const { server } = ui;
  assert.equal(server.salts.length, 1, 'the salt call was not made');
  assert.equal(server.salts[0].username, USER, 'the salt call carries another username');
  assert.equal(server.changes.length, 1, 'the change call was not made');
  assert.equal(server.changes[0].bearer, 'Bearer ' + TOKEN, 'the change call carries another token');
  assert.equal(server.changes[0].body.new_key_version, OLD_VERSION + 1, 'the key version does not step up by one');
  const newDek = createCipher(KEK).unwrapDek(decodeBase64Padded(server.changes[0].body.new_wrapped_dek, 60));
  const previous = createCipher(newDek).unwrapDek(decodeBase64Padded(server.changes[0].body.prev_wrapped_dek, 60), PREV_AAD);
  assert.deepEqual(previous, DEK, 'the previous-key blob does not open to the session key at the old version');
  assert.deepEqual(session.live, DEK, 'the session key was changed by the run');
  assert.equal(ui.status.text, WORDS.changed);
});

test('the list and the row upload carry the same session token', async () => {
  const ui = mountSection();
  await ui.submit();
  const lists = ui.server.calls.filter((c) => c.path === 'list');
  const uploads = ui.server.calls.filter((c) => c.path === 'upload');
  assert.ok(lists.length > 0, 'no list call was made');
  assert.ok(uploads.length > 0, 'no row upload was made');
  for (const call of [...lists, ...uploads]) assert.equal(call.bearer, 'Bearer ' + TOKEN, call.path + ' carried another token');
});

test('a committed change ends the session once', async () => {
  const ui = mountSection();
  await ui.submit();
  assert.equal(ui.status.text, WORDS.changed);
  assert.equal(ui.ended, 1, 'the session was not ended once after the change');
});

test('a refused old password does not end the session', async () => {
  const ui = mountSection({ oldAccepted: false });
  await ui.submit(WRONG_TEXT);
  assert.equal(ui.status.text, WORDS.wrong_password);
  assert.equal(ui.ended, 0, 'the session ended after a refused password');
});

test('signed out, the section mounts nothing', async () => {
  const ui = mountSection({ session: sessionWith({ signedIn: false }) });
  assert.equal(ui.root.children.length, 0, 'a section was mounted with no session');
  assert.equal(ui.server.salts.length + ui.server.changes.length, 0, 'a call was made with no session');
});
