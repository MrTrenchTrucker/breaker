// The audio transcription upload and job poll adapter.
//
// POST {baseUrl}/v1/audio/transcriptions with a multipart file part carrying the
// WAV bytes and the bearer token; then GET {baseUrl}/v1/jobs/{job_id} to poll the
// job. A 202 answers QUEUED with the job id; a 429 answers RATE_LIMITED with the
// Retry-After value and never reads its body; every other upload status answers
// FAILED. The poll answers queued, failed and done as frozen objects, 404 as
// EXPIRED and 400 as BAD_FORMAT. No token answers FAILED and sends nothing on
// either call. fetchFn and getToken are injected and called as plain functions.

import test from 'node:test';
import assert from 'node:assert/strict';
import { createTranscriptionsUpload } from '../../main/resources/web/js/transcriptions-upload.js';

const BASE_URL = 'https://example.test';
const TOKEN = 'tok-abc';
const JOB_ID = 'job-77';

// A WAV take: the bytes the S-2 encoder answers, here a short RIFF header.
const WAV_BYTES = Uint8Array.from([0x52, 0x49, 0x46, 0x46, 0x24, 0x00, 0x00, 0x00]);

// The harness: a plain-function fetchFn and getToken that record every call with
// the value of this inside it, and a frozen response the fetch answers with.
function harness({ baseUrl = BASE_URL, token = TOKEN, response } = {}) {
  const calls = [];
  const tokenThises = [];
  const fetchFn = function (url, options) {
    calls.push({ url, options, thisValue: this });
    return Promise.resolve(response);
  };
  const getToken = function () {
    tokenThises.push(this);
    return token;
  };
  const net = createTranscriptionsUpload({ baseUrl, fetchFn, getToken });
  return { net, calls, tokenThises };
}

// A response with a status, a text body and a headers map.
function response({ status, text = '', headers = {} }) {
  return {
    status,
    text: async () => text,
    headers: { get: (name) => (name in headers ? headers[name] : null) },
  };
}

// The bytes of a FormData file part, read back as a Uint8Array.
async function filePartBytes(form) {
  const part = form.get('file');
  return new Uint8Array(await part.arrayBuffer());
}

function bytesEqual(a, b) {
  return a.length === b.length && a.every((byte, i) => byte === b[i]);
}

// -- upload --

test('a 202 answers QUEUED with the job id', async () => {
  const { net } = harness({ response: response({ status: 202, text: JSON.stringify({ job_id: JOB_ID, status: 'queued' }) }) });
  assert.deepEqual(await net.upload(new Blob([WAV_BYTES], { type: 'audio/wav' })), {
    outcome: 'QUEUED',
    jobId: JOB_ID,
  });
});

test('the upload call is POST the transcriptions route with the bearer token, no cookies and no cache', async () => {
  const { net, calls } = harness({ response: response({ status: 202, text: JSON.stringify({ job_id: JOB_ID, status: 'queued' }) }) });
  await net.upload(new Blob([WAV_BYTES], { type: 'audio/wav' }));
  assert.equal(calls.length, 1);
  const { url, options } = calls[0];
  assert.equal(url, `${BASE_URL}/v1/audio/transcriptions`);
  assert.equal(options.method, 'POST');
  assert.deepEqual(options.headers, { Authorization: 'Bearer ' + TOKEN });
  assert.equal(options.credentials, 'omit');
  assert.equal(options.cache, 'no-store');
  assert.ok(options.body instanceof FormData, 'the body is a FormData');
});

test('the file part carries the bytes of the take', async () => {
  const { net, calls } = harness({ response: response({ status: 202, text: JSON.stringify({ job_id: JOB_ID, status: 'queued' }) }) });
  await net.upload(new Blob([WAV_BYTES], { type: 'audio/wav' }));
  const form = calls[0].options.body;
  assert.ok(bytesEqual(await filePartBytes(form), WAV_BYTES), 'the file part holds the WAV bytes');
  assert.deepEqual([...form.keys()], ['file'], 'only the file part when no model or language is carried');
});

test('raw take bytes are carried as the file part, not as text', async () => {
  const { net, calls } = harness({ response: response({ status: 202, text: JSON.stringify({ job_id: JOB_ID, status: 'queued' }) }) });
  await net.upload(WAV_BYTES);
  const form = calls[0].options.body;
  const part = form.get('file');
  assert.ok(part instanceof Blob, 'the file part is a blob');
  assert.ok(bytesEqual(await filePartBytes(form), WAV_BYTES), 'the file part holds the WAV bytes');
});

test('the model and language parts are sent when the caller carries them', async () => {
  const { net, calls } = harness({ response: response({ status: 202, text: JSON.stringify({ job_id: JOB_ID, status: 'queued' }) }) });
  await net.upload(new Blob([WAV_BYTES], { type: 'audio/wav' }), 'whisper-1', 'en');
  const form = calls[0].options.body;
  assert.equal(form.get('model'), 'whisper-1');
  assert.equal(form.get('language'), 'en');
  assert.deepEqual([...form.keys()], ['file', 'model', 'language']);
});

// Renamed from 'every upload status other than 202 answers FAILED'.
test('every upload status other than 202 and 401 answers FAILED', async () => {
  for (const status of [400, 413, 500, 503]) {
    const { net } = harness({ response: response({ status, text: '{"error":"no"}' }) });
    assert.deepEqual(await net.upload(new Blob([WAV_BYTES], { type: 'audio/wav' })), { outcome: 'FAILED' }, String(status));
  }
});

test('a 429 with Retry-After 7 answers RATE_LIMITED with retryAfter 7', async () => {
  const { net } = harness({ response: response({ status: 429, text: '', headers: { 'Retry-After': '7' } }) });
  assert.deepEqual(await net.upload(new Blob([WAV_BYTES], { type: 'audio/wav' })), {
    outcome: 'RATE_LIMITED',
    retryAfter: 7,
  });
});

test('surrounding spaces are trimmed before the Retry-After digits are read', async () => {
  const { net } = harness({ response: response({ status: 429, text: '', headers: { 'Retry-After': ' 12 ' } }) });
  assert.deepEqual(await net.upload(new Blob([WAV_BYTES], { type: 'audio/wav' })), {
    outcome: 'RATE_LIMITED',
    retryAfter: 12,
  });
});

test('an unusable Retry-After answers RATE_LIMITED with retryAfter null', async () => {
  const cases = [
    ['header absent', response({ status: 429, text: '' })],
    ['empty value', response({ status: 429, text: '', headers: { 'Retry-After': '' } })],
    ['zero', response({ status: 429, text: '', headers: { 'Retry-After': '0' } })],
    ['negative', response({ status: 429, text: '', headers: { 'Retry-After': '-3' } })],
    ['fractional', response({ status: 429, text: '', headers: { 'Retry-After': '1.5' } })],
    ['non-numeric', response({ status: 429, text: '', headers: { 'Retry-After': 'abc' } })],
    ['HTTP date', response({ status: 429, text: '', headers: { 'Retry-After': 'Wed, 21 Oct 2026 07:28:00 GMT' } })],
  ];
  for (const [label, resp] of cases) {
    const { net } = harness({ response: resp });
    assert.deepEqual(await net.upload(new Blob([WAV_BYTES], { type: 'audio/wav' })), {
      outcome: 'RATE_LIMITED',
      retryAfter: null,
    }, label);
  }
});

test('a 429 never reads its body', async () => {
  const body = { status: 429, text: async () => { throw new Error('body must not be read'); }, headers: { get: (name) => (name === 'Retry-After' ? '5' : null) } };
  const { net } = harness({ response: body });
  assert.deepEqual(await net.upload(new Blob([WAV_BYTES], { type: 'audio/wav' })), {
    outcome: 'RATE_LIMITED',
    retryAfter: 5,
  });
});

test('a thrown fetch answers FAILED and does not throw', async () => {
  const fetchFn = () => Promise.reject(new Error('offline'));
  const getToken = () => TOKEN;
  const net = createTranscriptionsUpload({ baseUrl: BASE_URL, fetchFn, getToken });
  let answer;
  assert.doesNotThrow(() => { answer = net.upload(new Blob([WAV_BYTES], { type: 'audio/wav' })); });
  assert.deepEqual(await answer, { outcome: 'FAILED' });
});

test('a null token answers FAILED and sends nothing on the upload', async () => {
  const { net, calls } = harness({ token: null, response: response({ status: 202, text: '{}' }) });
  assert.deepEqual(await net.upload(new Blob([WAV_BYTES], { type: 'audio/wav' })), { outcome: 'FAILED' });
  assert.equal(calls.length, 0);
});

test('an empty token answers FAILED and sends nothing on the upload', async () => {
  const { net, calls } = harness({ token: '', response: response({ status: 202, text: '{}' }) });
  assert.deepEqual(await net.upload(new Blob([WAV_BYTES], { type: 'audio/wav' })), { outcome: 'FAILED' });
  assert.equal(calls.length, 0);
});

test('a 202 whose body is not JSON answers FAILED', async () => {
  const { net } = harness({ response: response({ status: 202, text: '<html>queued</html>' }) });
  assert.deepEqual(await net.upload(new Blob([WAV_BYTES], { type: 'audio/wav' })), { outcome: 'FAILED' });
});

test('a 202 without a job id answers FAILED', async () => {
  const { net } = harness({ response: response({ status: 202, text: JSON.stringify({ status: 'queued' }) }) });
  assert.deepEqual(await net.upload(new Blob([WAV_BYTES], { type: 'audio/wav' })), { outcome: 'FAILED' });
});

// -- poll --

test('the poll call is GET the job route with the bearer token, no cookies and no cache', async () => {
  const { net, calls } = harness({ response: response({ status: 200, text: JSON.stringify({ status: 'queued', result: null }) }) });
  await net.pollJob(JOB_ID);
  assert.equal(calls.length, 1);
  const { url, options } = calls[0];
  assert.equal(url, `${BASE_URL}/v1/jobs/${JOB_ID}`);
  assert.equal(options.method, 'GET');
  assert.deepEqual(options.headers, { Authorization: 'Bearer ' + TOKEN });
  assert.equal(options.credentials, 'omit');
  assert.equal(options.cache, 'no-store');
  assert.equal('body' in options, false);
});

test('the job id is encoded into the path', async () => {
  const { net, calls } = harness({ response: response({ status: 200, text: JSON.stringify({ status: 'queued', result: null }) }) });
  await net.pollJob('a/b?c');
  assert.equal(calls[0].url, `${BASE_URL}/v1/jobs/${encodeURIComponent('a/b?c')}`);
});

test('a queued job answers QUEUED with the queue position', async () => {
  const { net } = harness({ response: response({ status: 200, text: JSON.stringify({ status: 'queued', result: null, queue_position: 3 }) }) });
  assert.deepEqual(await net.pollJob(JOB_ID), { outcome: 'QUEUED', queuePosition: 3 });
});

test('a queued job without a queue position answers QUEUED with queuePosition null', async () => {
  const { net } = harness({ response: response({ status: 200, text: JSON.stringify({ status: 'queued', result: null }) }) });
  assert.deepEqual(await net.pollJob(JOB_ID), { outcome: 'QUEUED', queuePosition: null });
});

test('a failed job answers FAILED_JOB with the error', async () => {
  const { net } = harness({ response: response({ status: 200, text: JSON.stringify({ status: 'failed', result: null, error: 'the engine refused' }) }) });
  assert.deepEqual(await net.pollJob(JOB_ID), { outcome: 'FAILED_JOB', error: 'the engine refused' });
});

test('a done job with a JSON body answers DONE with the parsed body', async () => {
  const done = { status: 'done', result: { text: 'the words', segments: [], language: 'en' } };
  const { net } = harness({ response: response({ status: 200, text: JSON.stringify(done) }) });
  assert.deepEqual(await net.pollJob(JOB_ID), { outcome: 'DONE', result: done });
});

test('a done job with a non-JSON body answers DONE with the raw subtitle text', async () => {
  const srt = '1\r\n00:00:00,000 --> 00:00:02,000\r\nthe words\r\n';
  const { net } = harness({ response: response({ status: 200, text: srt }) });
  assert.deepEqual(await net.pollJob(JOB_ID), { outcome: 'DONE', result: srt });
});

test('a 404 answers EXPIRED', async () => {
  const { net } = harness({ response: response({ status: 404, text: '{"error":"unknown or expired"}' }) });
  assert.deepEqual(await net.pollJob(JOB_ID), { outcome: 'EXPIRED' });
});

test('a 400 answers BAD_FORMAT', async () => {
  const { net } = harness({ response: response({ status: 400, text: '{"error":"unknown format"}' }) });
  assert.deepEqual(await net.pollJob(JOB_ID), { outcome: 'BAD_FORMAT' });
});

test('a thrown fetch answers FAILED and does not throw on the poll', async () => {
  const fetchFn = () => Promise.reject(new Error('offline'));
  const getToken = () => TOKEN;
  const net = createTranscriptionsUpload({ baseUrl: BASE_URL, fetchFn, getToken });
  let answer;
  assert.doesNotThrow(() => { answer = net.pollJob(JOB_ID); });
  assert.deepEqual(await answer, { outcome: 'FAILED' });
});

test('a null token answers FAILED and sends nothing on the poll', async () => {
  const { net, calls } = harness({ token: null, response: response({ status: 200, text: '{}' }) });
  assert.deepEqual(await net.pollJob(JOB_ID), { outcome: 'FAILED' });
  assert.equal(calls.length, 0);
});

// Renamed from 'a poll status other than 200, 404 and 400 answers FAILED'.
test('a poll status other than 200, 404, 400 and 401 answers FAILED', async () => {
  for (const status of [429, 500, 503]) {
    const { net } = harness({ response: response({ status, text: '{"error":"no"}' }) });
    assert.deepEqual(await net.pollJob(JOB_ID), { outcome: 'FAILED' }, String(status));
  }
});

// -- the shared rules --

test('getToken is called as a plain function, not a method', async () => {
  const { net, tokenThises } = harness({ response: response({ status: 202, text: JSON.stringify({ job_id: JOB_ID, status: 'queued' }) }) });
  await net.upload(new Blob([WAV_BYTES], { type: 'audio/wav' }));
  assert.equal(tokenThises.length, 1);
  assert.equal(tokenThises[0], undefined);
});

test('fetchFn is called as a plain function, not a method', async () => {
  const { net, calls } = harness({ response: response({ status: 202, text: JSON.stringify({ job_id: JOB_ID, status: 'queued' }) }) });
  await net.upload(new Blob([WAV_BYTES], { type: 'audio/wav' }));
  assert.equal(calls[0].thisValue, undefined);
});

test('the outcomes are frozen objects', async () => {
  const queued = harness({ response: response({ status: 202, text: JSON.stringify({ job_id: JOB_ID, status: 'queued' }) }) });
  const answer = await queued.net.upload(new Blob([WAV_BYTES], { type: 'audio/wav' }));
  assert.equal(Object.isFrozen(answer), true);
  const done = harness({ response: response({ status: 200, text: JSON.stringify({ status: 'done', result: { text: 'x' } }) }) });
  const pollAnswer = await done.net.pollJob(JOB_ID);
  assert.equal(Object.isFrozen(pollAnswer), true);
});

// Only 202 starts a job: a 200 or a 201 that carries a queued body with a job id answers FAILED.

test('an upload answered 200 with a queued job id answers FAILED', async () => {
  const { net } = harness({ response: response({ status: 200, text: JSON.stringify({ job_id: JOB_ID, status: 'queued' }) }) });
  assert.deepEqual(await net.upload(new Blob([WAV_BYTES], { type: 'audio/wav' })), { outcome: 'FAILED' });
});

test('an upload answered 201 with a queued job id answers FAILED', async () => {
  const { net } = harness({ response: response({ status: 201, text: JSON.stringify({ job_id: JOB_ID, status: 'queued' }) }) });
  assert.deepEqual(await net.upload(new Blob([WAV_BYTES], { type: 'audio/wav' })), { outcome: 'FAILED' });
});
