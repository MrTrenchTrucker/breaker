import test from 'node:test';
import assert from 'node:assert/strict';
import { createResetNet } from '../../main/resources/web/js/reset-net.js';
import { encodeBase64Padded } from '../../main/resources/web/js/signin-link.js';

// Red test: complete-reset sends device_name when provided
test('complete-reset sends device_name with coarse browser label (when label function provided)', async () => {
  const patterned = (base, size) => Uint8Array.from({ length: size }, (_, i) => (base + i) & 255);
  const SALT = patterned(0x20, 16);
  const VERIFIER = patterned(0x30, 32);
  const RESET_CODE = encodeBase64Padded(patterned(0x40, 32)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');

  const calls = [];
  const fetchFn = (url, init) => {
    calls.push({ url, init });
    return Promise.resolve({
      status: 200,
      headers: { get: () => null },
      json: async () => ({ token: 'test', role: 'user' }),
    });
  };

  const members = {
    username: 'user',
    resetCode: RESET_CODE,
    salt: SALT,
    kdfParams: { memory_kib: 65536, iterations: 3, parallelism: 1 },
    kdfVersion: 1,
    verifier: VERIFIER,
  };

  // Pass a label function
  const getBrowserLabel = () => 'Firefox on Linux';

  await createResetNet({ baseUrl: '', fetchFn, getBrowserLabel }).completeReset(members);

  assert.equal(calls.length, 1);
  const body = JSON.parse(calls[0].init.body);

  // device_name must be present when label function is provided
  assert.ok('device_name' in body, 'device_name missing from complete-reset body');
  assert.equal(typeof body.device_name, 'string');
  assert.ok(body.device_name.length > 0, 'device_name is empty');
  assert.ok(body.device_name.length <= 40, `device_name too long: ${body.device_name.length} chars`);
});

// Note: device_name is now always sent by reset-net.js (not conditional on caller providing it)
