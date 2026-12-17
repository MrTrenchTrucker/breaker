// Integration test for the web password change. The real modules are wired the way the settings view
// wires them: the flow, the request net, the previous-key wrap, the row step, the transcription list net,
// the upload, the key bootstrap and the real key derivation. Only the server is a fake. It answers the
// four routes the modules call, and it checks the old verifier for real, so a wrong password is refused
// by the server and not by the test. The derivation is memoised on its inputs: each distinct input is
// derived once with the real function, and every hit returns copies, because the flow zero-fills its own.
import test from 'node:test';
import assert from 'node:assert/strict';
import { createPasswordChange } from '../../main/resources/web/js/password-change.js';
import { createPasswordChangeNet } from '../../main/resources/web/js/password-change-net.js';
import { wrapPrevious } from '../../main/resources/web/js/password-change-wrap.js';
import { createRowRekey, decodeRowFrame, encodeRowFrame } from '../../main/resources/web/js/password-change-rows.js';
import { createTranscriptionsNet } from '../../main/resources/web/js/transcriptions-net.js';
import { createRecordUpload } from '../../main/resources/web/js/conversion-upload.js';
import { isStrictBody } from '../../main/resources/web/js/conversion-encrypt.js';
import { createBootstrapCrypto } from '../../main/resources/web/js/bootstrap-crypto.js';
import { derive } from '../../main/resources/web/js/signin-crypto.js';
import { checkPassword } from '../../main/resources/web/js/register-policy.js';
import { createCipher } from '../../main/resources/web/js/aesgcm.js';
import { sameBytes } from '../../main/resources/web/js/login-steps.js';
import {
  decodeBase64Padded,
  encodeBase64Padded,
  passwordToBytes,
  wipeBytes,
} from '../../main/resources/web/js/signin-link.js';
import { DEK, CLIENT_A, CLIENT_B, aadFor, bodyOf, rowOf } from './transcriptions-fixtures.mjs';

const BASE = 'https://breaker.example';
const TOKEN = 'session sample text';
const USER = 'sample.user';
const OLD_TEXT = 'old sample phrase';
const WRONG_TEXT = 'not the old phrase';
const NEW_TEXT = 'new sample phrase';
const OLD_VERSION = 3;
const CLIENT_C = ['0b7e3c51', '9a2d', '4c10', '8e6f', '5d4a3b2c1f09'].join('-');
const SERVER_SALT = Uint8Array.from({ length: 16 }, (_, i) => 0x30 + i);
const NEW_SALT = Uint8Array.from({ length: 16 }, (_, i) => 0x60 + i);
const KDF_WIRE = { memory_kib: 65536, iterations: 3, parallelism: 1 };
const KDF = { memoryKib: 65536, iterations: 3, parallelism: 1, outputLength: 32 };

// The real derivation, memoised on its inputs. Results are copied in and out, so no caller holds the cache.
const derived = new Map();
async function derivedKeys(text, salt, params) {
  const key = [text, encodeBase64Padded(salt), params.memoryKib, params.iterations, params.parallelism].join('|');
  if (!derived.has(key)) derived.set(key, await derive(passwordToBytes(text), salt, params));
  const hit = derived.get(key);
  return hit === null ? null : { kek: Uint8Array.from(hit.kek), verifier: Uint8Array.from(hit.verifier) };
}

function reply(status, body) {
  const text = body === undefined ? '' : JSON.stringify(body);
  return { status, text: async () => text, json: async () => JSON.parse(text) };
}

// The fake server. Pages are keyed by the since cursor; the first page has no cursor.
async function serverWith({ held = false, failSyncFor = null } = {}) {
  const verifier = (await derivedKeys(OLD_TEXT, SERVER_SALT, KDF)).verifier;
  const pages = {
    first: {
      items: [
        rowOf({ clientId: CLIENT_A, keyVersion: OLD_VERSION, text: 'first row' }),
        { client_id: CLIENT_C, change: 9, deleted: true, key_version: OLD_VERSION, stored_at: '2026-10-11T12:00:06.000Z' },
      ],
      more: true,
      next: 'cursor-2',
    },
    'cursor-2': { items: [rowOf({ clientId: CLIENT_B, keyVersion: OLD_VERSION, text: 'second row' })], more: false, next: null },
  };
  const s = { verifier, held, failSyncFor, keyVersion: OLD_VERSION, changes: [], lists: [], uploads: [] };
  s.fetch = async (url, init) => {
    const u = new URL(url);
    const bearer = init.headers.Authorization;
    if (u.pathname === '/v1/auth/salt') {
      return reply(200, { salt: encodeBase64Padded(SERVER_SALT), kdf_version: 1, kdf_params: KDF_WIRE });
    }
    if (bearer !== 'Bearer ' + TOKEN) return reply(401, { message: 'Invalid or missing user session token' });
    if (u.pathname === '/v1/auth/change-password') {
      const body = JSON.parse(init.body);
      s.changes.push(body);
      const old = decodeBase64Padded(body.old_auth_verifier, 32);
      if (old === null || !sameBytes(old, s.verifier)) return reply(401, { message: 'Invalid old verifier' });
      if (s.held) return reply(409, { message: 'A previous re-key is unfinished' });
      s.keyVersion = body.new_key_version;
      return reply(200, { key_version: body.new_key_version });
    }
    if (u.pathname === '/v1/transcriptions') {
      const since = u.searchParams.get('since');
      s.lists.push(since);
      return reply(200, pages[since ?? 'first']);
    }
    if (u.pathname === '/v1/sync') {
      const body = JSON.parse(init.body);
      s.uploads.push(body);
      if (body.client_id === s.failSyncFor) return reply(503, { message: 'The service is unavailable, try again later' });
      return reply(204);
    }
    return reply(404, { message: 'no such route' });
  };
  return s;
}

// The flow with every neighbour real. Only the fetch function is the fake server.
function flowWith(server) {
  const rows = createRowRekey({
    listPage: createTranscriptionsNet({ baseUrl: BASE, fetchFn: server.fetch }).listTranscriptions,
    upload: createRecordUpload({ baseUrl: BASE, fetchFn: server.fetch, getToken: () => TOKEN }),
    decodeFrame: decodeRowFrame,
    encodeFrame: encodeRowFrame,
    strict: isStrictBody,
  });
  return createPasswordChange({
    net: createPasswordChangeNet({ baseUrl: BASE, fetchFn: server.fetch }),
    rows,
    derive: (password, salt, params) => derivedKeys(new TextDecoder().decode(password), salt, params),
    bootstrap: createBootstrapCrypto().bootstrap,
    randomBytes: () => Uint8Array.from(NEW_SALT),
    checkPassword,
    wrapPrevious,
    wipe: wipeBytes,
  });
}

function changeWith(server, oldText = OLD_TEXT) {
  return flowWith(server).run({
    token: TOKEN,
    username: USER,
    oldDek: Uint8Array.from(DEK),
    oldVersion: OLD_VERSION,
    oldText,
    newText: NEW_TEXT,
  });
}

// What the server recovers from the change body: the new data key, opened with the KEK of the new password.
async function newDekFrom(body) {
  const keys = await derivedKeys(NEW_TEXT, decodeBase64Padded(body.new_salt, 16), KDF);
  return createCipher(keys.kek).unwrapDek(decodeBase64Padded(body.new_wrapped_dek, 60));
}

test('the change body carries a previous-key blob that opens, under the new key, to the exact old key', async () => {
  const server = await serverWith();
  assert.equal(await changeWith(server), 'changed');
  const newDek = await newDekFrom(server.changes[0]);
  const aad = new TextEncoder().encode('breaker-prev-dek-v2\n3');
  const prev = createCipher(newDek).unwrapDek(decodeBase64Padded(server.changes[0].prev_wrapped_dek, 60), aad);
  assert.deepEqual(prev, DEK);
});

test('the change call sends the new key version, one above the old', async () => {
  const server = await serverWith();
  await changeWith(server);
  assert.equal(server.changes.length, 1);
  assert.equal(server.changes[0].new_key_version, OLD_VERSION + 1);
});

test('every uploaded row opens under the new key at the new version and holds its original text', async () => {
  const server = await serverWith();
  assert.equal(await changeWith(server), 'changed');
  const newDek = await newDekFrom(server.changes[0]);
  const texts = { [CLIENT_A]: 'first row', [CLIENT_B]: 'second row' };
  assert.deepEqual(server.lists, [null, 'cursor-2', null, 'cursor-2'], 'the preflight walk, then the row walk: both pages twice');
  assert.deepEqual(server.uploads.map((up) => up.client_id), [CLIENT_A, CLIENT_B]);
  for (const up of server.uploads) {
    assert.equal(up.key_version, OLD_VERSION + 1, 'the upload carries the new key version');
    const plain = createCipher(newDek).open(decodeRowFrame(up.encrypted), aadFor(up.client_id, OLD_VERSION + 1));
    assert.deepEqual(plain, new TextEncoder().encode(bodyOf(texts[up.client_id])));
  }
});

test('a change answered 409 held sends no row: no list call and no upload', async () => {
  const server = await serverWith({ held: true });
  assert.equal(await changeWith(server), 'held');
  assert.equal(server.changes.length, 1);
  assert.deepEqual(server.lists, [null, 'cursor-2'], 'the preflight walk runs before the change; no row walk follows a refusal');
  assert.deepEqual(server.uploads, []);
});

test('one row whose upload is not confirmed leaves the change at changed_rows_pending, and the other row is still sent', async () => {
  const server = await serverWith({ failSyncFor: CLIENT_A });
  assert.equal(await changeWith(server), 'changed_rows_pending');
  assert.equal(server.keyVersion, OLD_VERSION + 1, 'the change itself was committed');
  assert.deepEqual(server.uploads.map((up) => up.client_id), [CLIENT_A, CLIENT_B]);
});

test('a wrong old password is refused by the server verifier: wrong_password, and no row is listed or uploaded', async () => {
  const server = await serverWith();
  assert.equal(await changeWith(server, WRONG_TEXT), 'wrong_password');
  assert.equal(server.changes.length, 1);
  assert.equal(server.keyVersion, OLD_VERSION, 'the server kept the old version');
  assert.deepEqual(server.lists, [null, 'cursor-2'], 'only the preflight walk: no row walk after a refused old password');
  assert.deepEqual(server.uploads, []);
});
