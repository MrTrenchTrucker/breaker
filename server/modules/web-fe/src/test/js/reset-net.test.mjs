import test from 'node:test';
import assert from 'node:assert/strict';
import { MESSAGES, createResetNet } from '../../main/resources/web/js/reset-net.js';
import { encodeBase64Padded } from '../../main/resources/web/js/signin-link.js';

// The wire members are built in code from patterned bytes, so no base64 text and no
// reset-code text is typed here. The fake fetch records every call.
const patterned = (base, size) => Uint8Array.from({ length: size }, (_, i) => (base + i) & 255);
const SALT = patterned(0x20, 16);
const VERIFIER = patterned(0x30, 32);
const RESET_CODE = encodeBase64Padded(patterned(0x40, 32)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const USERNAME = 'account-one';
const COMPLETE_RESET_PATH = '/v1/auth/complete-reset';
const JSON_TYPE = 'application/json';
const TOKEN_TEXT = '{"token":"session-token","role":"user"}';

const MEMBERS = {
  username: USERNAME,
  resetCode: RESET_CODE,
  salt: SALT,
  kdfParams: { memory_kib: 65536, iterations: 3, parallelism: 1 },
  kdfVersion: 1,
  verifier: VERIFIER,
};

function bodyText(members = MEMBERS) {
  return JSON.stringify({
    username: members.username,
    reset_code: members.resetCode,
    salt: encodeBase64Padded(members.salt),
    kdf_params: members.kdfParams,
    kdf_version: members.kdfVersion,
    auth_verifier: encodeBase64Padded(members.verifier),
  });
}

// A fake response: a status, a headers.get that answers nothing, and a json parser.
function fakeResponse({ status = 200, text = '{}' } = {}) {
  return {
    status,
    headers: { get() { return null; } },
    json: async () => JSON.parse(text),
  };
}

function recordingFetch(response) {
  const calls = [];
  const fetchFn = function (url, init) {
    calls.push({ url, init, self: this });
    return Promise.resolve(response);
  };
  return { fetchFn, calls };
}

test('complete-reset sends the exact POST with the six snake_case members', async () => {
  const { fetchFn, calls } = recordingFetch(fakeResponse({ status: 200, text: TOKEN_TEXT }));
  await createResetNet({ baseUrl: '', fetchFn }).completeReset(MEMBERS);
  assert.equal(calls.length, 1);
  assert.equal(calls[0].self, undefined);
  assert.equal(calls[0].url, COMPLETE_RESET_PATH);
  assert.equal(calls[0].init.method, 'POST');
  assert.deepEqual(calls[0].init.headers, { 'Content-Type': JSON_TYPE });
  assert.equal(calls[0].init.credentials, 'omit');
  assert.equal(calls[0].init.cache, 'no-store');
  assert.equal(calls[0].init.body, bodyText(MEMBERS));
  const sent = JSON.parse(calls[0].init.body);
  for (const key of ['username', 'reset_code', 'salt', 'kdf_params', 'kdf_version', 'auth_verifier']) {
    assert.ok(key in sent, 'missing key ' + key);
  }
  for (const key of ['saltText', 'verifierText', 'resetCode']) {
    assert.equal(key in sent, false);
  }
  assert.deepEqual(sent.kdf_params, { memory_kib: 65536, iterations: 3, parallelism: 1 });
  assert.equal(sent.salt, encodeBase64Padded(SALT));
  assert.equal(sent.auth_verifier, encodeBase64Padded(VERIFIER));
});

test('a 200 answer with a token gives ok with status 200 and the login-shaped body', async () => {
  const { fetchFn } = recordingFetch(fakeResponse({ status: 200, text: TOKEN_TEXT }));
  assert.deepEqual(await createResetNet({ baseUrl: '', fetchFn }).completeReset(MEMBERS),
    { ok: true, status: 200, body: JSON.parse(TOKEN_TEXT) });
});

test('a 401 gives the refused code with the server\'s exact fixed sentence', async () => {
  const { fetchFn } = recordingFetch(fakeResponse({ status: 401, text: '{"error":"unauthorized","message":"Invalid username or reset code"}' }));
  const answer = await createResetNet({ baseUrl: '', fetchFn }).completeReset(MEMBERS);
  assert.deepEqual(answer, { ok: false, code: 'refused', message: 'Invalid username or reset code' });
  assert.equal(answer.message, MESSAGES.refused);
  assert.equal(answer.message.includes(RESET_CODE), false);
});

const STATUS_CODES = { 400: 'bad_request', 403: 'forbidden', 429: 'rate_limited', 503: 'unavailable' };

for (const [status, code] of Object.entries(STATUS_CODES)) {
  test('status ' + status + ' gives exactly one fixed sentence (' + code + ')', async () => {
    const { fetchFn } = recordingFetch(fakeResponse({ status: Number(status), text: '{"error":"x"}' }));
    const answer = await createResetNet({ baseUrl: '', fetchFn }).completeReset(MEMBERS);
    assert.deepEqual(answer, { ok: false, code, message: MESSAGES[code] });
    assert.equal(typeof answer.message, 'string');
    assert.notEqual(answer.message, '');
  });
}

for (const status of [201, 204, 418, 500]) {
  test('status ' + status + ' outside the named set gives the unknown sentence', async () => {
    const { fetchFn } = recordingFetch(fakeResponse({ status, text: '{}' }));
    assert.deepEqual(await createResetNet({ baseUrl: '', fetchFn }).completeReset(MEMBERS),
      { ok: false, code: 'unknown', message: MESSAGES.unknown });
  });
}

test('a 200 answer with no usable token gives the unknown sentence', async () => {
  for (const text of ['{}', '{"token":""}', '{"token":7}', 'plain words', '[]']) {
    const { fetchFn } = recordingFetch(fakeResponse({ status: 200, text }));
    assert.deepEqual(await createResetNet({ baseUrl: '', fetchFn }).completeReset(MEMBERS),
      { ok: false, code: 'unknown', message: MESSAGES.unknown }, 'body ' + text);
  }
});

test('a non-JSON answer still maps its status', async () => {
  const { fetchFn } = recordingFetch(fakeResponse({ status: 400, text: 'plain words' }));
  assert.deepEqual(await createResetNet({ baseUrl: '', fetchFn }).completeReset(MEMBERS),
    { ok: false, code: 'bad_request', message: MESSAGES.bad_request });
});

test('a rejecting fetch gives the network sentence', async () => {
  const answer = await createResetNet({ baseUrl: '', fetchFn: () => Promise.reject(new Error('offline')) }).completeReset(MEMBERS);
  assert.deepEqual(answer, { ok: false, code: 'network', message: MESSAGES.network });
});

test('a throwing fetch gives the network sentence', async () => {
  const answer = await createResetNet({ baseUrl: '', fetchFn: () => { throw new Error('offline'); } }).completeReset(MEMBERS);
  assert.deepEqual(answer, { ok: false, code: 'network', message: MESSAGES.network });
});

const REFUSED = [
  ['a username with a space', { username: 'account one' }],
  ['a username with a bad character', { username: 'account!' }],
  ['a username longer than sixty four characters', { username: 'a'.repeat(65) }],
  ['an empty username', { username: '' }],
  ['a username that is not text', { username: 7 }],
  ['an empty reset code', { resetCode: '' }],
  ['a reset code that is not text', { resetCode: 7 }],
  ['a missing reset code', { resetCode: undefined }],
  ['a salt of fifteen bytes', { salt: SALT.subarray(0, 15) }],
  ['a salt of seventeen bytes', { salt: Uint8Array.from([...SALT, 0]) }],
  ['a salt that is an ordinary array', { salt: Array.from(SALT) }],
  ['memory below the floor', { kdfParams: { memory_kib: 65535, iterations: 3, parallelism: 1 } }],
  ['memory above the ceiling', { kdfParams: { memory_kib: 262145, iterations: 3, parallelism: 1 } }],
  ['iterations below the floor', { kdfParams: { memory_kib: 65536, iterations: 2, parallelism: 1 } }],
  ['iterations above the ceiling', { kdfParams: { memory_kib: 65536, iterations: 11, parallelism: 1 } }],
  ['parallelism below the floor', { kdfParams: { memory_kib: 65536, iterations: 3, parallelism: 0 } }],
  ['parallelism above the ceiling', { kdfParams: { memory_kib: 65536, iterations: 3, parallelism: 5 } }],
  ['a fractional memory value', { kdfParams: { memory_kib: 65536.5, iterations: 3, parallelism: 1 } }],
  ['kdf params that are missing a field', { kdfParams: { memory_kib: 65536, iterations: 3 } }],
  ['kdf params that are not an object', { kdfParams: null }],
  ['kdf version two', { kdfVersion: 2 }],
  ['kdf version given as text', { kdfVersion: '1' }],
  ['a verifier of thirty one bytes', { verifier: VERIFIER.subarray(0, 31) }],
  ['a verifier of thirty three bytes', { verifier: Uint8Array.from([...VERIFIER, 0]) }],
  ['a verifier that is not bytes', { verifier: 'verifier sample text' }],
];

for (const [name, change] of REFUSED) {
  test('refuses before any call: ' + name, async () => {
    const { fetchFn, calls } = recordingFetch(fakeResponse({ status: 200, text: TOKEN_TEXT }));
    const answer = await createResetNet({ baseUrl: '', fetchFn }).completeReset({ ...MEMBERS, ...change });
    assert.deepEqual(answer, { ok: false, code: 'bad_request', message: MESSAGES.bad_request });
    assert.equal(calls.length, 0);
  });
}

test('a member set that is not an object is refused before any call', async () => {
  const { fetchFn, calls } = recordingFetch(fakeResponse({ status: 200, text: TOKEN_TEXT }));
  assert.deepEqual(await createResetNet({ baseUrl: '', fetchFn }).completeReset(null),
    { ok: false, code: 'bad_request', message: MESSAGES.bad_request });
  assert.equal(calls.length, 0);
});

test('boundary-legal members pass the guards and are sent', async () => {
  for (const change of [
    { username: 'a' },
    { username: 'a'.repeat(64) },
    { kdfParams: { memory_kib: 65536, iterations: 3, parallelism: 1 } },
    { kdfParams: { memory_kib: 262144, iterations: 10, parallelism: 4 } },
  ]) {
    const { fetchFn, calls } = recordingFetch(fakeResponse({ status: 200, text: TOKEN_TEXT }));
    const answer = await createResetNet({ baseUrl: '', fetchFn }).completeReset({ ...MEMBERS, ...change });
    assert.equal(answer.ok, true, JSON.stringify(change));
    assert.equal(calls.length, 1, JSON.stringify(change));
  }
});

test('the net exports the complete-reset call and the frozen sentences', async () => {
  const m = await import('../../main/resources/web/js/reset-net.js');
  assert.equal(typeof m.createResetNet, 'function');
  assert.equal(typeof m.MESSAGES, 'object');
  assert.equal(Object.isFrozen(m.MESSAGES), true);
  assert.equal(typeof m.createResetNet({ baseUrl: '', fetchFn: () => new Promise(() => {}) }).completeReset, 'function');
  for (const code of ['refused', 'bad_request', 'rate_limited', 'unavailable', 'forbidden', 'unknown', 'network']) {
    assert.equal(typeof MESSAGES[code], 'string', code);
    assert.notEqual(MESSAGES[code], '', code);
    assert.equal(MESSAGES[code].includes(RESET_CODE), false, code);
    assert.equal(MESSAGES[code].match(/[0-9]/), null, code);
  }
});