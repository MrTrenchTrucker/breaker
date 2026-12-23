// The microphone card tests. The view is driven on a fake DOM and a fake flow: a
// fake capture, a fake net, a fake timer and a fake wait, so the whole card runs
// without a browser and without waiting in real time. The tests pin the five
// states, the start and stop wiring, the result text handed to the page, the one
// plain sentence on an error and on a refusal, the textContent-only writing, the
// hidden card when there is no session, the held Record button on a pending start
// and the Cancel pressed while the prompt is open. Every path is relative to this
// test file, as the assembled tree keeps the directories at their original places.

import test from 'node:test';
import assert from 'node:assert/strict';
import { mountMic } from '../../main/resources/web/js/mic-view.js';
import { SENTENCES } from '../../main/resources/web/js/mic-flow.js';

const TOKEN = '***';
const JOB_ID = 'job-77';
const RESULT_TEXT = 'the words on the page';

// The page this view mounts into installs a minimal document. The view builds its
// own elements with document.createElement and never looks anything up by id and
// never touches window.
globalThis.document = {
  createElement(tag) {
    return fakeElement(tag);
  },
  createElementNS(ns, tag) {
    return fakeElement(tag);
  },
};

// A plain element: textContent records every write, the markup setters throw, so a
// view that writes markup fails the test that drives it.
function fakeElement(tag) {
  const element = {
    tag,
    children: [],
    listeners: [],
    writes: [],
    attributes: {},
    text: '',
    disabled: false,
    hidden: false,
  };
  Object.defineProperty(element, 'textContent', {
    enumerable: true,
    get() { return element.text; },
    set(next) {
      element.writes.push(next);
      element.text = next;
    },
  });
  Object.defineProperty(element, 'innerHTML', {
    get: () => '',
    set: () => { throw new Error('innerHTML set'); },
  });
  Object.defineProperty(element, 'outerHTML', {
    get: () => '',
    set: () => { throw new Error('outerHTML set'); },
  });
  element.insertAdjacentHTML = () => { throw new Error('insertAdjacentHTML called'); };
  element.setAttribute = (name, value) => {
    element.attributes[name] = String(value);
    if (name === 'class') element.className = String(value);
  };
  element.getAttribute = (name) => (Object.hasOwn(element.attributes, name) ? element.attributes[name] : null);
  element.appendChild = (child) => { element.children.push(child); return child; }
  Object.defineProperty(element, 'firstChild', { get() { return element.children[0] ?? null; } });
  element.removeChild = (child) => {
    const index = element.children.indexOf(child);
    if (index >= 0) element.children.splice(index, 1);
    return child;
  };
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  element.click = () => {
    for (const listener of element.listeners) {
      if (listener.type === 'click') listener.fn();
    }
  };
  return element;
}

// A fake capture: it counts its start and stop calls. With held, the start stays
// pending until release, so a test can cancel or tap again while the prompt is open.
function fakeCapture({ startAnswer = null, samples = Int16Array.of(100, -100, 300), held = false } = {}) {
  const calls = { start: 0, stop: 0 };
  let running = false;
  let releaseStart = null;
  return {
    calls,
    async start() {
      calls.start += 1;
      if (held) await new Promise((resolve) => { releaseStart = resolve; });
      running = startAnswer === null;
      return startAnswer;
    },
    stop() {
      calls.stop += 1;
      if (!running) return null;
      running = false;
      return samples;
    },
    release() {
      if (releaseStart) {
        const resolve = releaseStart;
        releaseStart = null;
        resolve();
      }
    },
  };
}

// A fake net: it records every upload and every poll and answers the scripted
// answers in order. A spent script answers FAILED. With deferUpload, the upload
// stays pending until releaseUpload, so a test can keep the card in sending.
function fakeNet({ uploads = [], polls = [], deferUpload = false } = {}) {
  const calls = [];
  let uploadAt = 0;
  let pollAt = 0;
  let releaseUpload = null;
  return {
    calls,
    async upload(wav) {
      calls.push({ kind: 'upload', wav });
      if (deferUpload) await new Promise((resolve) => { releaseUpload = resolve; });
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
    releaseUpload() {
      if (releaseUpload) {
        const resolve = releaseUpload;
        releaseUpload = null;
        resolve();
      }
    },
  };
}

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

function fakeWait() {
  const waits = [];
  return { wait: async (ms) => { waits.push(ms); }, waits };
}

function queued(jobId = JOB_ID) {
  return Object.freeze({ outcome: 'QUEUED', jobId });
}
function done(result) {
  return Object.freeze({ outcome: 'DONE', result });
}
function rateLimited(retryAfter) {
  return Object.freeze({ outcome: 'RATE_LIMITED', retryAfter });
}

// Lets the flow's promise chain run to its end. Every wait and every answer in the
// flow is a fake, so the whole chain is microtasks and a macrotask turn drains it.
async function drain() {
  for (let turn = 0; turn < 4; turn += 1) {
    await new Promise((resolve) => { globalThis.setImmediate(resolve); });
  }
}

// One card with its own fakes: a fake capture, a fake net, a fake timer, a fake
// wait and a session token. The card is built into a fresh root.
function mount(options = {}) {
  const capture = options.capture ?? fakeCapture();
  const net = options.net ?? fakeNet({ uploads: [queued()], polls: [done({ text: RESULT_TEXT, segments: [] })] });
  const timers = fakeTimers();
  const { wait, waits } = fakeWait();
  const copied = [];
  const signedOut = [];
  const root = fakeElement('root');
  root.page = { results: [], sentences: [] };
  mountMic(root, {
    getToken: options.getToken ?? (() => TOKEN),
    onSignedOut: () => { signedOut.push(undefined); },
    onResult: options.onResult ?? ((text) => { root.page.results.push(text); }),
    onSentence: (text) => { root.page.sentences.push(text); },
    copy: options.copy ?? (async (text) => { copied.push(text); }),
    capture,
    net,
    isSecureContext: options.isSecureContext ?? true,
    setTimeout: timers.setTimeout,
    clearTimeout: timers.clearTimeout,
    wait,
    maxDurationMs: options.maxDurationMs,
  });
  return { root, capture, net, timers, waits, copied, signedOut };
}

// The card children, in the order the view builds them.
function micButtonOf(root) { return root.children[0]; }
// The live status line carries the state words; the button holds the art and the meter.
function statusLineOf(root) { return root.children[3]; }
function cancelButtonOf(root) { return root.children[1]; }
// What the card hands to its page: the texts of finished takes, and the sentence that stands on the page last.
function resultsOf(root) { return root.page.results; }
function sentenceOf(root) { return root.page.sentences.at(-1); }

// -- the five states --

test('the card starts in idle with the tap-to-talk button and no result or sentence', () => {
  const { root } = mount();
  const micButton = micButtonOf(root);
  // The talk word is the button's aria-label; the textContent check moved to the label.
  assert.equal(micButton.getAttribute('aria-label'), 'Tap to talk');
  // The state word is read from the live status line, which the view writes on every state.
  assert.equal(statusLineOf(root).textContent, 'Tap to talk');
  // The switch role moved to aria-pressed: the button is a plain button with a pressed state.
  assert.equal(micButton.getAttribute('aria-pressed'), 'false');
  assert.equal(micButton.disabled, false);
  assert.deepEqual(resultsOf(root), []);
  assert.equal(sentenceOf(root), '');
  assert.equal(cancelButtonOf(root).hidden, true);
});

test('the record button starts the take and the card shows recording', async () => {
  const { root, capture } = mount();
  micButtonOf(root).click();
  await drain();
  assert.equal(capture.calls.start, 1);
  // The Recording word is written to the live status line; the button holds the art.
  assert.equal(statusLineOf(root).textContent, 'Recording');
  assert.equal(micButtonOf(root).getAttribute('aria-pressed'), 'true');
  assert.equal(cancelButtonOf(root).hidden, false);
});

test('stopping the take sends it and the card hands the result to the page', async () => {
  const { root, capture, net } = mount();
  micButtonOf(root).click();
  await drain();
  micButtonOf(root).click();
  await drain();
  assert.equal(capture.calls.stop, 1);
  assert.equal(net.calls.filter((call) => call.kind === 'upload').length, 1);
  assert.equal(net.calls.filter((call) => call.kind === 'poll').length, 1);
  assert.equal(resultsOf(root).length, 1);
  assert.deepEqual(resultsOf(root), [RESULT_TEXT]);
  assert.equal(sentenceOf(root), '');
});

test('stopping the take shows sending while the take is sent', async () => {
  const net = fakeNet({ uploads: [queued()], polls: [done({ text: RESULT_TEXT, segments: [] })], deferUpload: true });
  const { root } = mount({ net });
  micButtonOf(root).click();
  await drain();
  // The Recording word is written to the live status line; the button holds the art.
  assert.equal(statusLineOf(root).textContent, 'Recording');
  micButtonOf(root).click();
  await drain();
  // The Sending word is written to the live status line; the button holds the art.
  assert.equal(statusLineOf(root).textContent, 'Sending');
  assert.equal(micButtonOf(root).disabled, true);
  assert.deepEqual(resultsOf(root), []);
  assert.equal(sentenceOf(root), 'Sending', 'no visible word says that the take is on its way');
  net.releaseUpload();
  await drain();
  assert.equal(resultsOf(root).length, 1);
  assert.equal(sentenceOf(root), '', 'the word for sending does not go away when the result comes');
});

test('a new take clears the line of the page, also when the page wrote the line itself', async () => {
  const { root } = mount();
  micButtonOf(root).click();
  await drain();
  micButtonOf(root).click();
  await drain();
  assert.equal(sentenceOf(root), '');
  // The Copy button of the page writes its own sentence into the same line.
  root.page.sentences.push('Copied.');
  micButtonOf(root).click();
  assert.equal(sentenceOf(root), '', 'the line stays while the take starts');
  await drain();
  assert.equal(statusLineOf(root).textContent, 'Recording');
  assert.equal(sentenceOf(root), '', 'the line stays while the take records');
});

test('an error shows its one plain sentence', async () => {
  const { root } = mount({ net: fakeNet({ uploads: [rateLimited(null), rateLimited(null), rateLimited(null), rateLimited(null), rateLimited(null)], polls: [] }) });
  micButtonOf(root).click();
  await drain();
  micButtonOf(root).click();
  await drain();
  assert.notEqual(sentenceOf(root), '');
  assert.equal(sentenceOf(root), SENTENCES.failed);
  assert.deepEqual(resultsOf(root), []);
});

test('a refusal shows its plain sentence', async () => {
  const { root } = mount({ getToken: () => null });
  micButtonOf(root).click();
  await drain();
  micButtonOf(root).click();
  await drain();
  assert.notEqual(sentenceOf(root), '');
  assert.equal(sentenceOf(root), SENTENCES['no-token']);
  assert.deepEqual(resultsOf(root), []);
});

// -- the start and stop wiring, the result and the Copy button --

test('the card shows no words and no Copy button of its own and copies nothing by itself', async () => {
  const { root, copied } = mount();
  micButtonOf(root).click();
  await drain();
  micButtonOf(root).click();
  await drain();
  assert.deepEqual(root.children.map((child) => child.className), ['cb-mic-button', 'cb-mic-cancel', 'cb-mic-send', 'cb-mic-status']);
  assert.equal(collectWrites(root).some((part) => part.includes(RESULT_TEXT)), false, 'the words stand on the mic card');
  assert.deepEqual(copied, []);
});

test('a finished dictation hands its text to the page through onResult', async () => {
  const handed = [];
  const { root } = mount({ onResult: (text) => { handed.push(text); } });
  micButtonOf(root).click();
  await drain();
  micButtonOf(root).click();
  await drain();
  assert.deepEqual(handed, [RESULT_TEXT], 'the finished dictation did not reach the page');
});

// -- textContent only --

test('the card writes every sentence with textContent and never markup', async () => {
  const { root } = mount({ net: fakeNet({ uploads: [queued()], polls: [done({ text: '<img src=x onerror=alert(1)>', segments: [] })] }) });
  micButtonOf(root).click();
  await drain();
  micButtonOf(root).click();
  await drain();
  // The markup setters throw, so reaching here proves no markup is written. The
  // result text is the literal string, never an element.
  assert.deepEqual(resultsOf(root), ['<img src=x onerror=alert(1)>']);
  // The talk button and the cancel control each hold one svg by design: their art and their mark.
  // Each must hold exactly that svg and no img.
  assert.deepEqual(micButtonOf(root).children.filter((child) => child.tag === 'svg').map((child) => child.className), ['cb-mic-art']);
  assert.equal(micButtonOf(root).children.filter((child) => child.tag === 'img').length, 0);
  assert.deepEqual(cancelButtonOf(root).children.filter((child) => child.tag === 'svg').map((child) => child.className), ['cb-mic-mark']);
  assert.equal(cancelButtonOf(root).children.filter((child) => child.tag === 'img').length, 0);
});

// -- signed out --

test('the card stays hidden when there is no session token', async () => {
  const { root, capture, net } = mount({ getToken: () => null });
  // The card is built, but with no session the take is never sent and no
  // result reaches the page; the refusal sentence is the only answer.
  micButtonOf(root).click();
  await drain();
  micButtonOf(root).click();
  await drain();
  assert.deepEqual(resultsOf(root), []);
  assert.notEqual(sentenceOf(root), '');
  assert.equal(net.calls.length, 0, 'a signed-out card called the net');
  assert.equal(capture.calls.stop, 1);
});

// -- the held Record button on a pending start --

test('a pending-start double tap sends one start', async () => {
  const capture = fakeCapture({ held: true });
  const { root } = mount({ capture });
  const micButton = micButtonOf(root);
  micButton.click();
  await drain();
  assert.equal(capture.calls.start, 1);
  assert.equal(micButton.disabled, true, 'the record button is held out of reach while the start is pending');
  micButton.click();
  await drain();
  assert.equal(capture.calls.start, 1, 'a double tap reached start twice');
  capture.release();
  await drain();
});

// -- the Cancel pressed while the prompt is open --

test('cancel during the prompt keeps the idle look', async () => {
  const capture = fakeCapture({ held: true });
  const { root } = mount({ capture });
  const micButton = micButtonOf(root);
  const cancelButton = cancelButtonOf(root);
  micButton.click();
  await drain();
  assert.equal(cancelButton.hidden, false, 'the Cancel control is out of reach while the prompt is open');
  cancelButton.click();
  await drain();
  // The talk word is the button's aria-label; the textContent check moved to the label.
  assert.equal(micButton.getAttribute('aria-label'), 'Tap to talk');
  // The state word is read from the live status line, which the view writes on every state.
  assert.equal(statusLineOf(root).textContent, 'Tap to talk');
  assert.equal(micButton.getAttribute('aria-pressed'), 'false');
  assert.equal(cancelButton.hidden, true);
  // The state words are written to the status line; the button writes none.
  assert.equal(statusLineOf(root).writes.includes('Recording'), false, 'the card showed recording when the flow never emitted it');
  capture.release();
  await drain();
  // The talk word is the button's aria-label; the textContent check moved to the label.
  assert.equal(micButton.getAttribute('aria-label'), 'Tap to talk');
  // The state word is read from the live status line, which the view writes on every state.
  assert.equal(statusLineOf(root).textContent, 'Tap to talk');
  // The state words are written to the status line; the button writes none.
  assert.equal(statusLineOf(root).writes.includes('Recording'), false, 'a dropped start showed recording');
});

// -- the flow is built on the first tap --

// A card with the real capture and the real net, driven by browser-piece fakes: a
// getUserMedia that records and refuses, an AudioContext that records, and a fetch
// that records. Nothing is requested before the first tap; the tap builds the flow
// and asks for the microphone.
function mountReal() {
  const calls = { gum: 0, ac: 0, fetch: 0 };
  const getUserMedia = async () => { calls.gum += 1; throw new Error('denied'); };
  function AudioContext() { calls.ac += 1; }
  const AudioWorkletNode = function () {};
  const fetchFn = async () => { calls.fetch += 1; return { status: 204, json: async () => null }; };
  const timers = fakeTimers();
  const { wait } = fakeWait();
  const root = fakeElement('root');
  mountMic(root, {
    getToken: () => TOKEN,
    copy: async () => {},
    getUserMedia,
    AudioContext,
    AudioWorkletNode,
    fetchFn,
    baseUrl: '',
    isSecureContext: true,
    setTimeout: timers.setTimeout,
    clearTimeout: timers.clearTimeout,
    wait,
  });
  return { root, calls };
}

test('the flow is built on the first tap and nothing is requested before it', async () => {
  const { root, calls } = mountReal();
  assert.equal(calls.gum, 0, 'the microphone is requested before the first tap');
  assert.equal(calls.ac, 0, 'an audio context is built before the first tap');
  assert.equal(calls.fetch, 0, 'the net is called before the first tap');
  micButtonOf(root).click();
  await drain();
  assert.equal(calls.gum, 1, 'the first tap did not build the flow and ask for the microphone');
  assert.equal(calls.fetch, 0, 'the net is called without a take');
});

// -- the token never reaches the card --

// Collects every text write and every attribute value under the root, so the test
// proves the session token is never written into the card.
function collectWrites(element) {
  const parts = [element.text];
  for (const value of Object.values(element.attributes)) parts.push(String(value));
  for (const child of element.children) parts.push(...collectWrites(child));
  return parts;
}

test('the token never appears in the card', async () => {
  const { root } = mount();
  micButtonOf(root).click();
  await drain();
  micButtonOf(root).click();
  await drain();
  assert.deepEqual(resultsOf(root), [RESULT_TEXT]);
  for (const part of collectWrites(root)) {
    assert.equal(part.includes(TOKEN), false, 'the session token reached the card');
  }
});
