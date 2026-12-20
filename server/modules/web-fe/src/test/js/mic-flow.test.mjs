// The microphone flow tests. The flow is driven with fakes: a fake capture, a fake net,
// a fake timer and a fake wait, so the whole state machine runs without a browser and
// without waiting in real time. The tests pin the six states and their transitions, the
// plain-http refusal with no capture, the capture refusals, the no-token refusal that sends
// nothing, the upload with its rate-limit retry, the poll with its queued delay and its
// bounded failed retry, the terminal job answers, the five-minute cap with the partial take
// and the capped flag, the stop and the cancel, and the purity of the module source. Every
// path is relative to this test file, as the assembled tree keeps the directories at their
// original positions.

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { REFUSALS } from '../../main/resources/web/js/mic-capture.js';
import {
  DEFAULT_MAX_DURATION_MS,
  MAX_ATTEMPTS,
  MAX_WAIT_SECONDS,
  POLL_DELAY_MS,
  REASONS,
  SCHEDULE_SECONDS,
  SENTENCES,
  STATES,
  createMicFlow,
} from '../../main/resources/web/js/mic-flow.js';

const FLOW_SOURCE = readFileSync(new URL('../../main/resources/web/js/mic-flow.js', import.meta.url), 'utf8');

const TOKEN = 'tok-abc';
const JOB_ID = 'job-77';

// A fake capture: it counts its start and stop calls, answers the scripted start answer,
// and answers the scripted take on stop while it is running.
function fakeCapture({ startAnswer = null, samples = Int16Array.of(100, -100, 300), throwsOnStart = false, heldStart = false } = {}) {
  const calls = { start: 0, stop: 0 };
  let running = false;
  let allowStart = null;
  const prompt = heldStart ? new Promise((resolve) => { allowStart = resolve; }) : null;
  return {
    calls,
    // With heldStart the start stays open like a permission prompt until allow() is called.
    allow() {
      if (allowStart) allowStart();
    },
    async start() {
      calls.start += 1;
      if (throwsOnStart) throw new Error('capture start threw');
      if (prompt) await prompt;
      running = startAnswer === null;
      return startAnswer;
    },
    stop() {
      calls.stop += 1;
      if (!running) return null;
      running = false;
      return samples;
    },
  };
}

// A fake net: it records every upload with the WAV it is given and every poll with the job
// id, and answers the scripted answers in order. A spent script answers FAILED.
function fakeNet({ uploads = [], polls = [] } = {}) {
  const calls = [];
  let uploadAt = 0;
  let pollAt = 0;
  return {
    calls,
    async upload(wav) {
      calls.push({ kind: 'upload', wav });
      const answer = uploadAt < uploads.length ? uploads[uploadAt] : Object.freeze({ outcome: 'FAILED' });
      uploadAt += 1;
      return answer;
    },
    async pollJob(jobId) {
      calls.push({ kind: 'poll', jobId });
      const answer = pollAt < polls.length ? polls[pollAt] : Object.freeze({ outcome: 'FAILED' });
      pollAt += 1;
      return answer;
    },
  };
}

// The fake timer: it records every timer the flow arms with its delay and handle, clears one
// by its handle, and fires one by its handle, so the cap fires without real time passing.
function fakeTimers() {
  const armed = [];
  let next = 1;
  return {
    armed,
    setTimeout(fn, ms) {
      const handle = next;
      next += 1;
      armed.push({ handle, fn, ms, fired: false, cleared: false });
      return handle;
    },
    clearTimeout(handle) {
      const entry = armed.find((timer) => timer.handle === handle);
      if (entry) entry.cleared = true;
    },
    fire(handle) {
      const entry = armed.find((timer) => timer.handle === handle && !timer.fired);
      if (!entry) return false;
      entry.fired = true;
      entry.fn();
      return true;
    },
    active() {
      return armed.filter((timer) => !timer.fired && !timer.cleared);
    },
  };
}

// The fake wait: it records each delay. With auto it resolves at once, so no test waits in
// real time; held keeps each wait pending until release, so a test can cancel mid-wait.
function fakeWait({ auto = true } = {}) {
  const waits = [];
  const pending = [];
  const wait = (ms) => {
    waits.push(ms);
    if (auto) return Promise.resolve();
    return new Promise((resolve) => { pending.push(resolve); });
  };
  return {
    wait,
    waits,
    release: () => {
      const list = pending.splice(0);
      for (const resolve of list) resolve();
    },
  };
}

// The frozen answers the net gives, in the shapes the net module pins.
function queued(jobId = JOB_ID) {
  return Object.freeze({ outcome: 'QUEUED', jobId });
}
function done(result) {
  return Object.freeze({ outcome: 'DONE', result });
}
function rateLimited(retryAfter) {
  return Object.freeze({ outcome: 'RATE_LIMITED', retryAfter });
}
function failedAnswer() {
  return Object.freeze({ outcome: 'FAILED' });
}

// Lets the flow's promise chain run to its end. Every wait and every answer in the flow is
// a fake, so the whole chain is microtasks and a macrotask turn drains it.
async function drain() {
  for (let turn = 0; turn < 4; turn += 1) {
    await new Promise((resolve) => { globalThis.setImmediate(resolve); });
  }
}

// One flow with its own fakes: a fake capture, a fake net, a fake timer, a fake wait and a
// state listener that records every transition. With waitAuto false the waits stay pending
// until release, so a test can cancel while the flow waits.
function harness({
  capture = fakeCapture(),
  net = fakeNet({ uploads: [queued()], polls: [done({ text: 'the words', segments: [] })] }),
  isSecureContext = true,
  getToken = () => TOKEN,
  maxDurationMs,
  waitAuto = true,
} = {}) {
  const timers = fakeTimers();
  const { wait, waits, release } = fakeWait({ auto: waitAuto });
  const changes = [];
  const flow = createMicFlow({
    capture,
    net,
    isSecureContext,
    getToken,
    maxDurationMs,
    setTimeout: timers.setTimeout,
    clearTimeout: timers.clearTimeout,
    wait,
    onStateChange: (state, detail) => { changes.push({ state, detail }); },
  });
  return { flow, timers, waits, release, changes, capture, net };
}

// -- the states and the constants --

test('the flow starts in idle and the state, reason and sentence constants are frozen', () => {
  assert.deepEqual(
    Object.values(STATES),
    ['idle', 'recording', 'sending', 'result', 'error', 'refusal'],
  );
  assert.equal(Object.isFrozen(STATES), true);
  assert.equal(Object.isFrozen(REASONS), true);
  assert.equal(Object.isFrozen(SENTENCES), true);
  assert.equal(Object.isFrozen(SCHEDULE_SECONDS), true);
  const { flow } = harness();
  assert.equal(Object.isFrozen(flow), true);
  assert.equal(flow.getState(), 'idle');
  assert.equal(flow.getDetail().state, 'idle');
});

test('a start in a secure context records and arms the cap timer at the five-minute length', async () => {
  const { flow, timers, capture } = harness();
  await flow.start();
  await drain();
  assert.equal(flow.getState(), 'recording');
  assert.equal(capture.calls.start, 1);
  assert.equal(timers.armed.length, 1);
  assert.equal(timers.armed[0].ms, DEFAULT_MAX_DURATION_MS);
  assert.equal(DEFAULT_MAX_DURATION_MS, 5 * 60 * 1000);
  assert.equal(timers.active().length, 1);
});

// -- the plain-http refusal --

test('a plain-http start answers the one refusal sentence and attempts no capture', async () => {
  const { flow, capture, net } = harness({ isSecureContext: false });
  await flow.start();
  await drain();
  assert.equal(flow.getState(), 'refusal');
  assert.equal(flow.getDetail().reason, 'insecure');
  assert.equal(flow.getDetail().sentence, 'This connection is not secure, so the microphone is not used.');
  assert.equal(typeof SENTENCES.insecure, 'string');
  assert.equal(capture.calls.start, 0, 'the capture is attempted on a plain-http page');
  assert.equal(net.calls.length, 0, 'the net is called on a plain-http page');
  assert.equal(flow.getDetail().state, 'refusal');
});

test('a secure-context check that throws refuses and attempts no capture', async () => {
  const { flow, capture } = harness({ isSecureContext: () => { throw new Error('no context read'); } });
  await flow.start();
  await drain();
  assert.equal(flow.getState(), 'refusal');
  assert.equal(flow.getDetail().reason, 'insecure');
  assert.equal(capture.calls.start, 0);
});

// -- the capture refusals --

// The literal sentence text for each capture refusal, identical to SENTENCES, so changing a
// sentence in the module turns this test red.
const REFUSAL_SENTENCE_TEXT = Object.freeze({
  'no-stream': 'No microphone stream is available, so nothing is recorded.',
  'no-audio': 'The microphone stream carries no audio, so nothing is recorded.',
  refused: 'The microphone is blocked for this site. Allow it in the browser settings, then try again.',
  'no-context': 'The audio context cannot be opened, so nothing is recorded.',
  'no-source': 'The microphone source cannot be opened, so nothing is recorded.',
});

test('every capture refusal answers the flow refusal with its own reason', async () => {
  const refusals = Object.values(REFUSALS);
  for (const answer of refusals) {
    const { flow, capture, net } = harness({ capture: fakeCapture({ startAnswer: answer }) });
    await flow.start();
    await drain();
    assert.equal(flow.getState(), 'refusal', answer.reason);
    assert.equal(flow.getDetail().reason, answer.reason);
    assert.equal(flow.getDetail().sentence, REFUSAL_SENTENCE_TEXT[answer.reason]);
    assert.equal(capture.calls.stop, 0, 'the refusal called the capture stop');
    assert.equal(net.calls.length, 0, 'the refusal called the net');
  }
});

test('a capture that throws on start answers the refusal and the flow does not throw', async () => {
  const { flow } = harness({ capture: fakeCapture({ throwsOnStart: true }) });
  let thrown = null;
  try {
    await flow.start();
  } catch (error) {
    thrown = error;
  }
  assert.equal(thrown, null, 'the flow threw out of start');
  assert.equal(flow.getState(), 'refusal');
  assert.equal(flow.getDetail().reason, 'refused');
});

test('a flow without a capture answers the refusal for no stream', async () => {
  const flow = createMicFlow({ net: fakeNet(), getToken: () => TOKEN, setTimeout: () => 1, clearTimeout: () => {}, wait: async () => {} });
  await flow.start();
  await drain();
  assert.equal(flow.getState(), 'refusal');
  assert.equal(flow.getDetail().reason, 'no-stream');
  assert.equal(flow.getDetail().sentence, 'No microphone stream is available, so nothing is recorded.');
});

// -- the send: stop, encode, upload, poll, result --

test('stop sends the take and the result carries the job result and the capped flag', async () => {
  const { flow, capture, net, changes } = harness();
  await flow.start();
  await drain();
  flow.stop();
  await drain();
  assert.equal(flow.getState(), 'result');
  assert.deepEqual(flow.getDetail().result, { text: 'the words', segments: [] });
  assert.equal(flow.getDetail().capped, false);
  assert.equal(capture.calls.stop, 1);
  const upload = net.calls.find((call) => call.kind === 'upload');
  assert.ok(upload.wav instanceof Uint8Array, 'the uploaded take is not WAV bytes');
  assert.equal(upload.wav.length, 44 + 3 * 2);
  assert.equal(String.fromCharCode(...upload.wav.subarray(0, 4)), 'RIFF');
  const poll = net.calls.find((call) => call.kind === 'poll');
  assert.equal(poll.jobId, JOB_ID);
  assert.deepEqual(changes.map((change) => change.state), ['recording', 'sending', 'result']);
});

test('the poll waits the poll delay between two queued answers and the done answer ends the poll', async () => {
  const { flow, net, waits } = harness({
    net: fakeNet({
      uploads: [queued()],
      polls: [
        Object.freeze({ outcome: 'QUEUED', queuePosition: 2 }),
        Object.freeze({ outcome: 'QUEUED', queuePosition: 1 }),
        done({ text: 'the words' }),
      ],
    }),
  });
  await flow.start();
  await drain();
  flow.stop();
  await drain();
  assert.equal(flow.getState(), 'result');
  assert.equal(net.calls.filter((call) => call.kind === 'poll').length, 3);
  assert.deepEqual(waits, [POLL_DELAY_MS, POLL_DELAY_MS]);
});

// -- the upload rate-limit retry --

test('an upload rate-limited with Retry-After 3 waits three seconds and retries the upload', async () => {
  const { flow, net, waits } = harness({
    net: fakeNet({ uploads: [rateLimited(3), queued()], polls: [done({ text: 'the words' })] }),
  });
  await flow.start();
  await drain();
  flow.stop();
  await drain();
  assert.equal(flow.getState(), 'result');
  assert.equal(net.calls.filter((call) => call.kind === 'upload').length, 2);
  assert.deepEqual(waits, [3000]);
});

test('an upload rate-limited with no usable Retry-After waits the schedule', async () => {
  const { flow, net, waits } = harness({
    net: fakeNet({ uploads: [rateLimited(null), rateLimited(null), queued()], polls: [done({ text: 'the words' })] }),
  });
  await flow.start();
  await drain();
  flow.stop();
  await drain();
  assert.equal(flow.getState(), 'result');
  assert.equal(net.calls.filter((call) => call.kind === 'upload').length, 3);
  assert.deepEqual(waits, [2000, 4000]);
  assert.equal(SCHEDULE_SECONDS[0] * 1000, 2000);
});

test('a rate-limited upload that never clears is tried the attempt bound and answers the error', async () => {
  const { flow, net, waits } = harness({
    net: fakeNet({ uploads: Array(MAX_ATTEMPTS + 1).fill(rateLimited(null)), polls: [] }),
  });
  await flow.start();
  await drain();
  flow.stop();
  await drain();
  assert.equal(flow.getState(), 'error');
  assert.equal(flow.getDetail().reason, 'failed');
  assert.equal(flow.getDetail().sentence, 'The take cannot be sent, so nothing is transcribed.');
  assert.equal(net.calls.filter((call) => call.kind === 'upload').length, MAX_ATTEMPTS);
  assert.equal(net.calls.filter((call) => call.kind === 'poll').length, 0);
  assert.deepEqual(waits, [2000, 4000, 8000, 16000]);
});

// -- the poll failed retry (the rate-limited poll and the network error) --

test('a poll the net answers FAILED backs off and retries, and the done answer lands', async () => {
  const { flow, net, waits } = harness({
    net: fakeNet({ uploads: [queued()], polls: [failedAnswer(), done({ text: 'the words' })] }),
  });
  await flow.start();
  await drain();
  flow.stop();
  await drain();
  assert.equal(flow.getState(), 'result');
  assert.equal(net.calls.filter((call) => call.kind === 'poll').length, 2);
  assert.deepEqual(waits, [2000], 'the failed poll did not back off on the schedule');
  assert.deepEqual(flow.getDetail().result, { text: 'the words' });
});

test('a poll FAILED that never clears is retried the attempt bound and answers the error', async () => {
  const { flow, net, waits } = harness({
    net: fakeNet({ uploads: [queued()], polls: Array(MAX_ATTEMPTS + 1).fill(failedAnswer()) }),
  });
  await flow.start();
  await drain();
  flow.stop();
  await drain();
  assert.equal(flow.getState(), 'error');
  assert.equal(flow.getDetail().reason, 'failed');
  assert.equal(net.calls.filter((call) => call.kind === 'poll').length, MAX_ATTEMPTS);
  assert.deepEqual(waits, [2000, 4000, 8000, 16000]);
});

// -- the terminal job answers --

test('a failed job answer is a terminal error with the job error', async () => {
  const { flow, net, waits } = harness({
    net: fakeNet({ uploads: [queued()], polls: [Object.freeze({ outcome: 'FAILED_JOB', error: 'the engine refused' })] }),
  });
  await flow.start();
  await drain();
  flow.stop();
  await drain();
  assert.equal(flow.getState(), 'error');
  assert.equal(flow.getDetail().reason, 'failed-job');
  assert.equal(flow.getDetail().error, 'the engine refused');
  assert.equal(flow.getDetail().sentence, 'The transcription job ends without a result.');
  assert.equal(net.calls.filter((call) => call.kind === 'poll').length, 1);
  assert.deepEqual(waits, [], 'a terminal answer waited');
});

test('an expired job answer is a terminal error', async () => {
  const { flow, net } = harness({
    net: fakeNet({ uploads: [queued()], polls: [Object.freeze({ outcome: 'EXPIRED' })] }),
  });
  await flow.start();
  await drain();
  flow.stop();
  await drain();
  assert.equal(flow.getState(), 'error');
  assert.equal(flow.getDetail().reason, 'expired');
  assert.equal(flow.getDetail().sentence, 'The transcription job is not available.');
  assert.equal(net.calls.filter((call) => call.kind === 'poll').length, 1);
});

test('a bad-format poll answer is a terminal error', async () => {
  const { flow, net } = harness({
    net: fakeNet({ uploads: [queued()], polls: [Object.freeze({ outcome: 'BAD_FORMAT' })] }),
  });
  await flow.start();
  await drain();
  flow.stop();
  await drain();
  assert.equal(flow.getState(), 'error');
  assert.equal(flow.getDetail().reason, 'bad-format');
  assert.equal(flow.getDetail().sentence, 'The transcription could not be read.');
  assert.equal(net.calls.filter((call) => call.kind === 'poll').length, 1);
});

// -- the no-token refusal --

test('with no session token the flow sends nothing and answers the refusal for no token', async () => {
  const { flow, net } = harness({ getToken: () => null });
  await flow.start();
  await drain();
  flow.stop();
  await drain();
  assert.equal(flow.getState(), 'refusal');
  assert.equal(flow.getDetail().reason, 'no-token');
  assert.equal(flow.getDetail().sentence, 'There is no session, so the take is not sent.');
  assert.equal(net.calls.length, 0, 'the no-token flow called the net');
});

test('an empty or throwing token is no token and the flow sends nothing', async () => {
  for (const getToken of [() => '', () => { throw new Error('no token'); }]) {
    const { flow, net } = harness({ getToken });
    await flow.start();
    await drain();
    flow.stop();
    await drain();
    assert.equal(flow.getState(), 'refusal');
    assert.equal(flow.getDetail().reason, 'no-token');
    assert.equal(net.calls.length, 0);
  }
});

// -- the five-minute cap --

test('the cap fires at the five-minute length, sends the partial take and reports capped', async () => {
  const { flow, timers, capture, net, changes } = harness({
    net: fakeNet({ uploads: [queued()], polls: [done({ text: 'the partial words' })] }),
  });
  await flow.start();
  await drain();
  assert.equal(timers.active().length, 1);
  timers.fire(timers.armed[0].handle);
  await drain();
  assert.equal(flow.getState(), 'result');
  assert.equal(flow.getDetail().capped, true);
  assert.deepEqual(flow.getDetail().result, { text: 'the partial words' });
  assert.equal(capture.calls.stop, 1);
  assert.equal(net.calls.filter((call) => call.kind === 'upload').length, 1);
  assert.deepEqual(
    changes.filter((change) => change.state === 'sending').map((change) => change.detail.capped),
    [true],
  );
});

test('the cap timer is cleared when the take is stopped before the cap', async () => {
  const { flow, timers, net } = harness();
  await flow.start();
  await drain();
  flow.stop();
  await drain();
  assert.equal(timers.armed[0].cleared, true);
  assert.equal(timers.active().length, 0);
  const before = net.calls.length;
  timers.fire(timers.armed[0].handle);
  await drain();
  assert.equal(net.calls.length, before, 'a fired-after-stop cap sent again');
  assert.equal(flow.getState(), 'result');
});

test('a custom cap length arms the timer at that length', async () => {
  const { flow, timers } = harness({ maxDurationMs: 1500 });
  await flow.start();
  await drain();
  assert.equal(timers.armed[0].ms, 1500);
});

// -- the stop and the cancel --

test('cancel drops the take: the capture is stopped, nothing is sent and the flow answers idle', async () => {
  const { flow, capture, net, timers } = harness();
  await flow.start();
  await drain();
  flow.cancel();
  await drain();
  assert.equal(flow.getState(), 'idle');
  assert.equal(capture.calls.stop, 1);
  assert.equal(net.calls.length, 0);
  assert.equal(timers.armed[0].cleared, true);
});

test('cancel from sending drops the answers in flight and the flow answers idle', async () => {
  const { flow, net, release } = harness({
    waitAuto: false,
    net: fakeNet({ uploads: [queued()], polls: [Object.freeze({ outcome: 'QUEUED', queuePosition: 1 }), done({ text: 'late' })] }),
  });
  await flow.start();
  await drain();
  flow.stop();
  // The upload lands and the first poll answers queued, so the poll loop waits; the flow is
  // sending while it waits.
  await drain();
  assert.equal(flow.getState(), 'sending');
  flow.cancel();
  await drain();
  assert.equal(flow.getState(), 'idle');
  assert.deepEqual(flow.getDetail(), { state: 'idle' });
  // The held wait is released: the dropped run must not answer and must not poll again.
  release();
  await drain();
  assert.equal(flow.getState(), 'idle', 'a dropped run responds after the cancel');
  assert.equal(net.calls.filter((call) => call.kind === 'poll').length, 1, 'the dropped run polled again');
});

test('the poll waits the literal one thousand milliseconds between two queued answers', async () => {
  const { flow, net, waits } = harness({
    net: fakeNet({
      uploads: [queued()],
      polls: [
        Object.freeze({ outcome: 'QUEUED', queuePosition: 2 }),
        Object.freeze({ outcome: 'QUEUED', queuePosition: 1 }),
        done({ text: 'the words' }),
      ],
    }),
  });
  await flow.start();
  await drain();
  flow.stop();
  await drain();
  assert.equal(flow.getState(), 'result');
  assert.equal(net.calls.filter((call) => call.kind === 'poll').length, 3);
  assert.deepEqual(waits, [1000, 1000]);
});

test('an upload rate-limited with Retry-After 600 waits the cap of sixty seconds', async () => {
  const { flow, net, waits } = harness({
    net: fakeNet({ uploads: [rateLimited(600), queued()], polls: [done({ text: 'the words' })] }),
  });
  await flow.start();
  await drain();
  flow.stop();
  await drain();
  assert.equal(flow.getState(), 'result');
  assert.equal(net.calls.filter((call) => call.kind === 'upload').length, 2);
  assert.deepEqual(waits, [60000]);
  assert.equal(MAX_WAIT_SECONDS, 60);
});

test('the detail passed to the state listener and the detail from the flow are frozen', async () => {
  const { flow, changes } = harness();
  await flow.start();
  await drain();
  flow.stop();
  await drain();
  assert.ok(changes.length > 1, 'the flow emitted too few state changes');
  for (const change of changes) {
    assert.equal(Object.isFrozen(change.detail), true);
  }
  assert.equal(Object.isFrozen(flow.getDetail()), true);
});

test('a start that is not from idle is ignored', async () => {
  const { flow, capture } = harness();
  await flow.start();
  await drain();
  const answer = await flow.start();
  await drain();
  assert.equal(answer, 'recording');
  assert.equal(flow.getState(), 'recording');
  assert.equal(capture.calls.start, 1, 'a second start recorded again');
});

// -- the module source --

test('the flow module carries no DOM, storage, page or network code of its own', () => {
  const forbidden = ['document.', 'window.', 'localStorage', 'sessionStorage', 'fetch(', 'XMLHttpRequest', 'MediaRecorder'];
  // Control: the scan reads the source text, so it ran over real code and not an empty text.
  assert.ok(FLOW_SOURCE.includes('export function createMicFlow('), 'the flow source is read');
  for (const token of forbidden) {
    assert.equal(FLOW_SOURCE.includes(token), false, token);
  }
  // The module imports only the two seams it drives.
  const imports = FLOW_SOURCE.match(/from '([^']+)'/g) || [];
  assert.deepEqual(imports, ["from './mic-wav.js'", "from './transcriptions-upload.js'"]);
});

// -- the microphone is released when the start answers after a cancel dropped the take --

test('a cancel while the permission prompt is open stops the capture that starts afterwards and emits no recording state', async () => {
  const capture = fakeCapture({ heldStart: true });
  const { flow, changes } = harness({ capture });
  const started = flow.start();
  await drain();
  flow.cancel();
  capture.allow();
  await started;
  await drain();
  assert.equal(capture.calls.start, 1);
  assert.equal(capture.calls.stop, 1);
  assert.equal(changes.some((change) => change.state === STATES.RECORDING), false);
  assert.equal(flow.getState(), STATES.IDLE);
});

test('a second start while the permission prompt is open does not start a second capture', async () => {
  const capture = fakeCapture({ heldStart: true });
  const { flow } = harness({ capture });
  const first = flow.start();
  await drain();
  await flow.start();
  await drain();
  assert.equal(capture.calls.start, 1);
  capture.allow();
  await first;
  await drain();
  assert.equal(flow.getState(), STATES.RECORDING);
});

test('a take after a cancelled take starts a new capture and records again', async () => {
  const capture = fakeCapture({ heldStart: true });
  const { flow } = harness({ capture });
  const first = flow.start();
  await drain();
  capture.allow();
  await first;
  await drain();
  assert.equal(flow.getState(), STATES.RECORDING);
  flow.cancel();
  assert.equal(flow.getState(), STATES.IDLE);
  await flow.start();
  await drain();
  assert.equal(capture.calls.start, 2);
  assert.equal(flow.getState(), STATES.RECORDING);
});
