// Tests for the end of the website session when the server refuses the token on the password change page: a 401
// that is not the verifier refusal ends the session and shows the signed-out sentence. The change runs through the
// real flow with a fake server.
import test from 'node:test';
import assert from 'node:assert/strict';
import { mountPasswordChangeSection } from '../../main/resources/web/js/password-change-mount.js';
import { MESSAGES as WORDS } from '../../main/resources/web/js/password-change-words.js';
import { encodeBase64Padded } from '../../main/resources/web/js/signin-link.js';
import { KEK, VERIFIER, DEK } from './signin-fixtures.mjs';
import { fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';

const BASE = 'https://breaker.example';
const TOKEN = 'session sample text';
const USER = 'account one';
const CURRENT_TEXT = 'current sample phrase';
const NEW_TEXT = 'new sample phrase';
const KEY_VERSION = 3;
const SALT = Uint8Array.from({ length: 16 }, (_, i) => 0x30 + i);
const KDF_WIRE = { memory_kib: 65536, iterations: 3, parallelism: 1 };
const fakeCrypto = { derive: async () => ({ kek: Uint8Array.from(KEK), verifier: Uint8Array.from(VERIFIER) }) };

function reply(status, body) {
  const text = body === undefined ? '' : JSON.stringify(body);
  return { status, text: async () => text, json: async () => JSON.parse(text) };
}

// The fake server answers the salt, and refuses the change with a 401 that is not the verifier refusal.
function refusingServer() {
  const s = { changes: 0 };
  s.fetch = async (url, init) => {
    const u = new URL(url, BASE);
    if (u.pathname === '/v1/auth/salt') {
      return reply(200, { salt: encodeBase64Padded(SALT), kdf_version: 1, kdf_params: KDF_WIRE });
    }
    if (u.pathname === '/v1/sync/pending-sealed') return reply(200, []);
    if (u.pathname === '/v1/transcriptions') {
      return reply(200, { items: [], more: false, next: null });
    }
    if (u.pathname === '/v1/auth/change-password') {
      s.changes += 1;
      return reply(401, { message: 'Token expired' });
    }
    return reply(404, { message: 'no such route' });
  };
  return s;
}

function sessionWith() {
  const live = Uint8Array.from(DEK);
  return {
    live,
    getToken: () => TOKEN,
    username: () => USER,
    dek: () => live,
    keyVersion: () => KEY_VERSION,
  };
}

function mountSection() {
  globalThis.document = fakeDocument();
  const server = refusingServer();
  const root = fakeElement('div');
  const ui = { root, server, ended: 0 };
  mountPasswordChangeSection(root, {
    session: sessionWith(),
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
  ui.submit = async () => {
    ui.fields.current.value = CURRENT_TEXT;
    ui.fields.next.value = NEW_TEXT;
    ui.fields.repeat.value = NEW_TEXT;
    await ui.form.fire('submit');
  };
  return ui;
}

test('a 401 that is not the verifier refusal ends the password change session', async () => {
  const ui = mountSection();
  await ui.submit();
  assert.equal(ui.server.changes, 1, 'no change call reached the server');
  assert.equal(ui.status.text, WORDS.signed_out, 'the page did not show the signed-out sentence');
  assert.equal(ui.ended, 1, 'the session stayed open after a 401 from the change call');
});
