// The Home mic card: the button holds the art and the gain-bar meter, the level
// lights the bars on each frame, the X and check controls stay hidden until a take
// is recording, X sends nothing and check sends once, and aria-pressed follows the take.
// The card runs on a fake DOM, a fake capture, a fake net and a fake frame queue.

import test from 'node:test';
import assert from 'node:assert/strict';
import { mountMic } from '../../main/resources/web/js/mic-view.js';

function fakeElement(tag) {
  const element = {
    tag,
    children: [],
    listeners: [],
    attributes: {},
    text: '',
    className: '',
    hidden: false,
    disabled: false,
  };
  Object.defineProperty(element, 'textContent', {
    enumerable: true,
    get() { return element.text; },
    set(next) { element.text = String(next); },
  });
  element.setAttribute = (name, value) => {
    element.attributes[name] = String(value);
    if (name === 'class') element.className = String(value);
  };
  element.getAttribute = (name) => (Object.hasOwn(element.attributes, name) ? element.attributes[name] : null);
  element.appendChild = (child) => { element.children.push(child); return child; };
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  element.focus = () => {};
  element.click = () => {
    for (const listener of element.listeners) {
      if (listener.type === 'click') listener.fn();
    }
  };
  return element;
}

// The page's style sheet gives six segments; the view reads the count from it.
globalThis.document = {
  documentElement: {},
  createElement: (tag) => fakeElement(tag),
  createElementNS: (ns, tag) => fakeElement(tag),
};
globalThis.getComputedStyle = () => ({
  getPropertyValue: (name) => (name === '--mic-meter-segments' ? '6' : ''),
});

function fakeCapture(state) {
  return {
    start: async () => null,
    stop: () => Int16Array.of(100, -100, 300),
    level: () => state.level,
  };
}

function fakeNet(calls) {
  return {
    upload: async () => { calls.push('upload'); return Object.freeze({ outcome: 'FAILED' }); },
  };
}

function setup() {
  const state = { level: 0 };
  const frames = [];
  const uploads = [];
  const root = fakeElement('div');
  const view = mountMic(root, {
    capture: fakeCapture(state),
    net: fakeNet(uploads),
    getToken: () => 'token',
    isSecureContext: true,
    setTimeout: () => 1,
    clearTimeout: () => {},
    wait: async () => {},
    requestAnimationFrame: (fn) => { frames.push(fn); return frames.length; },
    cancelAnimationFrame: () => {},
  });
  const runFrame = () => { const fn = frames.shift(); if (fn) fn(); };
  const settle = async () => { for (let i = 0; i < 12; i += 1) await new Promise((r) => setImmediate(r)); };
  return { state, root, view, uploads, runFrame, settle, frames };
}

const micOf = (root) => root.children[0];
const cancelOf = (root) => root.children[1];
const sendOf = (root) => root.children[2];
const statusOf = (root) => root.children[3];
const artOf = (root) => micOf(root).children.find((c) => c.className === 'cb-mic-art');
const barsOf = (root) => artOf(root).children.find((c) => c.className === 'cb-mic-meter').children;
const glowOf = (root) => artOf(root).children.find((c) => c.className === 'cb-mic-glow');
const litCountOf = (root) => barsOf(root).filter((bar) => bar.attributes['data-lit'] === 'true').length;

test('the button holds the art, and the art holds a window of six bars, all lit while no take runs', () => {
  const { root } = setup();
  const mic = micOf(root);
  assert.equal(mic.attributes['data-mic'], 'talk');
  assert.equal(mic.attributes['aria-label'], 'Tap to talk');
  const art = mic.children.find((c) => c.className === 'cb-mic-art');
  assert.equal(art.tag, 'svg');
  assert.equal(art.attributes['aria-hidden'], 'true');
  assert.equal(art.attributes.focusable, 'false');
  assert.equal(mic.children.filter((c) => c.tag === 'img').length, 0);
  assert.equal(mic.children.length, 1, 'the bars stand outside the picture');
  assert.equal(barsOf(root).length, 6);
  for (const bar of barsOf(root)) {
    assert.equal(bar.className, 'cb-mic-seg');
    assert.equal(bar.attributes['data-lit'], 'true');
  }
});

test('the lit bars follow the take level on each frame: 0, half, full', async () => {
  const { state, root, runFrame, settle } = setup();
  micOf(root).click();
  await settle();
  assert.equal(micOf(root).attributes['aria-pressed'], 'true');
  state.level = 0;
  runFrame();
  assert.equal(litCountOf(root), 0);
  state.level = 0.5;
  runFrame();
  assert.equal(litCountOf(root), 3);
  state.level = 1;
  runFrame();
  assert.equal(litCountOf(root), 6);
});

test('X and check are hidden until recording and carry their labels', async () => {
  const { root, settle } = setup();
  assert.equal(cancelOf(root).hidden, true);
  assert.equal(sendOf(root).hidden, true);
  assert.equal(cancelOf(root).attributes['aria-label'], 'Cancel');
  assert.equal(sendOf(root).attributes['aria-label'], 'Done');
  micOf(root).click();
  await settle();
  assert.equal(sendOf(root).hidden, false);
  assert.equal(statusOf(root).textContent, 'Recording');
  assert.equal(statusOf(root).attributes['aria-live'], 'polite');
});

test('X drops the take and sends nothing', async () => {
  const { root, uploads, settle } = setup();
  micOf(root).click();
  await settle();
  cancelOf(root).click();
  await settle();
  assert.equal(uploads.length, 0);
  assert.equal(micOf(root).attributes['aria-pressed'], 'false');
});

test('check sends the take once', async () => {
  const { root, uploads, settle } = setup();
  micOf(root).click();
  await settle();
  sendOf(root).click();
  await settle();
  assert.equal(uploads.length, 1);
});

test('the window goes dark when the take starts and is all lit again while it is sent and after it', async () => {
  const { root, view, settle } = setup();
  assert.equal(litCountOf(root), 6);
  micOf(root).click();
  await settle();
  assert.equal(litCountOf(root), 0, 'a silent take shows lit bars');
  view.setState('sending');
  assert.equal(litCountOf(root), 6, 'the bars of the take stay while it is sent');
  view.setState('result');
  assert.equal(litCountOf(root), 6);
});

test('the button names its state for the style sheet: idle, starting, recording, sending', async () => {
  const { root, view, settle } = setup();
  const look = () => micOf(root).attributes['data-state'];
  assert.equal(look(), 'idle');
  micOf(root).click();
  assert.equal(look(), 'starting');
  await settle();
  assert.equal(look(), 'recording');
  view.setState('sending');
  assert.equal(look(), 'sending');
  view.setState('error');
  assert.equal(look(), 'idle');
});

test('the glow follows the smoothed level of the take and is at full strength when no take runs', async () => {
  const { state, root, frames, settle } = setup();
  const strength = () => Number(glowOf(root).attributes.opacity);
  assert.equal(strength(), 1);
  micOf(root).click();
  await settle();
  assert.equal(strength(), 0.6, 'a silent take does not dim the glow to the app floor');
  state.level = 1;
  let at = 1000;
  frames.shift()(at);
  // One step of the app is 1/15 s: the level climbs by 0.35 of the gap, so the glow is 0.6 + 0.4 * 0.35.
  at += 1000 / 15;
  const before = strength();
  frames.shift()(at);
  assert.ok(strength() > before, 'the glow does not rise with the level');
  for (let i = 0; i < 60; i += 1) { at += 1000 / 15; frames.shift()(at); }
  assert.equal(strength(), 1);
  state.level = 0;
  at += 1000 / 15;
  frames.shift()(at);
  assert.ok(strength() > 0.9 && strength() < 1, 'the glow drops at once and not gently');
  cancelOf(root).click();
  await settle();
  assert.equal(strength(), 1);
});

test('a take with no words hands the page the sentence of the app, and a cancelled take clears it', async () => {
  const sentences = [];
  const results = [];
  const root = fakeElement('div');
  const view = mountMic(root, { onSentence: (t) => { sentences.push(t); }, onResult: (t) => { results.push(t); } });
  assert.deepEqual(sentences, [''], 'a fresh card does not clear the sentence of the page');
  for (const empty of ['', '  \n']) {
    view.setState('result', { result: { text: empty } });
    assert.equal(sentences.at(-1), 'Nothing was heard.');
    view.setState('idle', {});
    assert.equal(sentences.at(-1), '');
  }
  view.setState('result', { result: {} });
  assert.equal(sentences.at(-1), 'Nothing was heard.');
  assert.deepEqual(results, []);
  view.setState('result', { result: { text: 'words' } });
  assert.equal(sentences.at(-1), '');
  assert.deepEqual(results, ['words']);
});
