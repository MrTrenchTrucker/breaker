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
const sendOf = (root) => root.children[4];
const statusOf = (root) => root.children[5];
const barsOf = (root) => micOf(root).children.find((c) => c.className === 'cb-mic-meter').children;
const litCountOf = (root) => barsOf(root).filter((bar) => bar.attributes['data-lit'] === 'true').length;

test('the button holds the art and a meter of six segments', () => {
  const { root } = setup();
  const mic = micOf(root);
  assert.equal(mic.attributes['data-mic'], 'talk');
  assert.equal(mic.attributes['aria-label'], 'Tap to talk');
  const art = mic.children.find((c) => c.className === 'cb-mic-art');
  assert.equal(art.tag, 'svg');
  assert.equal(art.attributes['aria-hidden'], 'true');
  assert.equal(art.attributes.focusable, 'false');
  assert.equal(mic.children.filter((c) => c.tag === 'img').length, 0);
  const meter = mic.children.find((c) => c.className === 'cb-mic-meter');
  assert.equal(meter.attributes['aria-hidden'], 'true');
  assert.equal(meter.children.length, 6);
  for (const bar of meter.children) {
    assert.equal(bar.className, 'cb-mic-seg');
    assert.equal(bar.attributes['data-lit'], 'false');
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
