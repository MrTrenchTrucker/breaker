// The microphone card on the real transcription net. A take is started and stopped through the
// card's own button. The net talks to a fake fetch that answers the upload and the poll the way the
// transcription service answers them, and the job result text must reach the result area of the card
// and the dictation hook. The capture and the wait are fakes, so no browser and no real wait is needed.
// Every path is relative to this test file.

import test from 'node:test';
import assert from 'node:assert/strict';
import { mountMic } from '../../main/resources/web/js/mic-view.js';

const TOKEN = 'tok-review-more';
const BASE_URL = 'https://example.test';
const JOB_ID = 'job-review-more';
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
  element.appendChild = (child) => { element.children.push(child); return child; };
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  element.click = () => {
    for (const listener of element.listeners) {
      if (listener.type === 'click') listener.fn();
    }
  };
  return element;
}

// A capture that starts at once and answers a short take on stop.
function fakeCapture() {
  const calls = { start: 0, stop: 0 };
  return {
    calls,
    async start() {
      calls.start += 1;
      return null;
    },
    stop() {
      calls.stop += 1;
      return Int16Array.of(100, -100, 300);
    },
  };
}

// The transcription service on fetch: the upload answers 202 with a job id, and the poll
// answers the done body, which carries the job result under its own key.
function fakeFetch(calls) {
  return async (url, init) => {
    calls.push(init.method);
    if (init.method === 'POST') {
      return {
        status: 202,
        headers: { get: () => null },
        text: async () => JSON.stringify({ job_id: JOB_ID }),
      };
    }
    return {
      status: 200,
      headers: { get: () => null },
      text: async () => JSON.stringify({ status: 'done', result: { text: RESULT_TEXT, segments: [], language: 'en' } }),
    };
  };
}

const flush = () => new Promise((resolve) => setImmediate(resolve));

async function drain() {
  for (let i = 0; i < 10; i += 1) await flush();
}

test('a take on the real net shows the job result text in the card result area and the dictation hook', async () => {
  const methods = [];
  const dictation = [];
  const root = fakeElement('div');
  const capture = fakeCapture();
  mountMic(root, {
    getToken: () => TOKEN,
    baseUrl: BASE_URL,
    fetchFn: fakeFetch(methods),
    capture,
    isSecureContext: () => true,
    wait: async () => {},
    onResult: (text) => { dictation.push(text); },
  });
  const button = root.children[0];
  // The state word is read from the live status line, the sixth child of the card.
  const statusLine = root.children[5];
  const resultArea = root.children[2];
  const resultText = resultArea.children[0];
  button.click();
  await drain();
  // The state word is read from the live status line; the button holds the art and the meter.
  assert.equal(statusLine.textContent, 'Recording', 'the take did not start recording');
  button.click();
  await drain();
  assert.equal(capture.calls.stop, 1, 'the take did not stop exactly once');
  assert.deepEqual(methods, ['POST', 'GET'], 'the card did not upload the take and then poll the job');
  assert.equal(resultArea.hidden, false, 'the result area stayed hidden after the job finished');
  assert.equal(resultText.textContent, RESULT_TEXT, 'the result area did not show the job result text');
  assert.deepEqual(dictation, [RESULT_TEXT], 'the dictation hook did not receive the job result text');
  // The state word is read from the live status line; the button holds the art and the meter.
  assert.equal(statusLine.textContent, 'Tap to talk', 'the card did not return to idle after the result');
});
