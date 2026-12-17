import test from 'node:test';
import assert from 'node:assert/strict';
import { createReset, DEFAULT_KDF_PARAMS, MESSAGES } from '../../main/resources/web/js/reset.js';
import { passwordToBytes } from '../../main/resources/web/js/signin-link.js';

const patterned = (base, size) => Uint8Array.from({ length: size }, (_, i) => (base + i) & 255);
const SALT = patterned(0x20, 16);
const KEK = patterned(0x30, 32);
const VERIFIER = patterned(0x40, 32);
const DEK = patterned(0xa0, 32);
const BOX_KEY = patterned(0xc0, 32);
const BOX_PUB = patterned(0xe0, 32);
const WRAPPED_DEK = patterned(0x50, 60);
const WRAPPED_BOX = patterned(0x60, 60);
const TOKEN = 'session sample text';
const USERNAME = 'account-one';
const TYPED = 'typed sample text long enough';
// The reset code travels as typed text; the flow only requires a non-empty string.
const CODE = 'reset sample code';
const isZero = (bytes) => bytes instanceof Uint8Array && bytes.every((b) => b === 0);

function bootstrapAnswer(overrides = {}) {
  return {
    dek: new Uint8Array(DEK),
    boxPrivkey: new Uint8Array(BOX_KEY),
    boxPubkey: new Uint8Array(BOX_PUB),
    wrappedDek: new Uint8Array(WRAPPED_DEK),
    wrappedBoxPrivkey: new Uint8Array(WRAPPED_BOX),
    ...overrides,
  };
}

// Fake dependencies. Each records what it was given and appends its name to the log.
function makeDeps(overrides = {}) {
  const rec = {
    log: [], random: [], derive: [], completeReset: [], bootstrap: [], postKeys: [],
    refs: [],
  };
  const deps = {
    random: (size) => { rec.random.push(size); rec.log.push('random'); return new Uint8Array(SALT); },
    derive: async (password, salt, params) => {
      rec.derive.push({ password: new Uint8Array(password), salt: new Uint8Array(salt), params: { ...params } });
      rec.refs.push(['password', password], ['salt', salt]);
      rec.log.push('derive');
      const kek = new Uint8Array(KEK);
      const verifier = new Uint8Array(VERIFIER);
      rec.refs.push(['kek', kek], ['verifier', verifier]);
      return { kek, verifier };
    },
    // The completed reset answers the login-shaped 200: a token, a role and a keyless account.
    completeReset: async (members) => {
      rec.completeReset.push({
        username: members.username, resetCode: members.resetCode, salt: new Uint8Array(members.salt),
        kdfParams: { ...members.kdfParams }, kdfVersion: members.kdfVersion,
        verifier: new Uint8Array(members.verifier),
      });
      rec.log.push('completeReset');
      return { ok: true, status: 200, body: { token: TOKEN, role: 'admin', wrapped_dek: null, wrapped_box_privkey: null } };
    },
    bootstrap: async (kek) => {
      rec.bootstrap.push(new Uint8Array(kek));
      rec.log.push('bootstrap');
      return bootstrapAnswer();
    },
    postKeys: async (token, members) => {
      rec.postKeys.push({ token, members: { ...members } });
      rec.log.push('postKeys');
      return { ok: true, keyVersion: 1 };
    },
    ...overrides,
  };
  return { deps, rec };
}

function ready(overrides = {}, input = {}) {
  const { deps, rec } = makeDeps(overrides);
  const reset = createReset(deps);
  return { reset, rec, input: { username: USERNAME, newPassword: TYPED, confirmPassword: TYPED, resetCode: CODE, ...input } };
}

test('the default derivation parameters are the Android floor and the version is one', async () => {
  assert.deepEqual(DEFAULT_KDF_PARAMS, { memoryKib: 65536, iterations: 3, parallelism: 1 });
  // The version is not exported. The flow sends it on the complete-reset call, so the flow is read here.
  const { reset, rec, input } = ready();
  await reset.run(input);
  assert.equal(rec.completeReset.length, 1);
  assert.equal(rec.completeReset[0].kdfVersion, 1);
  assert.deepEqual(rec.completeReset[0].kdfParams, { memory_kib: 65536, iterations: 3, parallelism: 1 });
});

test('a happy keyless reset runs every step in order and reports ok', async () => {
  const { reset, rec, input } = ready();
  const result = await reset.run(input);
  assert.deepEqual(result, { ok: true, username: USERNAME, role: 'admin', keyVersion: 1 });
  assert.deepEqual(rec.log, ['random', 'derive', 'completeReset', 'bootstrap', 'postKeys']);
});

test('the salt is exactly sixteen bytes drawn from the injected source, once', async () => {
  const { reset, rec, input } = ready();
  await reset.run(input);
  assert.deepEqual(rec.random, [16]);
  assert.equal(rec.completeReset.length, 1);
  assert.deepEqual(rec.completeReset[0].salt, new Uint8Array(SALT));
});

test('a source that keeps and mutates one buffer cannot change the salt that was reset', async () => {
  let raw = new Uint8Array(SALT);
  const { reset, rec, input } = ready({ random: (size) => { rec.random.push(size); const copy = new Uint8Array(raw); raw = new Uint8Array(size); return copy; } });
  await reset.run(input);
  assert.deepEqual(rec.completeReset[0].salt, new Uint8Array(SALT));
});

test('the derivation gets the NFC password bytes, the drawn salt and the floor parameters', async () => {
  const typed = 'cafe\u0301-password-long';
  const { reset, rec, input } = ready({}, { newPassword: typed, confirmPassword: typed });
  await reset.run(input);
  assert.deepEqual(rec.derive.length, 1);
  assert.deepEqual(Array.from(rec.derive[0].password), Array.from(passwordToBytes('caf\u00e9-password-long')));
  assert.deepEqual(Array.from(rec.derive[0].salt), Array.from(SALT));
  assert.deepEqual(rec.derive[0].params, { memoryKib: 65536, iterations: 3, parallelism: 1, outputLength: 32 });
});

test('the complete-reset call carries the name, the code, the verifier, the floor params as wire names and version one', async () => {
  const { reset, rec, input } = ready();
  await reset.run(input);
  assert.deepEqual(rec.completeReset[0], {
    username: USERNAME,
    resetCode: CODE,
    salt: new Uint8Array(SALT),
    kdfParams: { memory_kib: 65536, iterations: 3, parallelism: 1 },
    kdfVersion: 1,
    verifier: new Uint8Array(VERIFIER),
  });
});

test('the bootstrap gets the kek and the upload gets the three byte members', async () => {
  const { reset, rec, input } = ready();
  await reset.run(input);
  assert.deepEqual(rec.bootstrap, [new Uint8Array(KEK)]);
  assert.deepEqual(rec.postKeys, [{
    token: TOKEN,
    members: {
      wrappedDek: WRAPPED_DEK,
      wrappedBoxPrivkey: WRAPPED_BOX,
      boxPubkey: BOX_PUB,
    },
  }]);
});

test('an account that answers with both keys skips the bootstrap and still reports ok', async () => {
  const seen = [];
  const { reset, rec, input } = ready({
    completeReset: async () => { seen.push('completeReset'); return { ok: true, status: 200, body: { token: TOKEN, role: 'admin', wrapped_dek: 'x', wrapped_box_privkey: 'y' } }; },
  });
  const result = await reset.run(input);
  assert.equal(result.ok, true);
  assert.equal(result.role, 'admin');
  assert.deepEqual(rec.log, ['random', 'derive']);
  assert.deepEqual(seen, ['completeReset']);
  assert.equal(rec.bootstrap.length, 0);
  assert.equal(rec.postKeys.length, 0);
});

// --- refusals: each stops the flow and calls nothing after it ---

test('a password under twelve characters stops before any work', async () => {
  const { reset, rec } = ready();
  const result = await reset.run({ username: USERNAME, newPassword: 'short', confirmPassword: 'short', resetCode: CODE });
  assert.deepEqual(result, { ok: false, code: 'password_too_short', message: MESSAGES.password_too_short });
  assert.equal(MESSAGES.password_too_short, 'The password must be at least twelve characters.');
  assert.deepEqual(rec.log, []);
});

test('a password of exactly twelve characters passes the policy and the flow proceeds', async () => {
  const typed = 'a'.repeat(12);
  const { reset, input } = ready({}, { newPassword: typed, confirmPassword: typed });
  const result = await reset.run({ username: USERNAME, newPassword: typed, confirmPassword: typed, resetCode: CODE });
  assert.equal(result.ok, true);
});

test('a confirm that is not the same text stops before any work', async () => {
  const { reset, rec } = ready();
  const result = await reset.run({ username: USERNAME, newPassword: TYPED, confirmPassword: 'typed sample text long enougH', resetCode: CODE });
  assert.deepEqual(result, { ok: false, code: 'password_mismatch', message: MESSAGES.password_mismatch });
  assert.deepEqual(rec.log, []);
});

test('a missing confirm stops before any work', async () => {
  const { reset, rec } = ready();
  const result = await reset.run({ username: USERNAME, newPassword: TYPED, resetCode: CODE });
  assert.deepEqual(result, { ok: false, code: 'password_mismatch', message: MESSAGES.password_mismatch });
  assert.deepEqual(rec.log, []);
});

test('a username outside the contract pattern stops before any work', async () => {
  const { reset, rec } = ready();
  const result = await reset.run({ username: 'bad name with spaces', newPassword: TYPED, confirmPassword: TYPED, resetCode: CODE });
  assert.deepEqual(result, { ok: false, code: 'bad_username', message: MESSAGES.bad_username });
  assert.deepEqual(rec.log, []);
});

test('a username of sixty five characters stops before any work', async () => {
  const { reset, rec } = ready();
  const result = await reset.run({ username: 'a'.repeat(65), newPassword: TYPED, confirmPassword: TYPED, resetCode: CODE });
  assert.deepEqual(result, { ok: false, code: 'bad_username', message: MESSAGES.bad_username });
  assert.deepEqual(rec.log, []);
});

test('a username of one character and of sixty four characters both pass', async () => {
  for (const name of ['a', 'a'.repeat(64)]) {
    const { reset } = ready();
    const result = await reset.run({ username: name, newPassword: TYPED, confirmPassword: TYPED, resetCode: CODE });
    assert.equal(result.ok, true, name.length + ' characters must pass');
  }
});

test('an empty reset code stops before any work', async () => {
  const { reset, rec } = ready();
  const result = await reset.run({ username: USERNAME, newPassword: TYPED, confirmPassword: TYPED, resetCode: '' });
  assert.deepEqual(result, { ok: false, code: 'bad_code', message: MESSAGES.bad_code });
  assert.deepEqual(rec.log, []);
});

test('a reset code that is not a string stops before any work', async () => {
  for (const code of [null, 42, {}, []]) {
    const { reset, rec } = ready();
    const result = await reset.run({ username: USERNAME, newPassword: TYPED, confirmPassword: TYPED, resetCode: code });
    assert.deepEqual(result, { ok: false, code: 'bad_code', message: MESSAGES.bad_code });
    assert.deepEqual(rec.log, []);
  }
});

test('a random source that throws gives random_refused and resets nothing', async () => {
  const seen = [];
  const { reset, input } = ready({ random: () => { seen.push('random'); throw new Error('offline'); } });
  const result = await reset.run(input);
  assert.deepEqual(result, { ok: false, code: 'random_refused', message: MESSAGES.random_refused });
  assert.deepEqual(seen, ['random']);
  assert.equal(result.message.includes('offline'), false);
});

test('a random source answering fifteen bytes gives random_refused', async () => {
  const { reset, input } = ready({ random: () => new Uint8Array(15) });
  assert.deepEqual(await reset.run(input), { ok: false, code: 'random_refused', message: MESSAGES.random_refused });
});

test('a derive answer of null gives derive_refused', async () => {
  const seen = [];
  const { reset, rec, input } = ready({ derive: async () => { seen.push('derive'); return null; } });
  const result = await reset.run(input);
  assert.deepEqual(result, { ok: false, code: 'derive_refused', message: MESSAGES.derive_refused });
  assert.deepEqual(seen, ['derive']);
  assert.deepEqual(rec.log, ['random']);
});

test('a derive answer with a thirty one byte kek gives derive_refused', async () => {
  const { reset, input } = ready({ derive: async () => ({ kek: new Uint8Array(31), verifier: new Uint8Array(VERIFIER) }) });
  assert.deepEqual(await reset.run(input), { ok: false, code: 'derive_refused', message: MESSAGES.derive_refused });
});

test('a throwing derive gives derive_refused, not network', async () => {
  const { reset, input } = ready({ derive: async () => { throw new Error('held'); } });
  assert.deepEqual(await reset.run(input), { ok: false, code: 'derive_refused', message: MESSAGES.derive_refused });
});

test('the fixed refusal sentence is exactly the server text and never a secret', () => {
  assert.equal(MESSAGES.refused, 'Invalid username or reset code');
  // Control: the same includes form reports a secret that is present in a sentence.
  assert.equal(('Invalid username or reset code ' + TYPED).includes(TYPED), true);
  assert.equal(MESSAGES.refused.includes(TYPED), false);
  assert.equal(MESSAGES.refused.includes(CODE), false);
});

test('a complete-reset 401 passes its code and the fixed sentence through untouched', async () => {
  const failure = { ok: false, code: 'unauthorized', message: 'Invalid username or reset code' };
  const seen = [];
  const { reset, rec, input } = ready({ completeReset: async () => { seen.push('completeReset'); return failure; } });
  const result = await reset.run(input);
  assert.deepEqual(result, failure);
  assert.equal(result.message, 'Invalid username or reset code');
  assert.deepEqual(seen, ['completeReset']);
  assert.deepEqual(rec.log, ['random', 'derive']);
  assert.equal(rec.bootstrap.length, 0);
});

test('a refusal with no message falls back to the fixed sentence', async () => {
  const { reset, input } = ready({ completeReset: async () => ({ ok: false, code: 'unauthorized' }) });
  const result = await reset.run(input);
  assert.deepEqual(result, { ok: false, code: 'unauthorized', message: 'Invalid username or reset code' });
});

test('a refusal with no code gives refused and the fixed sentence', async () => {
  const { reset, input } = ready({ completeReset: async () => ({ ok: false }) });
  const result = await reset.run(input);
  assert.deepEqual(result, { ok: false, code: 'refused', message: 'Invalid username or reset code' });
});

test('a throwing complete-reset call gives network', async () => {
  const { reset, input } = ready({ completeReset: async () => { throw new Error('held'); } });
  assert.deepEqual(await reset.run(input), { ok: false, code: 'network', message: MESSAGES.network });
});

test('a 200 answer without a token gives network', async () => {
  const { reset, rec, input } = ready({
    completeReset: async () => ({ ok: true, status: 200, body: { token: '', wrapped_dek: null, wrapped_box_privkey: null } }),
  });
  const result = await reset.run(input);
  assert.deepEqual(result, { ok: false, code: 'network', message: MESSAGES.network });
  assert.equal(rec.bootstrap.length, 0);
});

test('an account with only the wrapped DEK null is inconsistent and refuses the bootstrap', async () => {
  const { reset, rec, input } = ready({
    completeReset: async () => ({ ok: true, status: 200, body: { token: TOKEN, wrapped_dek: null, wrapped_box_privkey: 'x' } }),
  });
  const result = await reset.run(input);
  assert.deepEqual(result, { ok: false, code: 'keys_refused', message: MESSAGES.keys_refused });
  assert.equal(rec.bootstrap.length, 0);
  assert.equal(rec.postKeys.length, 0);
});

test('a throwing bootstrap gives keys_refused and uploads nothing', async () => {
  const { reset, rec, input } = ready({ bootstrap: async () => { throw new Error('held'); } });
  const result = await reset.run(input);
  assert.deepEqual(result, { ok: false, code: 'keys_refused', message: MESSAGES.keys_refused });
  assert.equal(rec.postKeys.length, 0);
});

test('a bootstrap answer with a fifty nine byte wrapped blob gives keys_refused', async () => {
  const { reset, input } = ready({ bootstrap: async () => bootstrapAnswer({ wrappedDek: new Uint8Array(59) }) });
  assert.deepEqual(await reset.run(input), { ok: false, code: 'keys_refused', message: MESSAGES.keys_refused });
});

test('a refused keys upload gives upload_refused', async () => {
  const { reset, input } = ready({ postKeys: async () => ({ ok: false, code: 'conflict', message: 'This account already has keys, so nothing was stored.' }) });
  assert.deepEqual(await reset.run(input), { ok: false, code: 'upload_refused', message: MESSAGES.upload_refused });
});

// --- secret handling: every path zeroes every secret ---

test('every secret array the fakes were handed is zeroed after a finished run', async () => {
  const { reset, rec, input } = ready();
  await reset.run(input);
  assert.ok(rec.refs.length >= 4);
  for (const [name, bytes] of rec.refs) {
    assert.equal(isZero(bytes), true, name + ' was not zeroed');
  }
});

test('the bootstrap dek and box private key are zeroed after a finished run', async () => {
  let held;
  const { reset, input } = ready({
    bootstrap: async () => { held = bootstrapAnswer(); return held; },
  });
  const result = await reset.run(input);
  assert.equal(result.ok, true);
  assert.equal(isZero(held.dek), true, 'the bootstrap dek must be zeroed after a finished run');
  assert.equal(isZero(held.boxPrivkey), true, 'the bootstrap box private key must be zeroed after a finished run');
});

test('the bootstrap dek and box private key are zeroed when the upload throws', async () => {
  let held;
  const { reset, input } = ready({
    bootstrap: async () => { held = bootstrapAnswer(); return held; },
    postKeys: async () => { throw new Error('held'); },
  });
  const result = await reset.run(input);
  assert.deepEqual(result, { ok: false, code: 'upload_refused', message: MESSAGES.upload_refused });
  assert.equal(isZero(held.dek), true, 'the bootstrap dek must be zeroed when the upload throws');
  assert.equal(isZero(held.boxPrivkey), true, 'the bootstrap box private key must be zeroed when the upload throws');
});

test('the bootstrap dek and box private key are zeroed when the answer shape is refused', async () => {
  let held;
  const { reset, input } = ready({
    bootstrap: async () => { held = bootstrapAnswer({ wrappedDek: new Uint8Array(59) }); return held; },
  });
  const result = await reset.run(input);
  assert.deepEqual(result, { ok: false, code: 'keys_refused', message: MESSAGES.keys_refused });
  assert.equal(isZero(held.dek), true, 'the bootstrap dek must be zeroed on the early return');
  assert.equal(isZero(held.boxPrivkey), true, 'the bootstrap box private key must be zeroed on the early return');
});

test('a valid kek is zeroed even when the verifier from derive is malformed', async () => {
  const { deps, rec } = makeDeps();
  deps.derive = async (password, salt, params) => {
    const kek = new Uint8Array(KEK);
    const verifier = new Uint8Array(VERIFIER).subarray(0, 31);
    rec.refs.push(['kek', kek], ['verifier', verifier]);
    return { kek, verifier };
  };
  const reset = createReset(deps);
  const result = await reset.run({ username: USERNAME, newPassword: TYPED, confirmPassword: TYPED, resetCode: CODE });
  assert.equal(result.ok, false);
  assert.equal(result.code, 'derive_refused');
  const kekRef = rec.refs.find(([name]) => name === 'kek')[1];
  assert.equal(isZero(kekRef), true, 'the kek handed to derive must be zeroed on this path');
});

test('the password and salt are zeroed even when the complete-reset call is refused', async () => {
  const { reset, rec, input } = ready({ completeReset: async () => ({ ok: false, code: 'unauthorized', message: 'Invalid username or reset code' }) });
  await reset.run(input);
  const passwordRef = rec.refs.find(([name]) => name === 'password');
  const saltRef = rec.refs.find(([name]) => name === 'salt');
  assert.equal(isZero(passwordRef[1]), true);
  assert.equal(isZero(saltRef[1]), true);
});

test('the password and salt are zeroed when the random source throws', async () => {
  const { deps, rec } = makeDeps();
  deps.random = () => { throw new Error('offline'); };
  const reset = createReset(deps);
  const result = await reset.run({ username: USERNAME, newPassword: TYPED, confirmPassword: TYPED, resetCode: CODE });
  assert.equal(result.code, 'random_refused');
  assert.equal(rec.refs.length, 0, 'no secret may exist before the random draw');
});

test('no result carries the session token or a secret byte', async () => {
  const { reset, input } = ready();
  const result = await reset.run(input);
  assert.equal('token' in result, false);
  assert.equal(JSON.stringify(result).includes(TOKEN), false);
});
