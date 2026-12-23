// The done text of a take reaches the flow result. The flow is driven with the real
// transcription net over a fake fetch: the upload answers 202 with a job id, the poll
// answers the done body the server sends, which carries the job result under its own
// key. The flow runs with a fake capture and a fake timer, so no browser and no real
// wait is needed. Every path is relative to this test file.

import test from 'node:test';
import assert from 'node:assert/strict';
import { createMicFlow, STATES } from '../../main/resources/web/js/mic-flow.js';
import { createTranscriptionsUpload } from '../../main/resources/web/js/transcriptions-upload.js';

const BASE_URL = 'https://example.test';
const TOKEN = 'tok-abc';
const JOB_ID = 'job-77';
const RESULT_TEXT = 'the words on the page';

// The body a finished job answers: the job status, and the job result under result.
const DONE_BODY = { status: 'done', result: { text: RESULT_TEXT, segments: [], language: 'en' } };

// A response with a status and a text body, as the net reads it.
function response({ status, text = '' }) {
  return {
    status,
    text: async () => text,
    headers: { get: () => null },
  };
}

// A capture that starts at once and answers a short take on stop.
function takeCapture() {
  return {
    start: async () => null,
    stop: () => Int16Array.of(100, -100, 300),
  };
}

// Lets the pending upload and poll answers run to their end.
async function settle() {
  for (let i = 0; i < 50; i += 1) {
    await new Promise((resolve) => setImmediate(resolve));
  }
}

// A flow with the real net over a fetch that answers the upload, then the poll.
function harness(listener) {
  const answers = [
    response({ status: 202, text: JSON.stringify({ job_id: JOB_ID }) }),
    response({ status: 200, text: JSON.stringify(DONE_BODY) }),
  ];
  const calls = [];
  const fetchFn = async (url, options) => {
    calls.push({ url, options });
    return answers.shift();
  };
  const flow = createMicFlow({
    capture: takeCapture(),
    baseUrl: BASE_URL,
    fetchFn,
    getToken: () => TOKEN,
    setTimeout: () => 0,
    clearTimeout: () => {},
    onStateChange: listener,
  });
  return { flow, calls };
}

test('a done job hands its job result text to the flow result', async () => {
  const { flow, calls } = harness(null);
  await flow.start();
  flow.stop();
  await settle();
  assert.equal(calls.length, 2, 'the upload and the poll both went out');
  assert.equal(flow.getState(), STATES.RESULT, 'the take ends in the result state');
  assert.equal(flow.getDetail().result.text, RESULT_TEXT, 'the result carries the job text');
});

test('the result state carries the job text to the state listener', async () => {
  const seen = [];
  const { flow } = harness((state, detail) => { seen.push({ state, detail }); });
  await flow.start();
  flow.stop();
  await settle();
  const last = seen[seen.length - 1];
  assert.equal(last.state, STATES.RESULT, 'the last state is the result');
  assert.equal(last.detail.result.text, RESULT_TEXT, 'the listener receives the job text');
});
