import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createAdminUpdatesNet } from '../../main/resources/web/js/admin-updates-net.js';

const BASE = 'https://breaker.example';

// A fake response: a status, a headers.get that answers nothing, and a json that parses the text
// or throws when the text is not JSON.
function fakeResponse({ status = 200, text = '{}' } = {}) {
  return {
    status,
    headers: { get() { return null; } },
    json: async () => JSON.parse(text),
  };
}

// A fake fetch that records every call with the value of this inside the call, and answers
// with the response.
function recordingFetch(response) {
  const calls = [];
  const fetchFn = function (url, init) {
    calls.push({ url, init, self: this });
    return Promise.resolve(response);
  };
  return { fetchFn, calls };
}

test('getLatest sends the exact GET to /v1/updates/latest.json with no Authorization, no body, credentials omit, cache no-store', async () => {
  const manifest = { version: '1.2.3', version_code: 42, notes: 'Bug fixes and improvements' };
  const { fetchFn, calls } = recordingFetch(fakeResponse({ status: 200, text: JSON.stringify(manifest) }));
  const answer = await createAdminUpdatesNet({ baseUrl: BASE, fetchFn }).getLatest();
  assert.equal(calls.length, 1);
  assert.equal(calls[0].self, undefined);
  assert.equal(calls[0].url, BASE + '/v1/updates/latest.json');
  assert.equal(calls[0].init.method, 'GET');
  assert.deepEqual(calls[0].init.headers, {});
  assert.equal(calls[0].init.credentials, 'omit');
  assert.equal(calls[0].init.cache, 'no-store');
  assert.equal('body' in calls[0].init, false);
  assert.deepEqual(answer, { status: 200, body: manifest });
});

test('createAdminUpdatesNet never reads or sends any token: request init has exactly method, credentials, cache', async () => {
  const { fetchFn, calls } = recordingFetch(fakeResponse({ status: 200, text: JSON.stringify({ version: '1.0.0', version_code: 1, notes: 'x' }) }));
  await createAdminUpdatesNet({ baseUrl: BASE, fetchFn }).getLatest();
  const init = calls[0].init;
  // The init object must have exactly these keys and no Authorization header
  const keys = Object.keys(init).sort();
  assert.deepEqual(keys, ['cache', 'credentials', 'headers', 'method']);
  assert.equal(init.method, 'GET');
  assert.equal(init.credentials, 'omit');
  assert.equal(init.cache, 'no-store');
  assert.deepEqual(init.headers, {});
});

test('a 200 answer that is not JSON gives a null body', async () => {
  const { fetchFn } = recordingFetch(fakeResponse({ status: 200, text: 'plain words' }));
  assert.deepEqual(
    await createAdminUpdatesNet({ baseUrl: BASE, fetchFn }).getLatest(),
    { status: 200, body: null },
  );
});

test('a 404 answer gives body null', async () => {
  const { fetchFn } = recordingFetch(fakeResponse({ status: 404, text: 'not found' }));
  assert.deepEqual(
    await createAdminUpdatesNet({ baseUrl: BASE, fetchFn }).getLatest(),
    { status: 404, body: null },
  );
});

test('a 503 answer gives body null', async () => {
  const { fetchFn } = recordingFetch(fakeResponse({ status: 503, text: 'unavailable' }));
  assert.deepEqual(
    await createAdminUpdatesNet({ baseUrl: BASE, fetchFn }).getLatest(),
    { status: 503, body: null },
  );
});

test('a 500 answer gives body null', async () => {
  const { fetchFn } = recordingFetch(fakeResponse({ status: 500, text: 'error' }));
  assert.deepEqual(
    await createAdminUpdatesNet({ baseUrl: BASE, fetchFn }).getLatest(),
    { status: 500, body: null },
  );
});

test('a rejecting fetch rejects getLatest', async () => {
  const net = createAdminUpdatesNet({ baseUrl: BASE, fetchFn: () => Promise.reject(new Error('offline')) });
  await assert.rejects(net.getLatest(), /offline/);
});

test('admin-updates-net.js contains no forbidden tokens', () => {
  const source = readFileSync(new URL('../../main/resources/web/js/admin-updates-net.js', import.meta.url), 'utf8');
  for (const token of ['innerHTML', 'outerHTML', 'insertAdjacentHTML', 'localStorage', 'sessionStorage', 'document.cookie', 'window.confirm', 'console.']) {
    assert.equal(source.includes(token), false, 'forbidden token present: ' + token);
  }
});
