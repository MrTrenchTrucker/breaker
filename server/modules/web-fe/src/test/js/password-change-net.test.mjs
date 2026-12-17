import test from 'node:test';
import assert from 'node:assert/strict';
import { createPasswordChangeNet } from '../../main/resources/web/js/password-change-net.js';
import { decodeBase64Padded } from '../../main/resources/web/js/signin-link.js';

const BASE = 'https://breaker.example';
const JSON_TYPE = 'application/json';
const TOKEN = 'session sample text';
const USERNAME = 'account sample';
const KEY_ORDER = [
  'old_auth_verifier',
  'new_salt',
  'new_kdf_params',
  'new_kdf_version',
  'new_auth_verifier',
  'new_wrapped_dek',
  'new_wrapped_box_privkey',
  'new_box_pubkey',
  'new_key_version',
  'prev_wrapped_dek',
];
const patterned = (base, size) => Uint8Array.from({ length: size }, (_, i) => (base + i) & 255);
const MEMBERS = {
  oldAuthVerifier: patterned(0x10, 32),
  newSalt: patterned(0x20, 16),
  newKdfParams: { memoryKib: 65536, iterations: 3, parallelism: 1 },
  newAuthVerifier: patterned(0x30, 32),
  newWrappedDek: patterned(0x40, 60),
  newWrappedBoxPrivkey: patterned(0x50, 60),
  newBoxPubkey: patterned(0x60, 32),
  newKeyVersion: 4,
  prevWrappedDek: patterned(0x70, 60),
};

// A fake response: a status, a headers.get that answers nothing, and a json that parses the text.
function fakeResponse({ status = 200, text = '{}' } = {}) {
  return { status, headers: { get() { return null; } }, json: async () => JSON.parse(text) };
}

// A fake fetch that records every call with the value of this inside the call, and answers with the response.
function recordingFetch(response) {
  const calls = [];
  const fetchFn = function (url, init) {
    calls.push({ url, init, self: this });
    return Promise.resolve(response);
  };
  return { fetchFn, calls };
}

function netWith(response) {
  const { fetchFn, calls } = recordingFetch(response);
  return { net: createPasswordChangeNet({ baseUrl: BASE, fetchFn }), calls };
}

test('changePassword makes one POST to the change route with the Bearer header, credentials omit and cache no-store', async () => {
  const { net, calls } = netWith(fakeResponse({ status: 200, text: '{"key_version":5}' }));
  await net.changePassword(TOKEN, MEMBERS);
  assert.equal(calls.length, 1);
  assert.equal(calls[0].self, undefined);
  assert.equal(calls[0].url, BASE + '/v1/auth/change-password');
  assert.equal(calls[0].init.method, 'POST');
  assert.deepEqual(calls[0].init.headers, { 'Content-Type': JSON_TYPE, Authorization: 'Bearer ' + TOKEN });
  assert.equal(calls[0].init.credentials, 'omit');
  assert.equal(calls[0].init.cache, 'no-store');
});

test('an empty, null or non-text token is refused with signed_out and no fetch call', async () => {
  for (const token of ['', null, 7]) {
    const { net, calls } = netWith(fakeResponse({ status: 200, text: '{}' }));
    assert.deepEqual(await net.changePassword(token, MEMBERS), { status: 0, code: 'signed_out' });
    assert.equal(calls.length, 0);
  }
});

test('the change body has exactly the server keys in the server order with the fixed KDF version', async () => {
  const { net, calls } = netWith(fakeResponse({ status: 200, text: '{}' }));
  await net.changePassword(TOKEN, MEMBERS);
  const body = JSON.parse(calls[0].init.body);
  assert.deepEqual(Object.keys(body), KEY_ORDER);
  assert.equal(body.new_kdf_version, 1);
  assert.deepEqual(Object.keys(body.new_kdf_params), ['memory_kib', 'iterations', 'parallelism']);
  assert.deepEqual(body.new_kdf_params, { memory_kib: 65536, iterations: 3, parallelism: 1 });
  assert.equal(body.new_key_version, 4);
});

test('each byte member is standard padded base64 of the bytes passed in', async () => {
  const { net, calls } = netWith(fakeResponse({ status: 200, text: '{}' }));
  await net.changePassword(TOKEN, MEMBERS);
  const body = JSON.parse(calls[0].init.body);
  assert.deepEqual(decodeBase64Padded(body.old_auth_verifier, 32), MEMBERS.oldAuthVerifier);
  assert.deepEqual(decodeBase64Padded(body.new_salt, 16), MEMBERS.newSalt);
  assert.deepEqual(decodeBase64Padded(body.new_auth_verifier, 32), MEMBERS.newAuthVerifier);
  assert.deepEqual(decodeBase64Padded(body.new_wrapped_dek, 60), MEMBERS.newWrappedDek);
  assert.deepEqual(decodeBase64Padded(body.new_wrapped_box_privkey, 60), MEMBERS.newWrappedBoxPrivkey);
  assert.deepEqual(decodeBase64Padded(body.new_box_pubkey, 32), MEMBERS.newBoxPubkey);
  assert.deepEqual(decodeBase64Padded(body.prev_wrapped_dek, 60), MEMBERS.prevWrappedDek);
});

test('the change answers the status and the parsed body, and a body that is not JSON gives null', async () => {
  const refused = netWith(fakeResponse({ status: 401, text: '{"message":"Invalid old verifier"}' }));
  assert.deepEqual(await refused.net.changePassword(TOKEN, MEMBERS), { status: 401, body: { message: 'Invalid old verifier' } });
  const plain = netWith(fakeResponse({ status: 503, text: 'plain words' }));
  assert.deepEqual(await plain.net.changePassword(TOKEN, MEMBERS), { status: 503, body: null });
});

test('a rejecting fetch gives status 0 and code network', async () => {
  const net = createPasswordChangeNet({ baseUrl: BASE, fetchFn: () => Promise.reject(new Error('offline')) });
  assert.deepEqual(await net.changePassword(TOKEN, MEMBERS), { status: 0, code: 'network' });
});

test('a fetch that throws when called gives status 0 and code network', async () => {
  const net = createPasswordChangeNet({ baseUrl: BASE, fetchFn: () => { throw new Error('offline'); } });
  assert.deepEqual(await net.changePassword(TOKEN, MEMBERS), { status: 0, code: 'network' });
});

test('a member that is not bytes throws a TypeError before any fetch call', async () => {
  const { net, calls } = netWith(fakeResponse({ status: 200, text: '{}' }));
  await assert.rejects(net.changePassword(TOKEN, { ...MEMBERS, newSalt: 'not bytes' }), TypeError);
  assert.equal(calls.length, 0);
});

test('salt posts the username to the salt route with no Authorization header and returns status and body', async () => {
  const { net, calls } = netWith(fakeResponse({ status: 200, text: '{"salt":"abc"}' }));
  assert.deepEqual(await net.salt(USERNAME), { status: 200, body: { salt: 'abc' } });
  assert.equal(calls.length, 1);
  assert.equal(calls[0].url, BASE + '/v1/auth/salt');
  assert.equal(calls[0].init.method, 'POST');
  assert.deepEqual(calls[0].init.headers, { 'Content-Type': JSON_TYPE });
  assert.equal(calls[0].init.credentials, 'omit');
  assert.equal(calls[0].init.cache, 'no-store');
  assert.equal(calls[0].init.body, JSON.stringify({ username: USERNAME }));
});

test('a salt call whose fetch rejects gives status 0 and code network', async () => {
  const net = createPasswordChangeNet({ baseUrl: BASE, fetchFn: () => Promise.reject(new Error('offline')) });
  assert.deepEqual(await net.salt(USERNAME), { status: 0, code: 'network' });
});
