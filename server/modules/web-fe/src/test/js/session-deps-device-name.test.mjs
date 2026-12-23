import test from 'node:test';
import assert from 'node:assert/strict';
import { createSessionDeps } from '../../main/resources/web/js/session-deps.js';

// Red test: the website's own sign-in (session deps login) must send device_name, like setup and reset do.
test('session login sends device_name "Firefox on Linux" (coarse label, max 40 chars)', async () => {
  // navigator is a getter-only global on newer Node, so define it rather than assign it.
  Object.defineProperty(globalThis, 'navigator', {
    value: { userAgent: 'Mozilla/5.0 (X11; Linux x86_64; rv:121.0) Gecko/20100101 Firefox/121.0' },
    configurable: true,
    writable: true,
  });

  const calls = [];
  const fetchFn = (url, init) => {
    calls.push({ url, init });
    return Promise.resolve({
      status: 200,
      headers: { get: () => null },
      json: async () => ({ token: 'test' }),
    });
  };

  const deps = createSessionDeps(fetchFn, {});
  await deps.login('user', 'verifier');

  assert.equal(calls.length, 1);
  assert.equal(calls[0].url, '/v1/auth/login');
  const body = JSON.parse(calls[0].init.body);

  // device_name must be present, a non-empty string of at most 40 chars
  assert.ok('device_name' in body, 'device_name missing from login body');
  assert.equal(typeof body.device_name, 'string');
  assert.ok(body.device_name.length > 0, 'device_name is empty');
  assert.ok(body.device_name.length <= 40, `device_name too long: ${body.device_name.length} chars`);

  assert.equal(body.device_name, 'Firefox on Linux');
});
