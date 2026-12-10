import test from 'node:test';
import assert from 'node:assert/strict';
import { createWebSession, MESSAGES } from '../../main/resources/web/js/web-session.js';
import {
  BOOTSTRAP_DEK, BOX_PUB, DEK, KEK, VERIFIER, bootstrapAnswer, deferred, flipped, isZero, loginAnswer, patterned,
  saltAnswer, sessionText,
} from './signin-fixtures.mjs';

const KEYLESS = { wrapped_dek: null, wrapped_box_privkey: null, box_pubkey: null, key_version: 0 };

function makeDeps(overrides = {}) {
  const rec = { log: [], logout: [], kekRefs: [], verifierRefs: [], passwordRefs: [], boxRefs: [], convert: [], postKeys: [] };
  const deps = {
    getSalt: async () => { rec.log.push('salt'); return saltAnswer(); },
    derive: async (password) => {
      rec.log.push('derive');
      rec.passwordRefs.push(password);
      const kek = new Uint8Array(KEK);
      const verifier = new Uint8Array(VERIFIER);
      rec.kekRefs.push(kek);
      rec.verifierRefs.push(verifier);
      return { kek, verifier };
    },
    login: async () => { rec.log.push('login'); return loginAnswer(deps.loginBody); },
    logout: (token) => { rec.logout.push(token); rec.log.push('logout'); },
    boxPublicKey: async (key) => { rec.boxRefs.push(key); rec.log.push('box'); return new Uint8Array(BOX_PUB); },
    bootstrap: async () => { rec.log.push('bootstrap'); return bootstrapAnswer(); },
    postKeys: async (token, members) => { rec.postKeys.push({ token, members }); rec.log.push('keys'); return { ok: true, keyVersion: 1 }; },
    convert: async (token, keys) => {
      rec.convert.push({ token, dek: new Uint8Array(keys.dek), keyVersion: keys.keyVersion });
      rec.log.push('convert');
      return { status: 'ok', converted: 2, skipped: 1, failed: 0 };
    },
    ...overrides,
  };
  return { deps, rec };
}

async function refused(overrides, code, loginBody) {
  const { deps, rec } = makeDeps(overrides);
  if (loginBody) deps.loginBody = loginBody;
  const session = createWebSession(deps);
  const result = await session.signIn('account one', 'typed sample text');
  assert.equal(result.ok, false);
  assert.equal(result.code, code);
  assert.equal(result.message, MESSAGES[code]);
  assert.equal(session.signedIn(), false);
  assert.equal(session.getToken(), null);
  assert.equal(session.dek(), null);
  return { rec, session };
}

test('a stored account signs in and keeps the token, a copy of the data key and the role', async () => {
  const { deps, rec } = makeDeps();
  deps.loginBody = { role: 'admin', reset_at: 'R' };
  const session = createWebSession(deps);
  const result = await session.signIn('account one', 'typed sample text');
  assert.equal(result.ok, true);
  assert.deepEqual(result.info, {
    username: 'account one', role: 'admin', resetAt: 'R', rekeyedAt: null, conversion: { converted: 2, skipped: 1, failed: 0 },
  });
  assert.equal(session.signedIn(), true);
  assert.equal(session.getToken(), sessionText);
  assert.deepEqual(session.dek(), DEK);
  assert.equal(session.keyVersion(), 1);
  assert.equal(session.isAdmin(), true);
  assert.equal(session.username(), 'account one');
  assert.deepEqual(rec.log, ['salt', 'derive', 'login', 'box', 'convert']);
  assert.equal(rec.logout.length, 0);
});

test('a user account is not admin', async () => {
  const { deps } = makeDeps();
  const session = createWebSession(deps);
  await session.signIn('account one', 'typed sample text');
  assert.equal(session.isAdmin(), false);
});

test('every working secret is zero-filled after a sign-in; only the kept data key copy is not', async () => {
  const { deps, rec } = makeDeps();
  const session = createWebSession(deps);
  await session.signIn('account one', 'typed sample text');
  for (const bytes of [...rec.kekRefs, ...rec.verifierRefs, ...rec.passwordRefs, ...rec.boxRefs]) {
    assert.ok(isZero(bytes), 'a working secret was left');
  }
  assert.equal(isZero(session.dek()), false);
});

test('the conversion gets the session token, the data key and the key version', async () => {
  const { deps, rec } = makeDeps();
  await createWebSession(deps).signIn('account one', 'typed sample text');
  assert.deepEqual(rec.convert, [{ token: sessionText, dek: DEK, keyVersion: 1 }]);
});

test('a conversion that throws counts one failure and the sign-in still succeeds', async () => {
  const { deps } = makeDeps({ convert: async () => { throw new Error('down'); } });
  const result = await createWebSession(deps).signIn('account one', 'typed sample text');
  assert.equal(result.ok, true);
  assert.deepEqual(result.info.conversion, { converted: 0, skipped: 0, failed: 1 });
});

test('a keyless account is bootstrapped and keeps the NEW data key at the uploaded version', async () => {
  const { deps, rec } = makeDeps();
  deps.loginBody = KEYLESS;
  const session = createWebSession(deps);
  const result = await session.signIn('account one', 'typed sample text');
  assert.equal(result.ok, true);
  assert.deepEqual(session.dek(), BOOTSTRAP_DEK);
  assert.equal(session.keyVersion(), 1);
  assert.equal(rec.postKeys[0].token, sessionText);
  assert.deepEqual(rec.log, ['salt', 'derive', 'login', 'bootstrap', 'keys', 'box', 'convert']);
});

test('a refused key upload stops with upload_refused and logs the session out', async () => {
  const { rec } = await refused({ postKeys: async () => ({ ok: false }) }, 'upload_refused', KEYLESS);
  assert.deepEqual(rec.logout, [sessionText]);
});

test('an upload answer with no usable key version is refused', async () => {
  await refused({ postKeys: async () => ({ ok: true, keyVersion: 0 }) }, 'upload_refused', KEYLESS);
});

test('a bootstrap that throws or answers a bad shape is keys_refused', async () => {
  await refused({ bootstrap: async () => { throw new Error('x'); } }, 'keys_refused', KEYLESS);
  await refused({ bootstrap: async () => bootstrapAnswer({ dek: patterned(1, 31) }) }, 'keys_refused', KEYLESS);
});

test('a wrong password, a locked account and a missing account each give their sentence and no token', async () => {
  const wrong = await refused({ login: async () => ({ status: 401, body: null }) }, 'bad_credentials');
  assert.equal(wrong.rec.logout.length, 0);
  await refused({ login: async () => ({ status: 423, body: null }) }, 'locked');
  const missing = await refused({ getSalt: async () => ({ status: 404, body: null }) }, 'bad_credentials');
  assert.equal(missing.rec.log.includes('derive'), false);
});

test('key settings out of range are refused before anything is derived', async () => {
  const { rec } = await refused({ getSalt: async () => saltAnswer({ kdf_params: { memory_kib: 1024, iterations: 3, parallelism: 1 } }) }, 'kdf_refused');
  assert.equal(rec.log.includes('derive'), false);
});

test('a derive answer of the wrong size is derive_refused', async () => {
  await refused({ derive: async () => ({ kek: patterned(1, 31), verifier: patterned(2, 32) }) }, 'derive_refused');
});

test('stored keys that do not open are keys_refused and the session is logged out', async () => {
  const { rec } = await refused({}, 'keys_refused', { wrapped_dek: 'AAAA' });
  assert.deepEqual(rec.logout, [sessionText]);
});

test('a box public key that does not match is box_key_mismatch and nothing is converted', async () => {
  const { rec } = await refused({ boxPublicKey: async () => flipped(BOX_PUB) }, 'box_key_mismatch');
  assert.equal(rec.log.includes('convert'), false);
  assert.deepEqual(rec.logout, [sessionText]);
});

test('an unfinished re-key is refused with its own sentence and the session is logged out', async () => {
  const { rec } = await refused({}, 'rekey_pending', { prev_wrapped_dek: 'something' });
  assert.equal(rec.log.includes('box'), false);
  assert.deepEqual(rec.logout, [sessionText]);
});

test('a network throw is the network sentence', async () => {
  await refused({ getSalt: async () => { throw new Error('offline'); } }, 'network');
});

test('end logs out once, zero-fills the kept data key and drops the session', async () => {
  const { deps, rec } = makeDeps();
  const session = createWebSession(deps);
  await session.signIn('account one', 'typed sample text');
  const kept = session.dek();
  session.end();
  session.end();
  assert.ok(isZero(kept));
  assert.deepEqual(rec.logout, [sessionText]);
  assert.equal(session.signedIn(), false);
  assert.equal(session.getToken(), null);
  assert.equal(session.isAdmin(), false);
});

test('drop zero-fills the data key without a logout call', async () => {
  const { deps, rec } = makeDeps();
  const session = createWebSession(deps);
  await session.signIn('account one', 'typed sample text');
  const kept = session.dek();
  session.drop();
  assert.ok(isZero(kept));
  assert.equal(rec.logout.length, 0);
  assert.equal(session.signedIn(), false);
});

test('a second sign-in while one runs is refused as busy', async () => {
  const hold = deferred();
  const { deps } = makeDeps({ getSalt: async () => { await hold.promise; return saltAnswer(); } });
  const session = createWebSession(deps);
  const first = session.signIn('account one', 'typed sample text');
  const secondRun = session.signIn('account one', 'typed sample text');
  hold.resolve();
  const second = await secondRun;
  assert.equal(second.code, 'busy');
  assert.equal((await first).ok, true);
});

test('end during a sign-in stops it, wipes what it held and logs out the token it got', async () => {
  const hold = deferred();
  const { deps, rec } = makeDeps({
    boxPublicKey: async (key) => { rec.boxRefs.push(key); await hold.promise; return new Uint8Array(BOX_PUB); },
  });
  const session = createWebSession(deps);
  const pending = session.signIn('account one', 'typed sample text');
  for (let i = 0; i < 200 && rec.boxRefs.length === 0; i += 1) await Promise.resolve();
  assert.equal(rec.boxRefs.length, 1, 'the run never reached the box key check');
  session.end();
  assert.ok(isZero(rec.boxRefs[0]));
  assert.deepEqual(rec.logout, [sessionText]);
  hold.resolve();
  const result = await pending;
  assert.equal(result.ok, false);
  assert.equal(result.code, 'network', 'the run went on after end');
  assert.equal(rec.convert.length, 0);
  assert.equal(session.signedIn(), false);
  assert.deepEqual(rec.logout, [sessionText]);
});

test('signing in again logs the earlier session out and wipes its data key first', async () => {
  const { deps, rec } = makeDeps();
  const session = createWebSession(deps);
  await session.signIn('account one', 'typed sample text');
  const first = session.dek();
  await session.signIn('account one', 'typed sample text');
  assert.ok(isZero(first));
  assert.deepEqual(rec.logout, [sessionText]);
  assert.equal(session.signedIn(), true);
});

test('a throwing or rejecting logout never breaks end', async () => {
  for (const logout of [() => { throw new Error('x'); }, () => Promise.reject(new Error('y'))]) {
    const { deps } = makeDeps({ logout });
    const session = createWebSession(deps);
    await session.signIn('account one', 'typed sample text');
    session.end();
    assert.equal(session.signedIn(), false);
  }
});
