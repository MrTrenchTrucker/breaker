// The microphone card tests for the refusal sentence and the visibility of the Cancel
// control. The Cancel control is in reach while a take is starting, recording or being
// sent, and it is out of reach on the idle, result, error and refusal looks. A pressed
// Cancel during the send drops the take: the card returns to idle and nothing is polled.
// A refused take shows its one refusal sentence and a tap after it starts a new take.
// The card is driven on a fake DOM with a fake capture, a fake net, a fake timer and a
// fake wait, so the whole card runs without a browser and without waiting in real time.
// Every path is relative to this test file, as the assembled tree keeps the directories
// at their original places.

import test from 'node:test';
import assert from 'node:assert/strict';
import { mountMic } from '../../main/resources/web/js/mic-view.js';
import { SENTENCES } from '../../main/resources/web/js/mic-flow.js';

const TOKEN = '***';
const JOB_ID = 'job-78';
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

// Lets the flow's promise chain run to its end. Every wait and every answer in the flow
// is a fake, so the whole chain is microtasks and a macrotask turn drains it.
async function drain() {
  for (let turn = 0; turn < 4; turn += 1) {
    await new Promise((resolve) => { globalThis.setImmediate(resolve); });
  }
}

// One card with its own fakes. The token is read on every call.
function mount(options = {}) {
  const capture = options.capture ?? fakeCapture();
  const net = options.net ?? fakeNet({ uploads: [queued()], polls: [done()] });
  const root = fakeElement('root');
  root.page = { results: [], sentences: [] };
  mountMic(root, {
    getToken: options.getToken ?? (() => TOKEN),
    onResult: (text) => { root.page.results.push(text); },
    onSentence: (text) => { root.page.sentences.push(text); },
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
// the send control and the status line.
function micButtonOf(root) { return root.children[0]; }
function cancelButtonOf(root) { return root.children[1]; }
// What the card hands to its page: the texts of finished takes, and the sentence that stands on the page last.
function resultsOf(root) { return root.page.results; }
function sentenceOf(root) { return root.page.sentences.at(-1); }
// The live status line carries the state words; the button holds the art and the meter.
function statusLineOf(root) { return root.children[3]; }

test('the Cancel control stays in reach while the take is sent, and pressing it returns the card to idle with no poll', async () => {
  const net = fakeNet({ uploads: [queued()], polls: [done()], held: true });
  const { root } = mount({ net });
  micButtonOf(root).click();
  await drain();
  micButtonOf(root).click();
  await drain();
  // The state word is read from the live status line; the button holds the art and the meter.
  assert.equal(statusLineOf(root).textContent, 'Sending');
  assert.equal(cancelButtonOf(root).hidden, false, 'the Cancel control is hidden while the take is being sent');
  cancelButtonOf(root).click();
  await drain();
  // The state word is read from the live status line; the button holds the art and the meter.
  assert.equal(statusLineOf(root).textContent, 'Tap to talk', 'Cancel during the send did not return the card to idle');
  assert.equal(cancelButtonOf(root).hidden, true, 'the Cancel control stayed in reach on the idle look');
  net.releaseUpload();
  await drain();
  assert.deepEqual(net.calls, ['upload'], 'a dropped take reached the poll after the upload answered');
  assert.deepEqual(resultsOf(root), [], 'a dropped take showed its result');
});

test('a refused take shows the one refusal sentence with Cancel out of reach, and a tap after it starts a new take', async () => {
  const capture = fakeCapture([{ reason: 'refused' }]);
  const { root } = mount({ capture });
  micButtonOf(root).click();
  await drain();
  assert.equal(sentenceOf(root), SENTENCES.refused, 'the card did not show the refused sentence');
  assert.equal(cancelButtonOf(root).hidden, true, 'the Cancel control is in reach on the refusal look');
  micButtonOf(root).click();
  await drain();
  assert.equal(capture.calls.start, 2, 'a tap after a refusal did not start a new take');
  // The state word is read from the live status line; the button holds the art and the meter.
  assert.equal(statusLineOf(root).textContent, 'Recording');
  assert.equal(sentenceOf(root), '', 'the refusal sentence stayed on the page while recording');
});

test('the Cancel control is out of reach on the result look', async () => {
  const { root } = mount();
  micButtonOf(root).click();
  await drain();
  micButtonOf(root).click();
  await drain();
  assert.deepEqual(resultsOf(root), [RESULT_TEXT], 'the take did not show its result');
  assert.equal(cancelButtonOf(root).hidden, true, 'the Cancel control is in reach on the result look');
});
