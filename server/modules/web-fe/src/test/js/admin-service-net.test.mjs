import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createAdminServiceNet } from '../../main/resources/web/js/admin-service-net.js';

const BASE = 'https://breaker.example';
const SESSION = 'session-7';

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

test('getService sends the exact GET with bearer token and no body', async () => {
  const { fetchFn, calls } = recordingFetch(fakeResponse({ status: 200, text: '{"name":"whisper","base_url":"https://example","api_key_set":true,"enabled":true}' }));
  const answer = await createAdminServiceNet({ baseUrl: BASE, fetchFn }).getService(SESSION);
  assert.equal(calls.length, 1);
  assert.equal(calls[0].self, undefined);
  assert.equal(calls[0].url, BASE + '/v1/admin/transcription-service');
  assert.equal(calls[0].init.method, 'GET');
  assert.deepEqual(calls[0].init.headers, { Authorization: 'Bearer ' + SESSION });
  assert.equal(calls[0].init.credentials, 'omit');
  assert.equal(calls[0].init.cache, 'no-store');
  assert.equal('body' in calls[0].init, false);
  assert.equal('Content-Type' in calls[0].init.headers, false);
  assert.deepEqual(answer, { status: 200, body: { name: 'whisper', base_url: 'https://example', api_key_set: true, enabled: true } });
});

test('putService sends the exact PUT with a JSON body and content type', async () => {
  const { fetchFn, calls } = recordingFetch(fakeResponse({ status: 200, text: '{"name":"whisper","base_url":"https://example","api_key_set":true,"enabled":true}' }));
  const answer = await createAdminServiceNet({ baseUrl: BASE, fetchFn }).putService(SESSION, { name: 'whisper', base_url: 'https://example', enabled: true, api_key: 'secret' });
  assert.equal(calls.length, 1);
  assert.equal(calls[0].self, undefined);
  assert.equal(calls[0].url, BASE + '/v1/admin/transcription-service');
  assert.equal(calls[0].init.method, 'PUT');
  assert.deepEqual(calls[0].init.headers, { Authorization: 'Bearer ' + SESSION, 'Content-Type': 'application/json' });
  assert.equal(calls[0].init.credentials, 'omit');
  assert.equal(calls[0].init.cache, 'no-store');
  assert.equal(calls[0].init.body, JSON.stringify({ name: 'whisper', base_url: 'https://example', enabled: true, api_key: 'secret' }));
  assert.deepEqual(answer, { status: 200, body: { name: 'whisper', base_url: 'https://example', api_key_set: true, enabled: true } });
});

test('testService sends the exact POST with no body and no Content-Type', async () => {
  const { fetchFn, calls } = recordingFetch(fakeResponse({ status: 200, text: '{"reachable":true}' }));
  const answer = await createAdminServiceNet({ baseUrl: BASE, fetchFn }).testService(SESSION);
  assert.equal(calls.length, 1);
  assert.equal(calls[0].self, undefined);
  assert.equal(calls[0].url, BASE + '/v1/admin/test-service');
  assert.equal(calls[0].init.method, 'POST');
  assert.deepEqual(calls[0].init.headers, { Authorization: 'Bearer ' + SESSION });
  assert.equal(calls[0].init.credentials, 'omit');
  assert.equal(calls[0].init.cache, 'no-store');
  assert.equal('body' in calls[0].init, false);
  assert.equal('Content-Type' in calls[0].init.headers, false);
  assert.deepEqual(answer, { status: 200, body: { reachable: true } });
});

test('a GET answer that is not JSON gives a null body', async () => {
  const { fetchFn } = recordingFetch(fakeResponse({ status: 500, text: 'plain words' }));
  assert.deepEqual(
    await createAdminServiceNet({ baseUrl: BASE, fetchFn }).getService(SESSION),
    { status: 500, body: null },
  );
});

test('a PUT answer that is not JSON gives a null body', async () => {
  const { fetchFn } = recordingFetch(fakeResponse({ status: 500, text: 'plain words' }));
  assert.deepEqual(
    await createAdminServiceNet({ baseUrl: BASE, fetchFn }).putService(SESSION, { name: 'x', base_url: 'y', enabled: true }),
    { status: 500, body: null },
  );
});

test('a POST answer that is not JSON gives a null body', async () => {
  const { fetchFn } = recordingFetch(fakeResponse({ status: 500, text: 'plain words' }));
  assert.deepEqual(
    await createAdminServiceNet({ baseUrl: BASE, fetchFn }).testService(SESSION),
    { status: 500, body: null },
  );
});

test('the fetch function is called as a plain function with no this', async () => {
  const { fetchFn, calls } = recordingFetch(fakeResponse());
  await createAdminServiceNet({ baseUrl: BASE, fetchFn }).putService(SESSION, { name: 'x', base_url: 'y', enabled: true });
  assert.equal(calls[0].self, undefined);
});

test('a rejecting fetch rejects all three calls', async () => {
  const net = createAdminServiceNet({ baseUrl: BASE, fetchFn: () => Promise.reject(new Error('offline')) });
  await assert.rejects(net.getService(SESSION), /offline/);
  await assert.rejects(net.putService(SESSION, { name: 'x', base_url: 'y', enabled: true }), /offline/);
  await assert.rejects(net.testService(SESSION), /offline/);
});

test('admin-service-net.js contains no forbidden tokens', () => {
  const source = readFileSync(new URL('../../main/resources/web/js/admin-service-net.js', import.meta.url), 'utf8');
  for (const token of ['innerHTML', 'outerHTML', 'insertAdjacentHTML', 'localStorage', 'sessionStorage', 'document.cookie', 'window.confirm', 'console.']) {
    assert.equal(source.includes(token), false, 'forbidden token present: ' + token);
  }
});
