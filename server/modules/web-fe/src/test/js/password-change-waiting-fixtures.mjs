// A fake server that holds state, for the tests of the waiting agent results. It keeps the wrapped keys, the
// waiting sealed copies and the history rows. A push of an id stores a row and removes the waiting copy with that
// id, and a committed password change deletes every waiting copy left. The keys, the sealed boxes and the key
// derivation are real. Each derivation is memoised on its inputs, and every hit answers copies. This file is a
// helper, not a test file.
import { createCipher } from '../../main/resources/web/js/aesgcm.js';
import { createBootstrapCrypto } from '../../main/resources/web/js/bootstrap-crypto.js';
import { derive, boxPublicKey } from '../../main/resources/web/js/signin-crypto.js';
import { seal } from '../../main/resources/web/js/signin-seal.js';
import { sameBytes } from '../../main/resources/web/js/login-steps.js';
import { decodeRowFrame } from '../../main/resources/web/js/password-change-rows.js';
import { decodeBase64Padded, encodeBase64Padded, passwordToBytes } from '../../main/resources/web/js/signin-link.js';
import { aadFor, bodyOf } from './transcriptions-fixtures.mjs';

export const BASE = 'https://breaker.example';
export const TOKEN = 'session sample text';
export const USER = 'sample.user';
export const OLD_TEXT = 'old sample phrase';
export const WRONG_TEXT = 'not the old phrase';
export const NEW_TEXT = 'new sample phrase';
export const OLD_VERSION = 3;
export const UNSAVED_SENTENCE = 'Some agent results could not be saved first, so your password was not changed. Try again later.';

const SALT = Uint8Array.from({ length: 16 }, (_, i) => 0x30 + i);
const KDF = { memoryKib: 65536, iterations: 3, parallelism: 1, outputLength: 32 };
const KDF_WIRE = { memory_kib: 65536, iterations: 3, parallelism: 1 };

const derived = new Map();
export async function derivedKeys(text, salt = SALT, params = KDF) {
  const key = [text, encodeBase64Padded(salt), params.memoryKib, params.iterations, params.parallelism].join('|');
  if (!derived.has(key)) derived.set(key, await derive(passwordToBytes(text), salt, params));
  const hit = derived.get(key);
  return { kek: Uint8Array.from(hit.kek), verifier: Uint8Array.from(hit.verifier) };
}

export const crypto = Object.freeze({
  available: true,
  derive: (password, salt, params) => derivedKeys(new TextDecoder().decode(password), salt, params),
  boxPublicKey,
});

export function idOf(number) {
  return '00000000-0000-4000-8000-' + String(number).padStart(12, '0');
}

function reply(status, body) {
  const text = body === undefined ? '' : JSON.stringify(body);
  return { status, text: async () => text, json: async () => JSON.parse(text), headers: { get: () => null } };
}

export async function createServer() {
  const old = await derivedKeys(OLD_TEXT);
  const made = await createBootstrapCrypto().bootstrap(old.kek);
  const s = {
    dek: Uint8Array.from(made.dek),
    boxPrivkey: Uint8Array.from(made.boxPrivkey),
    boxPubkey: made.boxPubkey,
    wrappedDek: made.wrappedDek,
    wrappedBox: made.wrappedBoxPrivkey,
    verifier: old.verifier,
    keyVersion: OLD_VERSION,
    pending: new Map(),
    rows: new Map(),
    events: [],
    tries: 0,
    changes: [],
    loggedOut: [],
    // Each knob changes one answer.
    listStatus: 200,
    listThrows: false,
    listBody: undefined,
    loginStatus: null,
    refuseUpload: new Set(),
    refuseStatus: 503,
    onUpload: null,
  };

  // Adds one waiting copy. The text is the transcription text; body replaces the whole plaintext.
  s.addCopy = (number, { text = 'agent result ' + number, body, publicKey = s.boxPubkey } = {}) => {
    const id = idOf(number);
    const plaintext = new TextEncoder().encode(body ?? bodyOf(text, '2026-10-11T12:00:00.000Z', 'server'));
    s.pending.set(id, {
      id, sealed_box: encodeBase64Padded(seal(plaintext, publicKey)), created_at: '2026-10-11T12:00:00Z',
    });
    return id;
  };

  s.fetch = async (url, init) => {
    const u = new URL(url, BASE);
    if (u.pathname === '/v1/auth/salt') {
      return reply(200, { salt: encodeBase64Padded(SALT), kdf_version: 1, kdf_params: KDF_WIRE });
    }
    const bearer = (init.headers.Authorization ?? '').slice('Bearer '.length);
    if (u.pathname === '/v1/auth/login') {
      s.events.push('login');
      if (s.loginStatus !== null) return reply(s.loginStatus, { message: 'refused' });
      const offered = decodeBase64Padded(JSON.parse(init.body).auth_verifier, 32);
      if (offered === null || !sameBytes(offered, s.verifier)) {
        s.tries += 1;
        return reply(401, { message: 'Invalid credentials' });
      }
      return reply(200, {
        token: 'extra session text',
        role: 'user',
        key_version: s.keyVersion,
        wrapped_dek: encodeBase64Padded(s.wrappedDek),
        wrapped_box_privkey: encodeBase64Padded(s.wrappedBox),
        box_pubkey: encodeBase64Padded(s.boxPubkey),
      });
    }
    if (u.pathname === '/v1/auth/logout') {
      s.events.push('logout ' + bearer);
      s.loggedOut.push(bearer);
      return reply(204);
    }
    if (u.pathname === '/v1/sync/pending-sealed') {
      s.events.push('list');
      if (s.listThrows) throw new Error('no connection');
      if (s.listStatus !== 200) return reply(s.listStatus, { message: 'unavailable' });
      return reply(200, s.listBody !== undefined ? s.listBody : [...s.pending.values()]);
    }
    if (u.pathname === '/v1/sync') {
      const body = JSON.parse(init.body);
      s.events.push('upload ' + bearer);
      if (s.onUpload !== null) s.onUpload(body);
      if (s.refuseUpload.has(body.client_id)) return reply(s.refuseStatus, { message: 'refused' });
      s.rows.set(body.client_id, { key_version: body.key_version, encrypted: body.encrypted });
      s.pending.delete(body.client_id);
      return reply(204);
    }
    if (u.pathname === '/v1/transcriptions') {
      const items = [...s.rows].map(([clientId, row], at) => ({
        client_id: clientId, change: at + 1, deleted: false, ...row, stored_at: '2026-10-11T12:00:05.000Z',
      }));
      return reply(200, { items, more: false, next: null });
    }
    if (u.pathname === '/v1/auth/change-password') {
      s.events.push('change');
      const body = JSON.parse(init.body);
      s.changes.push(body);
      const offered = decodeBase64Padded(body.old_auth_verifier, 32);
      if (offered === null || !sameBytes(offered, s.verifier)) {
        s.tries += 1;
        return reply(401, { message: 'Invalid old verifier' });
      }
      s.keyVersion = body.new_key_version;
      s.pending.clear();
      return reply(200, { key_version: body.new_key_version });
    }
    if (u.pathname === '/v1/auth/devices') return reply(200, []);
    return reply(404, { message: 'no such route' });
  };

  // The text of a history row, opened with the data key of the new password. Throws when it does not open.
  s.textUnderNewKey = async (id) => {
    const change = s.changes.at(-1);
    const keys = await derivedKeys(NEW_TEXT, decodeBase64Padded(change.new_salt, 16));
    const newDek = createCipher(keys.kek).unwrapDek(decodeBase64Padded(change.new_wrapped_dek, 60));
    const row = s.rows.get(id);
    const plain = createCipher(newDek).open(decodeRowFrame(row.encrypted), aadFor(id, row.key_version));
    return JSON.parse(new TextDecoder().decode(plain)).text;
  };

  return s;
}
