// The microphone flow: the state machine over the capture, the WAV encode and the transcription net.
//
// The flow owns the states idle, recording, sending, result, error and refusal, and the
// transitions between them. It starts the capture, stops it at the end of the take or at
// the five-minute cap, encodes the take, uploads it with a bounded rate-limit retry, polls
// the job with a bounded failed-answer retry, and answers a frozen result, error or refusal.
// It decides the plain-http refusal before any capture is attempted: one unchanging
// sentence, nothing recorded, no redirect. With no session token it sends nothing and
// answers the refusal for no token. Every answer is frozen; it throws nothing; it carries no
// DOM and no storage. The view is a separate step and renders the text of a detail with
// textContent only. The wait and the cap timer are injected, so a test drives the whole
// flow without waiting in real time.

import { SAMPLE_RATE, encodeWav } from './mic-wav.js';
import { createTranscriptionsUpload } from './transcriptions-upload.js';

// The six states of the flow.
export const STATES = Object.freeze({
  IDLE: 'idle',
  RECORDING: 'recording',
  SENDING: 'sending',
  RESULT: 'result',
  ERROR: 'error',
  REFUSAL: 'refusal',
});

// The reasons a take ends without a result. The capture refusals carry the same reason
// strings the capture seam answers, so a refusal keeps its cause.
export const REASONS = Object.freeze({
  INSECURE: 'insecure',
  REFUSED: 'refused',
  NO_STREAM: 'no-stream',
  NO_AUDIO: 'no-audio',
  NO_CONTEXT: 'no-context',
  NO_SOURCE: 'no-source',
  NO_TOKEN: 'no-token',
  FAILED: 'failed',
  FAILED_JOB: 'failed-job',
  EXPIRED: 'expired',
  BAD_FORMAT: 'bad-format',
});

// One plain sentence per reason. The flow answers the reason and the sentence; the view
// renders the sentence as text, never as markup. The insecure sentence is the one unchanging
// plain-http refusal sentence.
export const SENTENCES = Object.freeze({
  insecure: 'This connection is not secure, so the microphone is not used.',
  refused: 'The microphone is blocked for this site. Allow it in the browser settings, then try again.',
  'no-stream': 'No microphone stream is available, so nothing is recorded.',
  'no-audio': 'The microphone stream carries no audio, so nothing is recorded.',
  'no-context': 'The audio context cannot be opened, so nothing is recorded.',
  'no-source': 'The microphone source cannot be opened, so nothing is recorded.',
  'no-token': 'There is no session, so the take is not sent.',
  failed: 'The take cannot be sent, so nothing is transcribed.',
  'failed-job': 'The transcription job ends without a result.',
  expired: 'The transcription job is not available.',
  'bad-format': 'The transcription could not be read.',
});

// The longest take, in milliseconds: five minutes. The cap timer fires at this length from
// the start of the recording; the take is stopped, the partial take is sent, and the result
// carries the capped flag.
export const DEFAULT_MAX_DURATION_MS = 5 * 60 * 1000;

// The wait between two polls of a queued job, in milliseconds.
export const POLL_DELAY_MS = 1000;
// The most processing answers one take polls for: 600 polls one second apart, about ten minutes.
export const MAX_PROCESSING_POLLS = 600;

// The most attempts for the upload and for the failed poll answers of one take, the first
// attempt included. A queued poll continues; only the failed answers are bounded.
export const MAX_ATTEMPTS = 5;
// The longest single wait, in seconds.
export const MAX_WAIT_SECONDS = 60;
// The wait in seconds after attempt k when the answer has no usable Retry-After: the entry at index k - 1.
export const SCHEDULE_SECONDS = Object.freeze([2, 4, 8, 16]);

// The wait in seconds for one attempt: the server's Retry-After when it is an integer of at
// least one, else the schedule entry for this attempt. Never more than MAX_WAIT_SECONDS.
function delayFor(answer, attempt) {
  const asked = isObject(answer) ? answer.retryAfter : undefined;
  const base = Number.isInteger(asked) && asked >= 1 ? asked : SCHEDULE_SECONDS[attempt - 1];
  return Math.min(base, MAX_WAIT_SECONDS);
}

function isObject(value) {
  return value !== null && typeof value === 'object';
}

// The token, or null when there is none: a throwing, missing or empty token is no token.
function tokenOf(getToken) {
  if (typeof getToken !== 'function') return null;
  let token;
  try {
    token = getToken();
  } catch {
    return null;
  }
  if (token === null || token === undefined || token === '') return null;
  return token;
}

// The secure context of the page, or false when it cannot be read: a throwing check is not
// a secure context, and the microphone is refused on it.
function secureOf(options) {
  if (typeof options.isSecureContext === 'function') {
    try {
      return Boolean(options.isSecureContext());
    } catch {
      return false;
    }
  }
  return options.isSecureContext !== false;
}

// The net of the flow: the instance or factory the caller carries, or the transcription
// net built from the baseUrl, fetchFn and getToken the caller carries.
function netOf(deps) {
  if (isObject(deps.net)) return deps.net;
  if (typeof deps.net === 'function') return deps.net();
  return createTranscriptionsUpload({
    baseUrl: deps.baseUrl,
    fetchFn: deps.fetchFn,
    getToken: deps.getToken,
  });
}

// The capture of one run: the instance or factory the caller carries, or null.
function captureOf(deps) {
  if (isObject(deps.capture)) return deps.capture;
  if (typeof deps.capture === 'function') return deps.capture();
  return null;
}

export function createMicFlow(deps) {
  const options = isObject(deps) ? deps : {};
  const maxDurationMs = Number.isFinite(options.maxDurationMs) && options.maxDurationMs > 0
    ? options.maxDurationMs
    : DEFAULT_MAX_DURATION_MS;
  const setTimer = typeof options.setTimeout === 'function' ? options.setTimeout : null;
  const clearTimer = typeof options.clearTimeout === 'function' ? options.clearTimeout : null;
  const wait = typeof options.wait === 'function'
    ? options.wait
    : (ms) => new Promise((resolve) => {
        if (setTimer) setTimer(resolve, ms);
        else globalThis.setTimeout(resolve, ms);
      });
  const onStateChange = typeof options.onStateChange === 'function' ? options.onStateChange : null;
  const onSignedOut = typeof options.onSignedOut === 'function' ? options.onSignedOut : null;

  const net = netOf(options);
  const getToken = options.getToken;

  let state = STATES.IDLE;
  let detail = Object.freeze({ state: STATES.IDLE });
  let capture = null;
  let capHandle = null;
  // The run counter: every answer of an earlier run is dropped, so a cancel or a new start
  // makes a late capture, upload or poll answer inert.
  let run = 0;
  // True while a capture start is awaiting the permission answer, so a second start cannot open a second capture.
  let starting = false;

  function emit(next, extra) {
    state = next;
    const payload = Object.freeze(Object.assign({ state: next }, extra || {}));
    detail = payload;
    if (onStateChange) {
      try {
        onStateChange(next, payload);
      } catch {
        // A throwing listener never changes the state of the flow.
      }
    }
  }

  function endTake() {
    if (capHandle !== null) {
      if (clearTimer) clearTimer(capHandle);
      else globalThis.clearTimeout(capHandle);
      capHandle = null;
    }
    const made = capture;
    capture = null;
    if (made && typeof made.stop === 'function') {
      try {
        return made.stop();
      } catch {
        return null;
      }
    }
    return null;
  }

  function refusal(reason, extra) {
    emit(STATES.REFUSAL, Object.assign({ reason, sentence: SENTENCES[reason] || '' }, extra || {}));
  }

  function failure(reason, extra) {
    emit(STATES.ERROR, Object.assign({ reason, sentence: SENTENCES[reason] || '' }, extra || {}));
  }

  // A signed-out answer ends the take with no further call: the flow answers idle, and the
  // view is told the session has ended.
  function signedOut() {
    run += 1;
    emit(STATES.IDLE, {});
    if (onSignedOut) onSignedOut();
  }

  // The upload of one take, with a bounded rate-limit retry. Answers the frozen QUEUED
  // answer of the net, the SIGNED_OUT answer, or null when the take could not be queued.
  async function uploadTake(wav, myRun) {
    for (let attempt = 1; attempt <= MAX_ATTEMPTS; attempt += 1) {
      let answer;
      try {
        answer = await net.upload(wav);
      } catch {
        answer = null;
      }
      if (myRun !== run) return null;
      if (isObject(answer) && answer.outcome === 'QUEUED') return answer;
      if (isObject(answer) && answer.outcome === 'SIGNED_OUT') return answer;
      if (isObject(answer) && answer.outcome === 'RATE_LIMITED') {
        if (attempt >= MAX_ATTEMPTS) return null;
        try {
          await wait(delayFor(answer, attempt) * 1000);
        } catch {
          return null;
        }
        if (myRun !== run) return null;
        continue;
      }
      return null;
    }
    return null;
  }

  // The poll of one job. A queued answer continues after the poll delay; a processing one
  // counts toward the cap, which ends the poll as failed. The done answer ends it with the
  // job result; the failed, expired and bad-format answers end it as terminal errors. A failed
  // answer backs off and retries, bounded, then ends as a failed error.
  async function pollTake(jobId, myRun) {
    let failedAttempts = 0;
    let processingPolls = 0;
    for (;;) {
      let answer;
      try {
        answer = await net.pollJob(jobId);
      } catch {
        answer = null;
      }
      if (myRun !== run) return null;
      if (isObject(answer) && answer.outcome === 'DONE') return answer;
      if (isObject(answer) && answer.outcome === 'SIGNED_OUT') return { terminal: 'signed-out', answer };
      if (isObject(answer) && answer.outcome === 'QUEUED') {
        if (answer.processing === true) processingPolls += 1;
        if (processingPolls >= MAX_PROCESSING_POLLS) return { terminal: 'failed', answer };
        try {
          await wait(POLL_DELAY_MS);
        } catch {
          return null;
        }
        if (myRun !== run) return null;
        continue;
      }
      if (isObject(answer) && answer.outcome === 'FAILED_JOB') return { terminal: 'failed-job', answer };
      if (isObject(answer) && answer.outcome === 'EXPIRED') return { terminal: 'expired', answer };
      if (isObject(answer) && answer.outcome === 'BAD_FORMAT') return { terminal: 'bad-format', answer };
      failedAttempts += 1;
      if (failedAttempts >= MAX_ATTEMPTS) return { terminal: 'failed', answer };
      try {
        await wait(delayFor(answer, failedAttempts) * 1000);
      } catch {
        return null;
      }
      if (myRun !== run) return null;
    }
  }

  // The send phase: the capture is stopped and released, the take is encoded, uploaded with
  // the rate-limit retry and polled with the failed retry, and the result or the error
  // follows. With no session token nothing is sent and the refusal for no token follows.
  async function sendTake(myRun, takeCapped) {
    const samples = endTake();
    if (tokenOf(getToken) === null) {
      refusal(REASONS.NO_TOKEN, { capped: takeCapped });
      return;
    }
    const wav = samples instanceof Int16Array ? encodeWav(samples) : null;
    if (wav === null) {
      failure(REASONS.FAILED, { capped: takeCapped });
      return;
    }
    // The length of the take, counted from its samples before they are sent.
    const durationMs = Math.round(samples.length * 1000 / SAMPLE_RATE);
    const queued = await uploadTake(wav, myRun);
    if (myRun !== run) return;
    if (isObject(queued) && queued.outcome === 'SIGNED_OUT') {
      signedOut();
      return;
    }
    if (queued === null) {
      failure(REASONS.FAILED, { capped: takeCapped });
      return;
    }
    const polled = await pollTake(queued.jobId, myRun);
    if (myRun !== run) return;
    if (polled === null) return;
    if (polled.terminal === 'signed-out') {
      signedOut();
      return;
    }
    if (polled.terminal === undefined) {
      emit(STATES.RESULT, { capped: takeCapped, durationMs, result: isObject(polled.result) && isObject(polled.result.result) ? polled.result.result : polled.result });
      return;
    }
    if (polled.terminal === 'failed-job') {
      failure(REASONS.FAILED_JOB, {
        capped: takeCapped,
        error: polled.answer.error === undefined ? null : polled.answer.error,
      });
      return;
    }
    if (polled.terminal === 'expired') {
      failure(REASONS.EXPIRED, { capped: takeCapped });
      return;
    }
    if (polled.terminal === 'bad-format') {
      failure(REASONS.BAD_FORMAT, { capped: takeCapped });
      return;
    }
    failure(REASONS.FAILED, { capped: takeCapped });
  }

  // The cap: the recording reached its length. The partial take is stopped and sent, and
  // the result carries the capped flag.
  function onCap(myRun) {
    if (myRun !== run) return;
    if (state !== STATES.RECORDING) return;
    emit(STATES.SENDING, { capped: true });
    sendTake(myRun, true);
  }

  // Starts a take. The plain-http refusal is decided before any capture is attempted: one
  // unchanging sentence, nothing recorded. The capture start refusal keeps its reason.
  async function start() {
    if (state !== STATES.IDLE || starting) return state;
    if (!secureOf(options)) {
      refusal(REASONS.INSECURE);
      return state;
    }
    const made = captureOf(options);
    if (made === null || typeof made.start !== 'function') {
      refusal(REASONS.NO_STREAM);
      return state;
    }
    run += 1;
    const myRun = run;
    let answer = null;
    let threw = false;
    starting = true;
    try {
      answer = await made.start();
    } catch {
      threw = true;
    } finally {
      starting = false;
    }
    if (myRun !== run) {
      // A cancel can drop the take while the permission prompt is open. A capture that starts anyway is released.
      if (!threw && answer === null && typeof made.stop === 'function') {
        try {
          made.stop();
        } catch {
          // The release failed; there is nothing more to do for a dropped take.
        }
      }
      return state;
    }
    if (threw || answer !== null) {
      const reason = !threw && isObject(answer) && typeof answer.reason === 'string' && SENTENCES[answer.reason]
        ? answer.reason
        : REASONS.REFUSED;
      refusal(reason);
      return state;
    }
    capture = made;
    emit(STATES.RECORDING, {});
    capHandle = setTimer
      ? setTimer(() => onCap(myRun), maxDurationMs)
      : globalThis.setTimeout(() => onCap(myRun), maxDurationMs);
    return state;
  }

  // Ends the take: the take is encoded, uploaded and polled, and the result or the
  // error follows. Only from recording.
  function stop() {
    if (state !== STATES.RECORDING) return state;
    const myRun = run;
    emit(STATES.SENDING, { capped: false });
    sendTake(myRun, false);
    return state;
  }

  // Drops the take: the cap timer is cleared, the capture is stopped and released, and
  // nothing is sent. The flow answers idle. From sending the answers in flight are dropped
  // by the run counter.
  function cancel() {
    run += 1;
    endTake();
    emit(STATES.IDLE, {});
    return state;
  }

  return Object.freeze({
    start,
    stop,
    cancel,
    getState: () => state,
    getDetail: () => detail,
  });
}
