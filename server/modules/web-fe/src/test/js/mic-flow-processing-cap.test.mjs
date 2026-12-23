// The processing cap of the microphone flow. A job whose server status stays processing is
// polled at the poll delay until a stated limit; then the flow stops polling and ends the take
// as failed, with the failed sentence. The flow is driven with a fake capture, a fake
// net and an instant fake wait, so no real time passes. Every path is relative to this test file.

import test from 'node:test';
import assert from 'node:assert/strict';
import * as micFlow from '../../main/resources/web/js/mic-flow.js';
import { createTranscriptionsUpload } from '../../main/resources/web/js/transcriptions-upload.js';

const { STATES, REASONS, createMicFlow } = micFlow;

const BASE_URL = 'https://example.test';
const TOKEN = 'tok-abc';
const JOB_ID = 'job-cap-1';
const RESULT_TEXT = 'the words on the page';
// A bound above any limit: a flow that never stops polling ends the test, not the box.
const POLL_BOUND = 2000;

// The poll answers of a job: processing with the processing flag, queued without it, and done.
const PROCESSING = Object.freeze({ outcome: 'QUEUED', queuePosition: null, processing: true });
const QUEUED = Object.freeze({ outcome: 'QUEUED', queuePosition: 1 });
const DONE = Object.freeze({ outcome: 'DONE', result: { text: RESULT_TEXT } });

function repeat(answer, count) {
  return Array.from({ length: count }, () => answer);
}

// A take capture that starts at once and answers a short take on stop.
function takeCapture() {
  return {
    start: async () => null,
    stop: () => Int16Array.of(100, -100, 300),
  };
}

// A net whose upload is queued and whose polls answer the script in order; a spent script answers done.
function scriptedNet(script) {
  const polls = { count: 0 };
  return {
    polls,
    upload: async () => Object.freeze({ outcome: 'QUEUED', jobId: JOB_ID }),
    pollJob: async () => {
      const answer = polls.count < script.length ? script[polls.count] : DONE;
      polls.count += 1;
      return answer;
    },
  };
}

// Lets the pending upload and poll answers run to their end.
async function settle() {
  for (let i = 0; i < 50; i += 1) {
    await new Promise((resolve) => setImmediate(resolve));
  }
}

// Runs one take to its end over the script. The wait is instant and each delay is recorded.
async function runTake(script) {
  const net = scriptedNet(script);
  const waits = [];
  const flow = createMicFlow({
    capture: takeCapture(),
    net,
    getToken: () => TOKEN,
    wait: async (ms) => { waits.push(ms); },
    setTimeout: () => 0,
    clearTimeout: () => {},
  });
  await flow.start();
  flow.stop();
  await settle();
  return { flow, net, waits };
}

// A response with a status and a text body; the headers are not read on a poll.
function response({ status, text = '' }) {
  return { status, text: async () => text, headers: { get: () => null } };
}

// A transcription net whose every poll answers a 200 with the given job body.
function netAnswering(body) {
  const fetchFn = () => Promise.resolve(response({ status: 200, text: JSON.stringify(body) }));
  return createTranscriptionsUpload({ baseUrl: BASE_URL, fetchFn, getToken: () => TOKEN });
}

test('a job that stays processing ends failed after exactly MAX_PROCESSING_POLLS polls', async () => {
  const { flow, net, waits } = await runTake(repeat(PROCESSING, POLL_BOUND));
  assert.equal(flow.getState(), STATES.ERROR, 'the take ends in the error state');
  assert.equal(flow.getDetail().reason, REASONS.FAILED, 'the reason is failed');
  assert.equal(flow.getDetail().sentence, micFlow.SENTENCES.failed, 'the card carries the failed sentence');
  assert.equal(net.polls.count, micFlow.MAX_PROCESSING_POLLS, 'the poll count is exactly the stated limit');
  assert.equal(waits.length, micFlow.MAX_PROCESSING_POLLS - 1, 'one poll delay sits between two polls and none follows the last');
  assert.equal(micFlow.MAX_PROCESSING_POLLS, 600, 'the stated limit is 600 polls');
});

test('the processing cap does not end the take before MAX_PROCESSING_POLLS polls', async () => {
  const { flow, net } = await runTake([...repeat(PROCESSING, micFlow.MAX_PROCESSING_POLLS - 1), DONE]);
  assert.equal(flow.getState(), STATES.RESULT, 'the take ends in the result state');
  assert.equal(flow.getDetail().result.text, RESULT_TEXT, 'the result carries the job text');
  assert.equal(net.polls.count, micFlow.MAX_PROCESSING_POLLS, 'the done poll is the last counted poll');
});

test('a job that is processing a few times and then done ends with the result', async () => {
  const { flow, net } = await runTake([PROCESSING, PROCESSING, PROCESSING, DONE]);
  assert.equal(flow.getState(), STATES.RESULT, 'the take ends in the result state');
  assert.equal(flow.getDetail().result.text, RESULT_TEXT, 'the result carries the job text');
  assert.equal(net.polls.count, 4, 'every poll up to the done answer is counted');
});

test('queued answers without processing do not count toward the cap', async () => {
  const { flow, net } = await runTake([...repeat(QUEUED, 600 + 5), DONE]);
  assert.equal(flow.getState(), STATES.RESULT, 'the take ends in the result state');
  assert.equal(flow.getDetail().result.text, RESULT_TEXT, 'the result carries the job text');
  assert.equal(net.polls.count, 600 + 6, 'every queued poll and the done poll are counted');
});

test('a processing poll answers processing true and a queued poll carries no processing flag', async () => {
  const processing = await netAnswering({ status: 'processing', result: null }).pollJob(JOB_ID);
  assert.equal(processing.processing, true, 'the processing answer carries processing true');
  const queued = await netAnswering({ status: 'queued', result: null }).pollJob(JOB_ID);
  assert.equal(queued.processing, undefined, 'the queued answer carries no processing key');
});
