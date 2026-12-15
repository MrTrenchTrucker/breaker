import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createAdminHealthNet } from '../../main/resources/web/js/admin-health-net.js';

const BASE = 'https://breaker.example';
const TOKEN = 'session-token-7';

// A fake response: a status, a headers.get that answers nothing, and a json that parses the text
// or throws when the text is not JSON.
function fakeResponse({ status = 200, text = '{"status":"ok","git_tag":"v1.2.3"}' } = {}) {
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

test('getHealth sends the exact GET with bearer token and no body', async () => {
  const { fetchFn, calls } = recordingFetch(fakeResponse({ status: 200, text: '{"status":"ok","git_tag":"v1.2.3"}' }));
  const answer = await createAdminHealthNet({ baseUrl: BASE, fetchFn }).getHealth(TOKEN);
  assert.equal(calls.length, 1);
  assert.equal(calls[0].self, undefined);
  assert.equal(calls[0].url, BASE + '/v1/admin/health');
  assert.equal(calls[0].init.method, 'GET');
  assert.deepEqual(calls[0].init.headers, { Authorization: 'Bearer ' + TOKEN });
  assert.equal(calls[0].init.credentials, 'omit');
  assert.equal(calls[0].init.cache, 'no-store');
  assert.equal('body' in calls[0].init, false);
  assert.equal('Content-Type' in calls[0].init.headers, false);
  assert.deepEqual(answer, { status: 200, body: { status: 'ok', git_tag: 'v1.2.3' } });
});

test('a 401 answer is returned raw with its status and body', async () => {
  const { fetchFn, calls } = recordingFetch(fakeResponse({ status: 401, text: '{"error":"unauthorized","message":"Invalid or missing token"}' }));
  const answer = await createAdminHealthNet({ baseUrl: BASE, fetchFn }).getHealth(TOKEN);
  assert.equal(calls[0].url, BASE + '/v1/admin/health');
  assert.deepEqual(answer, { status: 401, body: { error: 'unauthorized', message: 'Invalid or missing token' } });
});

test('a GET answer that is not JSON gives a null body', async () => {
  const { fetchFn } = recordingFetch(fakeResponse({ status: 500, text: 'plain words' }));
  assert.deepEqual(
    await createAdminHealthNet({ baseUrl: BASE, fetchFn }).getHealth(TOKEN),
    { status: 500, body: null },
  );
});

test('the fetch function is called as a plain function with no this', async () => {
  const { fetchFn, calls } = recordingFetch(fakeResponse());
  await createAdminHealthNet({ baseUrl: BASE, fetchFn }).getHealth(TOKEN);
  assert.equal(calls[0].self, undefined);
});

test('a rejecting fetch rejects getHealth', async () => {
  const net = createAdminHealthNet({ baseUrl: BASE, fetchFn: () => Promise.reject(new Error('offline')) });
  await assert.rejects(net.getHealth(TOKEN), /offline/);
});

test('admin-health-net.js contains no forbidden tokens', () => {
  const source = readFileSync(new URL('../../main/resources/web/js/admin-health-net.js', import.meta.url), 'utf8');
  for (const token of ['innerHTML', 'outerHTML', 'insertAdjacentHTML', 'localStorage', 'sessionStorage', 'document.cookie', 'window.confirm', 'console.']) {
    assert.equal(source.includes(token), false, 'forbidden token present: ' + token);
  }
});