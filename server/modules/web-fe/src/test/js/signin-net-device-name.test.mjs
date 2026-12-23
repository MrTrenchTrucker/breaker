import test from 'node:test';
import assert from 'node:assert/strict';
import { createNet } from '../../main/resources/web/js/signin-net.js';

// Red test: login sends device_name with a coarse browser label (max 40 chars)
test('login sends device_name with a coarse browser label (max 40 chars)', async () => {
  const calls = [];
  const fetchFn = (url, init) => {
    calls.push({ url, init });
    return Promise.resolve({
      status: 200,
      headers: { get: () => null },
      json: async () => ({ token: 'test' }),
    });
  };

  // Pass a label function that returns a test label
  const getBrowserLabel = () => 'Firefox on Linux';

  await createNet(fetchFn, getBrowserLabel).login('user', 'verifier');

  assert.equal(calls.length, 1);
  const body = JSON.parse(calls[0].init.body);

  // device_name must be present
  assert.ok('device_name' in body, 'device_name missing from login body');
  assert.equal(typeof body.device_name, 'string');

  // device_name must be max 40 chars
  assert.ok(body.device_name.length <= 40, `device_name too long: ${body.device_name.length} chars`);

  // device_name must not be empty
  assert.ok(body.device_name.length > 0, 'device_name is empty');
});
