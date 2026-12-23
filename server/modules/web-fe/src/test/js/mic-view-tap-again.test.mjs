// The tap-to-talk tests after a take has ended. A tap after a result, an error or a
// refusal starts a new take; a tap while a take is being sent neither starts a second
// take nor drops the one in flight. The card is driven on a fake DOM with a fake capture,
// a fake net, a fake timer and a fake wait, so the whole card runs without a browser and
// without waiting in real time. Every path is relative to this test file, as the
// assembled tree keeps the directories at their original places.

import test from 'node:test';
import assert from 'node:assert/strict';
import { mountMic } from '../../main/resources/web/js/mic-view.js';
import { fakeElement as sharedFakeElement } from './site-dom-fixtures.mjs';

const TOKEN = '***';
const JOB_ID = 'job-77';
const RESULT_TEXT = 'the words on the page';

// The page this view mounts into installs a minimal document. The view builds its
// own elements with document.createElement and never looks anything up by id.
globalThis.document = {
  createElement(tag) {
    return fakeElement(tag);
  },
  createElementNS(ns, tag) {
    return fakeElement(tag);
  },
};

// A plain element with the parts of the DOM the card uses.
function fakeElement(tag) {
  const element = {
    tag,
    children: [],
    listeners: [],
    attributes: {},
    text: '',
    disabled: false,
    hidden: false,
  };
  Object.defineProperty(element, 'textContent', {
    enumerable: true,
    get() { return element.text; },
    set(next) { element.text = next; },
  });
  element.setAttribute = (name, value) => {
    element.attributes[name] = String(value);
    if (name === 'class') element.className = String(value);
  };
  element.getAttribute = (name) => (Object.hasOwn(element.attributes, name) ? element.attributes[name] : null);
  element.appendChild = (child) => { element.children.push(child); return child; };
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  element.removeEventListener = (type, fn) => {
    element.listeners = element.listeners.filter((listener) => listener.type !== type || listener.fn !== fn);
  };
  element.listenerCount = (type) => element.listeners.filter((listener) => listener.type === type).length;
  element.click = () => {
    for (const listener of element.listeners) {
      if (listener.type === 'click') listener.fn();
    }
  };
  return element;
}

// A fake capture: each start takes the next scripted answer, null starts the take and an
// object refuses it. Stop answers the samples while a take runs.
function fakeCapture(startAnswers = []) {
  const calls = { start: 0, stop: 0 };
  const answers = startAnswers.slice();
  let running = false;
  return {
    calls,
    async start() {
      calls.start += 1;
      const answer = answers.length > 0 ? answers.shift() : null;
      running = answer === null;
      return answer;
    },
    stop() {
      calls.stop += 1;
      if (!running) return null;
      running = false;
      return Int16Array.of(100, -100, 300);
    },
  };
}

// A fake net: it records every upload and every poll and answers the scripted answers in
// order; a spent script answers FAILED. With held, the upload stays pending until
// releaseUpload, so a test can keep the card in the sending state.
function fakeNet({ uploads = [], polls = [], held = false } = {}) {
  const calls = [];
  const queuedUploads = uploads.slice();
  const queuedPolls = polls.slice();
  let release = null;
  return {
    calls,
    async upload() {
      calls.push('upload');
      if (held) await new Promise((resolve) => { release = resolve; });
      return queuedUploads.length > 0 ? queuedUploads.shift() : Object.freeze({ outcome: 'FAILED' });
    },
    async pollJob() {
      calls.push('poll');
      return queuedPolls.length > 0 ? queuedPolls.shift() : Object.freeze({ outcome: 'FAILED' });
    },
    releaseUpload() {
      if (release) {
        const resolve = release;
        release = null;
        resolve();
      }
    },
  };
}

function queued() {
  return Object.freeze({ outcome: 'QUEUED', jobId: JOB_ID });
}
function done() {
  return Object.freeze({ outcome: 'DONE', result: { text: RESULT_TEXT, segments: [] } });
}
function rateLimited() {
  return Object.freeze({ outcome: 'RATE_LIMITED', retryAfter: null });
}

// Lets the flow's promise chain run to its end. Every wait and every answer in the flow
// is a fake, so the whole chain is microtasks and a macrotask turn drains it.
async function drain() {
  for (let turn = 0; turn < 4; turn += 1) {
    await new Promise((resolve) => { globalThis.setImmediate(resolve); });
  }
}

// One card with its own fakes. The token is read on every call, so a test can take the
// session away and give it back between takes.
function mount(options = {}) {
  const capture = options.capture ?? fakeCapture();
  const net = options.net ?? fakeNet({ uploads: [queued()], polls: [done()] });
  const root = fakeElement('root');
  mountMic(root, {
    getToken: options.getToken ?? (() => TOKEN),
    copy: async () => {},
    capture,
    net,
    isSecureContext: true,
    setTimeout: () => 1,
    clearTimeout: () => {},
    wait: async () => {},
  });
  return { root, capture, net };
}

// The card children, in the order the view builds them: the button, the Cancel control,
// the result area and the sentence area.
function micButtonOf(root) { return root.children[0]; }
// The live status line carries the state words; the button holds the art and the meter.
function statusLineOf(root) { return root.children[5]; }
function resultAreaOf(root) { return root.children[2]; }
function sentenceAreaOf(root) { return root.children[3]; }

test('a tap after a result starts a new take and the finished result leaves the card', async () => {
  const net = fakeNet({ uploads: [queued(), queued()], polls: [done(), done()] });
  const { root, capture } = mount({ net });
  micButtonOf(root).click();
  await drain();
  micButtonOf(root).click();
  await drain();
  assert.equal(resultAreaOf(root).hidden, false, 'the first take did not show its result');
  micButtonOf(root).click();
  await drain();
  assert.equal(capture.calls.start, 2, 'a tap after a result did not start a new take');
  // The Recording word is written to the live status line; the button holds the art.
  assert.equal(statusLineOf(root).textContent, 'Recording');
  assert.equal(resultAreaOf(root).hidden, true, 'the finished result stayed on the card while recording');
  micButtonOf(root).click();
  await drain();
  assert.equal(capture.calls.stop, 2, 'the second tap did not stop the new take');
  assert.equal(net.calls.filter((call) => call === 'upload').length, 2, 'the new take did not get sent');
  assert.equal(resultAreaOf(root).hidden, false, 'the new take did not show its result');
});

test('a tap after an error starts a new take and the error sentence leaves the card', async () => {
  const net = fakeNet({ uploads: [rateLimited(), rateLimited(), rateLimited(), rateLimited(), rateLimited()] });
  const { root, capture } = mount({ net });
  micButtonOf(root).click();
  await drain();
  micButtonOf(root).click();
  await drain();
  assert.equal(sentenceAreaOf(root).hidden, false, 'the failed take did not show its sentence');
  micButtonOf(root).click();
  await drain();
  assert.equal(capture.calls.start, 2, 'a tap after an error did not start a new take');
  // The Recording word is written to the live status line; the button holds the art.
  assert.equal(statusLineOf(root).textContent, 'Recording');
  assert.equal(sentenceAreaOf(root).hidden, true, 'the error sentence stayed on the card while recording');
});

test('a tap after a refusal from the session starts a new take once the session is back', async () => {
  let token = null;
  const { root, capture } = mount({ getToken: () => token });
  micButtonOf(root).click();
  await drain();
  micButtonOf(root).click();
  await drain();
  assert.equal(sentenceAreaOf(root).hidden, false, 'the take with no session did not show its refusal');
  token = TOKEN;
  micButtonOf(root).click();
  await drain();
  assert.equal(capture.calls.start, 2, 'a tap after a refusal did not start a new take');
  // The Recording word is written to the live status line; the button holds the art.
  assert.equal(statusLineOf(root).textContent, 'Recording');
  assert.equal(sentenceAreaOf(root).hidden, true, 'the refusal sentence stayed on the card while recording');
});

test('a tap after a refusal from the capture starts a new take', async () => {
  const capture = fakeCapture([{ reason: 'no-stream' }]);
  const { root } = mount({ capture });
  micButtonOf(root).click();
  await drain();
  assert.equal(sentenceAreaOf(root).hidden, false, 'the refused start did not show its refusal');
  micButtonOf(root).click();
  await drain();
  assert.equal(capture.calls.start, 2, 'a tap after a capture refusal did not start a new take');
  // The Recording word is written to the live status line; the button holds the art.
  assert.equal(statusLineOf(root).textContent, 'Recording');
});

test('a tap while the take is sent neither starts another take nor drops the one in flight', async () => {
  const net = fakeNet({ uploads: [queued()], polls: [done()], held: true });
  const { root, capture } = mount({ net });
  micButtonOf(root).click();
  await drain();
  micButtonOf(root).click();
  await drain();
  // The Sending word is written to the live status line; the button holds the art.
  assert.equal(statusLineOf(root).textContent, 'Sending');
  micButtonOf(root).click();
  await drain();
  assert.equal(capture.calls.start, 1, 'a tap while sending started another take');
  // The Sending word is written to the live status line; the button holds the art.
  assert.equal(statusLineOf(root).textContent, 'Sending', 'a tap while sending changed the card');
  net.releaseUpload();
  await drain();
  assert.deepEqual(net.calls, ['upload', 'poll'], 'a tap while sending sent the take again or dropped it');
  assert.equal(resultAreaOf(root).hidden, false, 'the take in flight did not show its result');
});

test('after dispose a tap on the mic button or the copy button does nothing', async () => {
  const capture = fakeCapture();
  const net = fakeNet({ uploads: [queued()], polls: [done()] });
  const root = fakeElement('root');
  const copied = [];
  const card = mountMic(root, {
    getToken: () => TOKEN,
    copy: async (text) => { copied.push(text); },
    capture,
    net,
    isSecureContext: true,
    setTimeout: () => 1,
    clearTimeout: () => {},
    wait: async () => {},
  });
  micButtonOf(root).click();
  await drain();
  micButtonOf(root).click();
  await drain();
  assert.equal(resultAreaOf(root).hidden, false, 'the take did not show its result before dispose');
  const copyButton = resultAreaOf(root).children[1];
  copyButton.click();
  await drain();
  assert.deepEqual(copied, [RESULT_TEXT], 'the copy button did not copy before dispose');
  card.dispose();
  await drain();
  const resultHiddenAfterDispose = resultAreaOf(root).hidden;
  micButtonOf(root).click();
  await drain();
  assert.equal(capture.calls.start, 1, 'a tap on the mic button after dispose started a new take');
  assert.equal(resultAreaOf(root).hidden, resultHiddenAfterDispose, 'a tap on the mic button after dispose changed the card');
  copyButton.click();
  await drain();
  assert.deepEqual(copied, [RESULT_TEXT], 'a tap on the copy button after dispose called copy again');
});

test('dispose removes the click listeners of the mic button and the copy button', () => {
  const capture = fakeCapture();
  const net = fakeNet({ uploads: [queued()], polls: [done()] });
  const root = fakeElement('root');
  const card = mountMic(root, {
    getToken: () => TOKEN,
    copy: async () => {},
    capture,
    net,
    isSecureContext: true,
    setTimeout: () => 1,
    clearTimeout: () => {},
    wait: async () => {},
  });
  const micButton = micButtonOf(root);
  const copyButton = resultAreaOf(root).children[1];
  assert.equal(micButton.listenerCount('click'), 1, 'the mic button did not have one click listener before dispose');
  assert.equal(copyButton.listenerCount('click'), 1, 'the copy button did not have one click listener before dispose');
  card.dispose();
  assert.equal(micButton.listenerCount('click'), 0, 'dispose left a click listener on the mic button');
  assert.equal(copyButton.listenerCount('click'), 0, 'dispose left a click listener on the copy button');
});

test('the shared fake element removes a listener it is given', async () => {
  const element = sharedFakeElement('button');
  let removedCalls = 0;
  let keptCalls = 0;
  const removed = () => { removedCalls += 1; };
  element.addEventListener('click', removed);
  element.addEventListener('click', () => { keptCalls += 1; });
  element.removeEventListener('click', removed);
  await element.click();
  assert.equal(removedCalls, 0, 'a listener removed from the shared fake element ran on a click');
  assert.equal(keptCalls, 1, 'the shared fake element did not call the listener it kept');
});
