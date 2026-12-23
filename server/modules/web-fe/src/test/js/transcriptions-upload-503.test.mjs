// The upload of a microphone take when the server answers 503.
//
// A 503 that carries Retry-After answers the same RATE_LIMITED object as a 429: the seconds of the header, or null
// when the value is not usable, and its body is never read. A 503 without the header answers FAILED. The tests at
// the end drive the microphone flow over the real adapter: a take refused with Retry-After is sent again after that
// wait, and a take refused without it is sent once and ends as failed.

import test from 'node:test';
import assert from 'node:assert/strict';
import { createTranscriptionsUpload } from '../../main/resources/web/js/transcriptions-upload.js';
import { createMicFlow, STATES } from '../../main/resources/web/js/mic-flow.js';

const WAV = new Blob([Uint8Array.from([0x52, 0x49, 0x46, 0x46])], { type: 'audio/wav' });

// A response with a status and the given Retry-After value, or none when it is null. Its body throws when it is read.
function unread(status, retryAfter) {
  return {
    status,
    text: async () => { throw new Error('body must not be read'); },
    headers: { get: (name) => (name === 'Retry-After' ? retryAfter : null) },
  };
}

function json(status, body) {
  return { status, text: async () => JSON.stringify(body), headers: { get: () => null } };
}

function adapterOver(answers) {
  const calls = [];
  const fetchFn = async (url, options) => {
    calls.push({ url, options });
    return answers[Math.min(calls.length, answers.length) - 1];
  };
  return { net: createTranscriptionsUpload({ baseUrl: '', fetchFn, getToken: () => 'tok-abc' }), calls, fetchFn };
}

test('a 503 with Retry-After 30 answers RATE_LIMITED with retryAfter 30', async () => {
  const answer = await adapterOver([unread(503, '30')]).net.upload(WAV);
  assert.deepEqual(answer, { outcome: 'RATE_LIMITED', retryAfter: 30 });
  assert.ok(Object.isFrozen(answer), 'the answer is not frozen');
});

test('a 503 with an unusable Retry-After answers RATE_LIMITED with retryAfter null, as a 429 does', async () => {
  for (const value of ['', '0', 'Wed, 21 Oct 2026 07:28:00 GMT']) {
    for (const status of [429, 503]) {
      const answer = await adapterOver([unread(status, value)]).net.upload(WAV);
      assert.deepEqual(answer, { outcome: 'RATE_LIMITED', retryAfter: null }, `${status} with ${JSON.stringify(value)}`);
    }
  }
});

test('a 503 without a readable Retry-After header answers FAILED', async () => {
  const withHeaders = (headers) => ({ status: 503, headers, text: async () => '' });
  const cases = [
    ['header absent', unread(503, null)],
    ['headers member absent', withHeaders(undefined)],
    ['headers object without get', withHeaders({})],
    ['headers.get throws', withHeaders({ get: () => { throw new Error('no header access'); } })],
  ];
  for (const [label, response] of cases) {
    assert.deepEqual(await adapterOver([response]).net.upload(WAV), { outcome: 'FAILED' }, label);
  }
});

test('another server error with Retry-After answers FAILED', async () => {
  for (const status of [500, 502, 504]) {
    assert.deepEqual(await adapterOver([unread(status, '30')]).net.upload(WAV), { outcome: 'FAILED' }, String(status));
  }
});

// Drives one take through the flow over the real adapter. Answers the flow, its waits in milliseconds and the calls.
async function sendTake(answers) {
  const { fetchFn, calls } = adapterOver(answers);
  const waits = [];
  let settle;
  const ended = new Promise((resolve) => { settle = resolve; });
  const flow = createMicFlow({
    baseUrl: '',
    fetchFn,
    getToken: () => 'tok-abc',
    isSecureContext: true,
    capture: { start: async () => null, stop: () => Int16Array.of(100, -100, 300) },
    setTimeout: () => 1,
    clearTimeout: () => {},
    wait: async (ms) => { waits.push(ms); },
    onStateChange: (state) => { if (state === STATES.RESULT || state === STATES.ERROR) settle(); },
  });
  await flow.start();
  flow.stop();
  await ended;
  return { flow, waits, uploads: calls.filter((call) => call.options.method === 'POST').length };
}

test('a take refused by a 503 with Retry-After 30 is sent again after 30 s, queues and ends in its result', async () => {
  const { flow, waits, uploads } = await sendTake([
    unread(503, '30'),
    json(202, { job_id: 'job-77' }),
    json(200, { status: 'done', text: 'the words' }),
  ]);
  assert.equal(flow.getState(), 'result');
  assert.equal(flow.getDetail().result.text, 'the words');
  assert.deepEqual(waits, [30000]);
  assert.equal(uploads, 2);
});

test('a take refused by a 503 without Retry-After is sent once and ends as failed', async () => {
  const { flow, waits, uploads } = await sendTake([unread(503, null)]);
  assert.equal(flow.getState(), 'error');
  assert.equal(flow.getDetail().reason, 'failed');
  assert.deepEqual(waits, []);
  assert.equal(uploads, 1);
});
