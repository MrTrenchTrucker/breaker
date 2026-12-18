import test from 'node:test';
import assert from 'node:assert/strict';
import { MESSAGES } from '../../main/resources/web/js/signin.js';
import { CODE_TEXT, KEYLESS_LOGIN, bootstrapDeps, makeInput, readySignin } from './signin-fixtures.mjs';

const URL = 'breaker://handoff?code=' + CODE_TEXT;
const GENERIC = 'Sign-in could not finish. Try again.';
const thrower = () => async () => { throw new TypeError('x'); };

// Each step that must end in the generic line when it throws a TypeError. Every other dep is the default fake.
const STEPS = ['getSalt', 'derive', 'login', 'boxPublicKey', 'seal', 'startHandoff'];

for (const step of STEPS) {
  test('a TypeError from the ' + step + ' step ends in the generic line and never opens the hand-off', async () => {
    const { rec, signin } = readySignin({ [step]: thrower() });
    const result = await signin.run(makeInput());
    assert.equal(result.ok, false);
    assert.equal(result.code, 'unexpected');
    assert.equal(result.message, GENERIC);
    assert.equal(result.message, MESSAGES.unexpected);
    assert.deepEqual(rec.replaced, [], 'location.replace must not be called');
  });
}

// Documented non-blocking steps: the conversion never blocks, and a failed logout never changes the result.
// A TypeError from either step leaves the sign-in successful, and the hand-off opens.
for (const step of ['convert', 'logout']) {
  test('a TypeError from the ' + step + ' step does not turn a successful sign-in into a failure', async () => {
    const { rec, signin } = readySignin({ [step]: thrower() });
    const result = await signin.run(makeInput());
    assert.equal(result.ok, true);
    assert.deepEqual(rec.replaced, [URL]);
  });
}

test('a throwing bootstrap gives code keys_refused', async () => {
  const { rec, signin } = readySignin({
    ...bootstrapDeps(),
    loginBody: KEYLESS_LOGIN,
    bootstrap: thrower(),
  });
  const result = await signin.run(makeInput());
  assert.equal(result.ok, false);
  assert.equal(result.code, 'keys_refused');
  assert.deepEqual(rec.replaced, []);
});
