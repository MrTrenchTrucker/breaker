import test from 'node:test';
import assert from 'node:assert/strict';
import { MESSAGES, networkFailure } from '../../main/resources/web/js/signin.js';
import { CODE_TEXT, KEYLESS_LOGIN, bootstrapDeps, loginAnswer, makeInput, readySignin } from './signin-fixtures.mjs';

const URL = 'breaker://handoff?code=' + CODE_TEXT;
const typeError = () => new TypeError('a step broke');

// Each entry replaces a step of the flow with a function that throws a TypeError.
const THROWING_STEPS = {
  getSalt: { getSalt: async () => { throw typeError(); } },
  derive: { derive: async () => { throw typeError(); } },
  login: { login: async () => { throw typeError(); } },
  boxPublicKey: { boxPublicKey: async () => { throw typeError(); } },
  seal: { seal: async () => { throw typeError(); } },
  startHandoff: { startHandoff: async () => { throw typeError(); } },
};

for (const [name, overrides] of Object.entries(THROWING_STEPS)) {
  test('a TypeError from the ' + name + ' step ends in the generic line with code unexpected', async () => {
    const { rec, signin } = readySignin(overrides);
    assert.deepEqual(await signin.run(makeInput()), { ok: false, code: 'unexpected', message: MESSAGES.unexpected });
    assert.equal(rec.replaced.length, 0);
  });
}

test('a TypeError from the bootstrap step stays keys refused, as before', async () => {
  const { rec, signin } = readySignin({
    ...bootstrapDeps(),
    loginBody: KEYLESS_LOGIN,
    bootstrap: async () => { throw typeError(); },
  });
  assert.deepEqual(await signin.run(makeInput()), { ok: false, code: 'keys_refused', message: MESSAGES.keys_refused });
  assert.equal(rec.replaced.length, 0);
});

test('a TypeError from the location replace ends in the generic line with code unexpected', async () => {
  const { rec, signin } = readySignin({ location: { replace() { throw typeError(); } } });
  assert.deepEqual(await signin.run(makeInput()), { ok: false, code: 'unexpected', message: MESSAGES.unexpected });
  assert.deepEqual(rec.replaced, []);
});

test('a network stop raised by a step gives the network sentence', async () => {
  const { signin } = readySignin({ getSalt: async () => { throw networkFailure(); } });
  assert.deepEqual(await signin.run(makeInput()), { ok: false, code: 'network', message: MESSAGES.network });
});

test('bad credentials and locked keep their exact sentences', async () => {
  for (const [status, code] of [[401, 'bad_credentials'], [423, 'locked']]) {
    const { signin } = readySignin({ login: async () => ({ status, body: null }) });
    assert.deepEqual(await signin.run(makeInput()), { ok: false, code, message: MESSAGES[code] });
  }
});

test('a box key mismatch keeps its exact sentence', async () => {
  const { signin } = readySignin({ boxPublicKey: async () => new Uint8Array(32) });
  assert.deepEqual(await signin.run(makeInput()), { ok: false, code: 'box_key_mismatch', message: MESSAGES.box_key_mismatch });
});

test('a stored wrapped key that will not open is keys refused, not the generic line', async () => {
  const { signin } = readySignin({ login: async () => loginAnswer({ wrapped_dek: 'not base64 at all' }) });
  assert.deepEqual(await signin.run(makeInput()), { ok: false, code: 'keys_refused', message: MESSAGES.keys_refused });
});

// Documented exceptions: a failed logout and a failed conversion never end the sign-in.
for (const [name, overrides] of [
  ['logout', { logout: () => { throw typeError(); } }],
  ['conversion', { convert: async () => { throw typeError(); } }],
]) {
  test('a TypeError from the ' + name + ' does not end the sign-in', async () => {
    const { rec, signin } = readySignin(overrides);
    const result = await signin.run(makeInput());
    assert.equal(result.ok, true);
    assert.deepEqual(rec.replaced, [URL]);
  });
}
