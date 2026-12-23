// Fixtures for the tests of the re-seal at sign-in. One stateful fake server holds one account and its rows; the
// keys, the derivation, the wrapping and the sealing are the real ones of the page. The server follows the rules of
// the sync routes: a push at the stored version changes nothing and answers 204, a lower one 409, a push on a
// deleted row changes nothing, and the previous key is cleared when no live row is below the account version.
import { createCipher } from '../../main/resources/web/js/aesgcm.js';
import { createBootstrapCrypto } from '../../main/resources/web/js/bootstrap-crypto.js';
import { isStrictBody } from '../../main/resources/web/js/conversion-encrypt.js';
import { createRecordUpload } from '../../main/resources/web/js/conversion-upload.js';
import { sameBytes, unwrapKeys } from '../../main/resources/web/js/login-steps.js';
import { createPasswordChange } from '../../main/resources/web/js/password-change.js';
import { createPasswordChangeNet } from '../../main/resources/web/js/password-change-net.js';
import { createRowRekey, decodeRowFrame, encodeRowFrame } from '../../main/resources/web/js/password-change-rows.js';
import { wrapPrevious } from '../../main/resources/web/js/password-change-wrap.js';
import { checkPassword } from '../../main/resources/web/js/register-policy.js';
import { createSessionDeps } from '../../main/resources/web/js/session-deps.js';
import { boxPublicKey, derive } from '../../main/resources/web/js/signin-crypto.js';
import {
  decodeBase64Padded, encodeBase64Padded, passwordToBytes, wipeBytes,
} from '../../main/resources/web/js/signin-link.js';
import { createTranscriptions } from '../../main/resources/web/js/transcriptions.js';
import { createTranscriptionsNet } from '../../main/resources/web/js/transcriptions-net.js';
import { createWebSession } from '../../main/resources/web/js/web-session.js';
import { aadFor, bodyOf, frameOf } from './transcriptions-fixtures.mjs';

export const USER = 'sample.user';
export const OLD_TEXT = 'old sample phrase';
export const NEW_TEXT = 'new sample phrase';
export const THIRD_TEXT = 'third sample phrase';
const SALT = Uint8Array.from({ length: 16 }, (_, i) => 0x30 + i);
const KDF_WIRE = { memory_kib: 65536, iterations: 3, parallelism: 1 };
const KDF = { memoryKib: 65536, iterations: 3, parallelism: 1, outputLength: 32 };
const HELD = 'A previous re-key is unfinished';

const derived = new Map();
async function derivedKeys(text, salt, params) {
  const key = [text, encodeBase64Padded(salt), params.memoryKib, params.iterations].join('|');
  if (!derived.has(key)) derived.set(key, await derive(passwordToBytes(text), salt, params));
  const hit = derived.get(key);
  return { kek: Uint8Array.from(hit.kek), verifier: Uint8Array.from(hit.verifier) };
}

export const realCrypto = Object.freeze({
  available: true,
  derive: (password, salt, params) => derivedKeys(new TextDecoder().decode(password), salt, params),
  boxPublicKey,
});

export function reply(status, body, headers = {}) {
  const text = body === undefined ? '' : JSON.stringify(body);
  return {
    status, headers: { get: (name) => headers[name] ?? null }, text: async () => text, json: async () => JSON.parse(text),
  };
}

export const stampOf = (index) => '2026-10-11T12:00:' + String(10 + index) + '.000Z';

export function sealRow(dek, id, version, text) {
  return frameOf(createCipher(dek).seal(new TextEncoder().encode(bodyOf(text)), aadFor(id, version)));
}

// The text of a stored row under one key, at the version the row carries, or null when it does not open.
export function openText(dek, row) {
  try {
    const plain = createCipher(dek).open(decodeRowFrame(row.encrypted), aadFor(row.id, row.version));
    return JSON.parse(new TextDecoder().decode(plain)).text;
  } catch {
    return null;
  }
}

// The server, at key version one, with one live row for every id. An id in broken is sealed under a key nobody has.
export async function makeServer({ ids = ['row-a', 'row-b', 'row-c'], broken = [] } = {}) {
  const keys = await derivedKeys(OLD_TEXT, SALT, KDF);
  const made = await createBootstrapCrypto().bootstrap(Uint8Array.from(keys.kek));
  const account = {
    salt: SALT, verifier: keys.verifier, wrappedDek: made.wrappedDek, wrappedBox: made.wrappedBoxPrivkey,
    boxPub: made.boxPubkey, version: 1, prev: null,
  };
  const stranger = Uint8Array.from({ length: 32 }, (_, i) => 0x11 + i);
  const rows = new Map(ids.map((id, index) => [id, {
    id, version: 1, deleted: false, storedAt: stampOf(index), writes: 0,
    encrypted: sealRow(broken.includes(id) ? stranger : made.dek, id, 1, 'text of ' + id),
  }]));
  const server = {
    account, rows, oldDek: Uint8Array.from(made.dek), log: [], uploads: [], tokens: 0, fault: null,
  };

  function releasePrevious() {
    const older = [...rows.values()].some((row) => !row.deleted && row.version < account.version);
    if (!older) account.prev = null;
  }

  function push(body) {
    const row = rows.get(body.client_id);
    if (body.key_version > account.version) return reply(409, { message: 'above the account' });
    if (row === undefined) return reply(409, { message: 'no such row' });
    if (row.deleted || row.version === body.key_version) return reply(204);
    if (row.version > body.key_version) return reply(409, { message: 'lower' });
    Object.assign(row, { version: body.key_version, encrypted: body.encrypted, writes: row.writes + 1 });
    releasePrevious();
    return reply(204);
  }

  function record(row) {
    const base = { client_id: row.id, change: 1, deleted: row.deleted, stored_at: row.storedAt };
    return row.deleted ? base : { ...base, key_version: row.version, encrypted: row.encrypted };
  }

  server.handle = (path, method, body) => {
    if (path === '/v1/auth/salt') {
      return reply(200, { salt: encodeBase64Padded(account.salt), kdf_version: 1, kdf_params: KDF_WIRE });
    }
    if (path === '/v1/auth/login') {
      const given = decodeBase64Padded(body.auth_verifier, 32);
      if (!sameBytes(given, account.verifier)) return reply(401, { message: 'no' });
      server.tokens += 1;
      return reply(200, {
        token: 'token-' + server.tokens, role: 'user', key_version: account.version,
        wrapped_dek: encodeBase64Padded(account.wrappedDek),
        wrapped_box_privkey: encodeBase64Padded(account.wrappedBox),
        box_pubkey: encodeBase64Padded(account.boxPub),
        prev_wrapped_dek: account.prev === null ? null : encodeBase64Padded(account.prev),
      });
    }
    if (path === '/v1/auth/logout') return reply(204);
    if (path === '/v1/sync/pending-sealed') return reply(200, []);
    if (path === '/v1/auth/change-password') {
      if (!sameBytes(decodeBase64Padded(body.old_auth_verifier, 32), account.verifier)) {
        return reply(401, { message: 'Invalid old verifier' });
      }
      if (account.prev !== null) return reply(409, { message: HELD });
      Object.assign(account, {
        salt: decodeBase64Padded(body.new_salt, 16), verifier: decodeBase64Padded(body.new_auth_verifier, 32),
        wrappedDek: decodeBase64Padded(body.new_wrapped_dek, 60),
        wrappedBox: decodeBase64Padded(body.new_wrapped_box_privkey, 60),
        boxPub: decodeBase64Padded(body.new_box_pubkey, 32), version: body.new_key_version,
        prev: decodeBase64Padded(body.prev_wrapped_dek, 60),
      });
      releasePrevious();
      return reply(200, { key_version: account.version });
    }
    if (path === '/v1/transcriptions') return reply(200, { items: [...rows.values()].map(record), more: false });
    if (path.startsWith('/v1/transcriptions/') && method === 'DELETE') {
      const row = rows.get(decodeURIComponent(path.slice('/v1/transcriptions/'.length)));
      if (row !== undefined) row.deleted = true;
      releasePrevious();
      return reply(204);
    }
    if (path === '/v1/sync') return push(body);
    return reply(404, { message: 'no such route' });
  };

  // server.fault(path, body) may answer in place of the route, or throw as a lost connection does.
  server.fetch = async (url, init = {}) => {
    const path = new URL(url, 'https://breaker.example').pathname;
    const body = typeof init.body === 'string' ? JSON.parse(init.body) : undefined;
    server.log.push(path);
    if (path === '/v1/sync') server.uploads.push(body.client_id);
    if (server.fault !== null) {
      const answer = await server.fault(path, body);
      if (answer !== undefined) return answer;
    }
    return server.handle(path, init.method ?? 'GET', body);
  };
  return server;
}

// The real password change of the website over the fake server.
export async function changePassword(server, oldText, newText) {
  const login = await server.fetch('/v1/auth/login', {
    method: 'POST',
    body: JSON.stringify({
      auth_verifier: encodeBase64Padded((await derivedKeys(oldText, server.account.salt, KDF)).verifier),
    }),
  });
  const { token } = await login.json();
  const dek = await currentDek(server, oldText);
  const net = 'https://breaker.example';
  const rows = createRowRekey({
    listPage: createTranscriptionsNet({ baseUrl: net, fetchFn: server.fetch }).listTranscriptions,
    upload: createRecordUpload({ baseUrl: net, fetchFn: server.fetch, getToken: () => token }),
    decodeFrame: decodeRowFrame, encodeFrame: encodeRowFrame, strict: isStrictBody,
  });
  const flow = createPasswordChange({
    net: createPasswordChangeNet({ baseUrl: net, fetchFn: server.fetch }),
    rows,
    derive: realCrypto.derive,
    bootstrap: createBootstrapCrypto().bootstrap,
    randomBytes: () => Uint8Array.from(server.account.salt, (byte) => byte + 1),
    checkPassword,
    wrapPrevious,
    wipe: wipeBytes,
  });
  return flow.run({ token, username: USER, oldDek: dek, oldVersion: server.account.version, oldText, newText });
}

export async function currentDek(server, text) {
  const { kek } = await derivedKeys(text, server.account.salt, KDF);
  return unwrapKeys(kek, server.account.wrappedDek, server.account.wrappedBox).dek;
}

// A server where a password change committed and stopped before the first row.
export async function cutShort(options) {
  const server = await makeServer(options);
  server.fault = (path) => {
    if (path === '/v1/sync') throw new Error('gone');
    return undefined;
  };
  const outcome = await changePassword(server, OLD_TEXT, NEW_TEXT);
  if (outcome !== 'changed_rows_pending') throw new Error('the change answered ' + outcome);
  server.fault = null;
  server.newDek = await currentDek(server, NEW_TEXT);
  server.log.length = 0;
  server.uploads.length = 0;
  return server;
}

// A website session over the fake server, built from the session dependencies of the page. Waits take no time.
export function sessionOn(server, wait = async () => {}) {
  return createWebSession(createSessionDeps(server.fetch, realCrypto, wait));
}

export const signIn = (session, watch) => session.signIn(USER, NEW_TEXT, watch);

// The history rows of the session, by id, as the history view receives them.
export async function historyOf(server, session) {
  let rows = [];
  const flow = createTranscriptions({
    getToken: () => session.getToken(),
    net: createTranscriptionsNet({ baseUrl: 'https://breaker.example', fetchFn: server.fetch }),
    dek: session.dek(),
    copy: async () => 'COPIED',
    format: (iso) => iso,
    keyVersion: session.keyVersion(),
    refused: session.refusedRows?.(),
    render: { showRows: (next) => { rows = next; }, showMessage() {}, showSignedOut() {} },
  });
  await flow.load();
  return new Map(rows.map((row) => [row.id, row]));
}
