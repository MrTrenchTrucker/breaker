// The page's session probe: the device list asked with the token, under the page's own timeout. It answers the status and
// a shape flag, which is true only for a 200 whose body is an object holding a devices array, the shape the devices view
// takes. A timeout or a network error throws, and the session reads a throw as offline.
import test from 'node:test';
import assert from 'node:assert/strict';
import { createSessionProbe } from '../../main/resources/web/js/session-probe.js';
import { FETCH_TIMEOUT_MS } from '../../main/resources/web/js/fetch-timeout.js';

const TOKEN = 'session sample text';
const LIST = { devices: [{ id: 'device-one', name: 'phone', last_seen: '2026-12-01T00:00:00Z', current: true }] };

// A fetch that answers the status given, with a body read through json() as the device calls read it. It keeps each call.
function answering(status, json) {
  const calls = [];
  const fetchFn = async (url, init) => {
    calls.push({ url, init });
    return { status, json };
  };
  return { fetchFn, calls };
}

test('the probe asks the device list with the session token as a bearer', async () => {
  const { fetchFn, calls } = answering(200, async () => LIST);
  await createSessionProbe({ fetchFn })(TOKEN);
  assert.equal(calls.length, 1, 'the probe made no call');
  assert.equal(calls[0].url, '/v1/auth/devices', 'the probe asked another route');
  assert.equal(calls[0].init.headers.Authorization, 'Bearer ' + TOKEN, 'the probe carried another token');
});

test('a 200 with a device list has shape true', async () => {
  const { fetchFn } = answering(200, async () => LIST);
  assert.deepEqual(await createSessionProbe({ fetchFn })(TOKEN), { status: 200, shape: true });
});

test('a 200 with a body that is not JSON has shape false', async () => {
  const { fetchFn } = answering(200, async () => { throw new SyntaxError('the body is not JSON'); });
  assert.deepEqual(await createSessionProbe({ fetchFn })(TOKEN), { status: 200, shape: false });
});

test('a 200 with an object that holds no device list has shape false', async () => {
  const { fetchFn } = answering(200, async () => ({ items: [] }));
  assert.deepEqual(await createSessionProbe({ fetchFn })(TOKEN), { status: 200, shape: false });
});

test('a 200 with a bare array has shape false, because the devices view reads the list only inside an object', async () => {
  const { fetchFn } = answering(200, async () => LIST.devices);
  assert.deepEqual(await createSessionProbe({ fetchFn })(TOKEN), { status: 200, shape: false });
});

test('a refusal or an unavailable answer carries its status and has shape false, even with a device list', async () => {
  for (const status of [401, 429, 503]) {
    const { fetchFn } = answering(status, async () => LIST);
    assert.deepEqual(await createSessionProbe({ fetchFn })(TOKEN), { status, shape: false }, 'status ' + status);
  }
});

test('a request that hangs past the page timeout makes the probe throw', async () => {
  const controller = new AbortController();
  const original = globalThis.AbortSignal.timeout;
  const asked = [];
  globalThis.AbortSignal.timeout = (ms) => { asked.push(ms); return controller.signal; };
  try {
    const fetchFn = (url, init) => new Promise((resolve, reject) => {
      init.signal.addEventListener('abort', () => {
        reject(Object.assign(new Error('The operation timed out.'), { name: 'AbortError' }));
      });
    });
    const pending = createSessionProbe({ fetchFn })(TOKEN);
    controller.abort();
    await assert.rejects(pending, { name: 'AbortError' });
    assert.deepEqual(asked, [FETCH_TIMEOUT_MS], 'the probe did not ask for the page timeout');
  } finally {
    globalThis.AbortSignal.timeout = original;
  }
});

test('a network error makes the probe throw', async () => {
  const fetchFn = async () => { throw new TypeError('the network is down'); };
  await assert.rejects(createSessionProbe({ fetchFn })(TOKEN), TypeError);
});
