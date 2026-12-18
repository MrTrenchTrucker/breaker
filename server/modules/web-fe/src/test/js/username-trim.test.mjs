import test from 'node:test';
import assert from 'node:assert/strict';
import * as link from '../../main/resources/web/js/signin-link.js';
import { createReset, MESSAGES as RESET_MESSAGES } from '../../main/resources/web/js/reset.js';
import { createRegister, MESSAGES as REGISTER_MESSAGES } from '../../main/resources/web/js/register.js';
import { createSignin, MESSAGES as SIGNIN_MESSAGES } from '../../main/resources/web/js/signin.js';
import { createWebSession, MESSAGES as SESSION_MESSAGES } from '../../main/resources/web/js/web-session.js';
import {
  KEK, SALT, VALID_HASH, VERIFIER, bootstrapAnswer, makeDeps, readySignin, sessionText, typedText,
} from './signin-fixtures.mjs';

const PASSWORD = 'typed sample text long enough';
const PADDED_PASSWORD = '  x  twelve chars  ';
const CODE = 'reset sample code';

// Fakes for the complete-reset flow: the salt source, the stretch, the server call and the first-login bootstrap.
function resetDeps() {
  const rec = { derive: [], completeReset: [] };
  const deps = {
    random: () => new Uint8Array(SALT),
    derive: async (password) => {
      rec.derive.push({ password: new Uint8Array(password) });
      return { kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) };
    },
    completeReset: async (members) => {
      rec.completeReset.push({ username: members.username, resetCode: members.resetCode });
      return { ok: true, status: 200, body: { token: sessionText, role: 'user', wrapped_dek: null, wrapped_box_privkey: null } };
    },
    bootstrap: async () => bootstrapAnswer(),
    postKeys: async () => ({ ok: true, keyVersion: 1 }),
  };
  return { deps, rec };
}

// Fakes for the registration flow: the salt source, the stretch, the register call and the first login.
function registerDeps() {
  const rec = { derive: [], register: [], login: [] };
  const deps = {
    random: () => new Uint8Array(SALT),
    derive: async (password) => {
      rec.derive.push({ password: new Uint8Array(password) });
      return { kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) };
    },
    register: async (members) => {
      rec.register.push({ username: members.username });
      return { ok: true, username: members.username, role: 'user' };
    },
    login: async (username) => {
      rec.login.push({ username });
      return { status: 200, body: { token: sessionText, wrapped_dek: null, wrapped_box_privkey: null, box_pubkey: null } };
    },
    bootstrap: async () => bootstrapAnswer(),
    postKeys: async () => ({ ok: true, keyVersion: 1 }),
  };
  return { deps, rec };
}

test('cleanUsername trims spaces, tabs and line ends from both ends of a username', () => {
  assert.equal(link.cleanUsername('SampleName '), 'SampleName', 'signin-link: trailing space');
  assert.equal(link.cleanUsername(' SampleName'), 'SampleName', 'signin-link: leading space');
  assert.equal(link.cleanUsername('\tSampleName\n'), 'SampleName', 'signin-link: tab and line end');
});

test('cleanUsername keeps a space inside a username', () => {
  assert.equal(link.cleanUsername('Mr Trench'), 'Mr Trench', 'signin-link: inner space');
});

test('cleanUsername returns a value that is not a string as it is', () => {
  assert.equal(link.cleanUsername(42), 42, 'signin-link: number');
  assert.equal(link.cleanUsername(null), null, 'signin-link: null');
  assert.equal(link.cleanUsername(undefined), undefined, 'signin-link: undefined');
});

test('web sign-in sends the trimmed username to the salt call and the login call', async () => {
  for (const typed of ['SampleName ', ' SampleName']) {
    const { deps, rec } = makeDeps();
    const session = createWebSession(deps);
    const result = await session.signIn(typed, typedText);
    assert.equal(result.ok, true, 'web-session: sign-in of ' + JSON.stringify(typed) + ' must succeed');
    assert.deepEqual(rec.salt, ['SampleName'], 'web-session: salt call');
    assert.deepEqual(rec.login.map((call) => call.username), ['SampleName'], 'web-session: login call');
    assert.equal(session.username(), 'SampleName', 'web-session: session username');
  }
});

test('the sign-in hand-off sends the trimmed username to the salt call and the login call', async () => {
  for (const typed of ['SampleName ', ' SampleName']) {
    const { signin, rec } = readySignin();
    const result = await signin.run({ username: typed, typedText });
    assert.equal(result.ok, true, 'signin: run must succeed for ' + JSON.stringify(typed));
    assert.deepEqual(rec.salt, ['SampleName'], 'signin: salt call');
    assert.deepEqual(rec.login.map((call) => call.username), ['SampleName'], 'signin: login call');
  }
});

test('a salt answer of 404 after trimming gives the sign-in page sentence for bad credentials', async () => {
  const { deps, rec } = makeDeps();
  deps.getSalt = async (username) => { rec.salt.push(username); return { status: 404, body: {} }; };
  const signin = createSignin(deps);
  signin.readLink(VALID_HASH);
  const result = await signin.run({ username: 'SampleName ', typedText });
  assert.equal(result.ok, false, 'signin: a 404 on salt must refuse');
  assert.equal(result.code, 'bad_credentials', 'signin: code');
  assert.equal(result.message, SIGNIN_MESSAGES.bad_credentials, 'signin: sentence');
  assert.deepEqual(rec.salt, ['SampleName'], 'signin: salt call');
});

test('a web sign-in with a salt answer of 404 after trimming gives the web sentence for bad credentials', async () => {
  const { deps, rec } = makeDeps();
  deps.getSalt = async (username) => { rec.salt.push(username); return { status: 404, body: {} }; };
  const session = createWebSession(deps);
  const result = await session.signIn('SampleName ', typedText);
  assert.equal(result.ok, false, 'web-session: a 404 on salt must refuse');
  assert.equal(result.code, 'bad_credentials', 'web-session: code');
  assert.equal(result.message, SESSION_MESSAGES.bad_credentials, 'web-session: sentence');
  assert.deepEqual(rec.salt, ['SampleName'], 'web-session: salt call');
});

test('web sign-in derives from the exact bytes of a password with spaces at both ends', async () => {
  const { deps, rec } = makeDeps();
  const session = createWebSession(deps);
  await session.signIn('SampleName', PADDED_PASSWORD);
  // The expected bytes come from TextEncoder, not from the module under test, so a trim inside passwordToBytes fails here.
  assert.deepEqual(rec.derive[0].password, new TextEncoder().encode(PADDED_PASSWORD), 'web-session: password bytes');
  // Control: the trimmed text gives other bytes, so the equality above proves the password is not trimmed.
  assert.notDeepEqual(rec.derive[0].password, new TextEncoder().encode(PADDED_PASSWORD.trim()), 'web-session: password not trimmed');
});

test('registration derives from the exact bytes of a password with spaces at both ends', async () => {
  const { deps, rec } = registerDeps();
  const register = createRegister(deps);
  await register.run({ username: 'alice', typedText: '  typed sample text long enough  ' });
  // The expected bytes come from TextEncoder, not from the module under test; the text is ASCII, so NFC leaves it as is.
  assert.deepEqual(rec.derive[0].password, new TextEncoder().encode('  typed sample text long enough  '), 'register: password bytes');
  // Control: the trimmed text gives other bytes, so the equality above proves the password is not trimmed.
  assert.notDeepEqual(rec.derive[0].password, new TextEncoder().encode('typed sample text long enough'), 'register: password not trimmed');
});

test('a reset with a username that has spaces at both ends sends the trimmed name to the reset call', async () => {
  const { deps, rec } = resetDeps();
  const reset = createReset(deps);
  const result = await reset.run({ username: ' alice ', newPassword: PASSWORD, confirmPassword: PASSWORD, resetCode: CODE });
  assert.equal(result.ok, true, 'reset: a valid reset must succeed');
  assert.deepEqual(rec.completeReset.map((call) => call.username), ['alice'], 'reset: complete-reset username');
});

test('a registration with a username that has spaces at both ends sends the trimmed name to the register and login calls', async () => {
  const { deps, rec } = registerDeps();
  const register = createRegister(deps);
  const result = await register.run({ username: ' alice ', typedText: PASSWORD });
  assert.equal(result.ok, true, 'register: a valid registration must succeed');
  assert.deepEqual(rec.register.map((call) => call.username), ['alice'], 'register: register username');
  assert.deepEqual(rec.login.map((call) => call.username), ['alice'], 'register: login username');
});

test('a registration with a space inside the username is refused before any work', async () => {
  const { deps, rec } = registerDeps();
  const register = createRegister(deps);
  const result = await register.run({ username: ' a b ', typedText: PASSWORD });
  // Control: an inner space is refused before and after the trim, so this test passes on both trees.
  assert.deepEqual(result, { ok: false, code: 'bad_username', message: REGISTER_MESSAGES.bad_username }, 'register: refusal');
  assert.deepEqual(rec.derive, [], 'register: nothing derived');
  assert.deepEqual(rec.register, [], 'register: nothing sent');
});

test('a reset with a username that has a space inside is refused before any work', async () => {
  const { deps, rec } = resetDeps();
  const reset = createReset(deps);
  const result = await reset.run({ username: ' a b ', newPassword: PASSWORD, confirmPassword: PASSWORD, resetCode: CODE });
  assert.deepEqual(result, { ok: false, code: 'bad_username', message: RESET_MESSAGES.bad_username }, 'reset: refusal');
  assert.deepEqual(rec.derive, [], 'reset: nothing derived');
  assert.deepEqual(rec.completeReset, [], 'reset: nothing sent');
});
