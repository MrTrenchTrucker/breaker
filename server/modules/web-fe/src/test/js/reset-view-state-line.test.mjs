import test from 'node:test';
import assert from 'node:assert/strict';
import { mountReset } from '../../main/resources/web/js/reset-view.js';

// The busy sentence is the app's line for a reset in flight: the status line holds it until the answer comes back.

const HOSTILE_FREE = 'Invalid username or reset code';
const BUSY = 'Completing the reset. This takes a few seconds.';

// A plain element: textContent records every write, a field carries a value, a submit button fires its form.
function fakeElement(tag) {
  const element = {
    tag,
    children: [],
    listeners: [],
    writes: [],
    labels: {},
    text: '',
    value: '',
    disabled: false,
    hidden: false,
    required: true,
    type: '',
    parent: null,
  };
  Object.defineProperty(element, 'textContent', {
    enumerable: true,
    get() { return element.text; },
    set(next) {
      element.writes.push(next);
      element.text = next;
    },
  });
  element.appendChild = (child) => { child.parent = element; element.children.push(child); return child; };
  element.removeChild = (child) => {
    const index = element.children.indexOf(child);
    if (index >= 0) element.children.splice(index, 1);
    return child;
  };
  element.setAttribute = (name, value) => { element.labels[name] = value; };
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  element.click = () => {
    for (const listener of element.listeners) {
      if (listener.type === 'click') listener.fn();
    }
    if (element.tag === 'button' && element.type === 'submit' && element.parent !== null) {
      for (const listener of element.parent.listeners) {
        if (listener.type === 'submit') listener.fn({ preventDefault: () => {} });
      }
    }
  };
  return element;
}

globalThis.document = { createElement: fakeElement };

async function flush() {
  for (let i = 0; i < 30; i += 1) await Promise.resolve();
}

test('control: a refused run writes its sentence into the status line', async () => {
  const root = fakeElement('root');
  const view = mountReset(root, { reset: async () => ({ ok: false, code: 'refused', message: HOSTILE_FREE }) });
  view.submit.click();
  await flush();
  assert.equal(view.message.textContent, HOSTILE_FREE);
});

test('a run in flight writes the busy sentence into the status line until the answer comes back', async () => {
  let release;
  const pending = new Promise((resolve) => { release = resolve; });
  const root = fakeElement('root');
  const view = mountReset(root, { reset: () => pending });
  view.submit.click();
  await flush();
  assert.equal(view.message.textContent, BUSY, 'the status line does not show the busy sentence while the run is held');
  release({ ok: false, code: 'refused', message: HOSTILE_FREE });
  await flush();
  assert.equal(view.message.textContent, HOSTILE_FREE, 'the answer replaces the busy sentence');
});
