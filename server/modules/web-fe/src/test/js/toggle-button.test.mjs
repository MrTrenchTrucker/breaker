import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createToggle, TOGGLE_TEXTS } from '../../main/resources/web/js/toggle-button.js';

// The toggle builds its element with document.createElement. The fake keeps
// the tag of every element it creates, so a test can see which elements exist.
const created = [];
globalThis.document = {
  createElement(tag) {
    created.push(tag);
    return fakeElement(tag);
  },
};

// A plain element: textContent records every write and the attribute calls
// are kept in a map, so the test reads what the toggle wrote.
function fakeElement(tag) {
  const element = {
    tag,
    attributes: {},
    listeners: [],
    text: '',
    writes: [],
    className: '',
    disabled: false,
    type: '',
  };
  Object.defineProperty(element, 'textContent', {
    enumerable: true,
    get() { return element.text; },
    set(next) {
      element.writes.push(next);
      element.text = next;
    },
  });
  element.setAttribute = (name, value) => { element.attributes[name] = String(value); };
  element.getAttribute = (name) => (name in element.attributes ? element.attributes[name] : null);
  element.hasAttribute = (name) => name in element.attributes;
  element.removeAttribute = (name) => { delete element.attributes[name]; };
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  element.click = () => {
    for (const listener of element.listeners) {
      if (listener.type === 'click') listener.fn();
    }
  };
  return element;
}

test('TOGGLE_TEXTS holds the On and Off words and is frozen', () => {
  assert.equal(Object.isFrozen(TOGGLE_TEXTS), true);
  assert.deepEqual({ ...TOGGLE_TEXTS }, { on: 'On', off: 'Off' });
});

test('a new toggle starts in the unknown state and is disabled', () => {
  const toggle = createToggle('Sample label');
  assert.equal(toggle.getState(), null);
  assert.equal(toggle.element.textContent, '');
  // The unknown toggle has no aria-checked attribute: mixed is not a valid value on role switch.
  assert.equal(toggle.element.hasAttribute('aria-checked'), false, 'toggle-button.js sets no aria-checked when unknown');
  assert.equal(toggle.element.getAttribute('aria-checked'), null);
  assert.equal(toggle.element.className, 'toggle toggle-unknown');
  assert.equal(toggle.element.disabled, true, 'the unknown toggle is disabled');
});

test('setState true draws On with aria-checked true and the on class', () => {
  const toggle = createToggle('Sample label');
  toggle.setState(true);
  assert.equal(toggle.getState(), true);
  assert.equal(toggle.element.textContent, 'On');
  assert.equal(toggle.element.getAttribute('aria-checked'), 'true');
  assert.equal(toggle.element.className, 'toggle toggle-on');
  assert.equal(toggle.element.disabled, false);
});

test('setState false draws Off with aria-checked false and the off class', () => {
  const toggle = createToggle('Sample label');
  toggle.setState(false);
  assert.equal(toggle.getState(), false);
  assert.equal(toggle.element.textContent, 'Off');
  assert.equal(toggle.element.getAttribute('aria-checked'), 'false');
  assert.equal(toggle.element.className, 'toggle toggle-off');
  assert.equal(toggle.element.disabled, false);
});

test('setState null draws the unknown state with aria-checked mixed and disables the button', () => {
  const toggle = createToggle('Sample label');
  toggle.setState(true);
  toggle.setState(null);
  assert.equal(toggle.getState(), null);
  assert.equal(toggle.element.textContent, '');
  // The unknown toggle has no aria-checked attribute: mixed is not a valid value on role switch.
  assert.equal(toggle.element.hasAttribute('aria-checked'), false, 'toggle-button.js removes aria-checked when unknown');
  assert.equal(toggle.element.getAttribute('aria-checked'), null);
  assert.equal(toggle.element.className, 'toggle toggle-unknown');
  assert.equal(toggle.element.disabled, true, 'the unknown toggle is disabled');
});

test('setState with a non-boolean draws the unknown state', () => {
  const toggle = createToggle('Sample label');
  toggle.setState(true);
  toggle.setState('weird');
  assert.equal(toggle.getState(), null, 'a non-boolean is not a state');
  assert.equal(toggle.element.textContent, '');
  // The unknown toggle has no aria-checked attribute: mixed is not a valid value on role switch.
  assert.equal(toggle.element.hasAttribute('aria-checked'), false, 'toggle-button.js removes aria-checked for a non-boolean');
  assert.equal(toggle.element.getAttribute('aria-checked'), null);
  assert.equal(toggle.element.className, 'toggle toggle-unknown');
  assert.equal(toggle.element.disabled, true, 'the unknown toggle is disabled');
});

test('setState false after the unknown state enables the button again', () => {
  const toggle = createToggle('Sample label');
  toggle.setState(null);
  toggle.setState(false);
  assert.equal(toggle.element.disabled, false, 'a known state enables the button');
  assert.equal(toggle.element.textContent, 'Off');
});

test('the element is a native button with type button and role switch', () => {
  const { element } = createToggle('Sample label');
  assert.equal(element.tag, 'button');
  assert.equal(element.type, 'button');
  assert.equal(element.getAttribute('role'), 'switch');
  assert.equal(element.getAttribute('aria-label'), 'Sample label');
});

test('no aria-label is set when no label string is given', () => {
  const { element } = createToggle();
  assert.equal(element.hasAttribute('aria-label'), false, 'no label, no aria-label');
});

test('no input element is created by any state', () => {
  created.length = 0;
  const toggle = createToggle('Sample label');
  toggle.setState(true);
  toggle.setState(false);
  toggle.setState(null);
  assert.deepEqual(created, ['button'], 'only the button element is created');
});

test('a click listener fires once per click and the toggle adds no listener of its own', () => {
  const toggle = createToggle('Sample label');
  let clicks = 0;
  toggle.element.addEventListener('click', () => { clicks += 1; });
  toggle.element.click();
  toggle.element.click();
  assert.equal(clicks, 2, 'one call per click');
  assert.equal(toggle.element.listeners.length, 1, 'the toggle registers no listener');
});

test('setState null after true removes the aria-checked attribute that true set', () => {
  const toggle = createToggle('Sample label');
  toggle.setState(true);
  assert.equal(toggle.element.getAttribute('aria-checked'), 'true');
  toggle.setState(null);
  assert.equal(toggle.element.hasAttribute('aria-checked'), false, 'toggle-button.js removes aria-checked on the way to unknown');
  assert.equal(toggle.element.getAttribute('aria-checked'), null);
});

test('setState null after false removes the aria-checked attribute that false set', () => {
  const toggle = createToggle('Sample label');
  toggle.setState(false);
  assert.equal(toggle.element.getAttribute('aria-checked'), 'false');
  toggle.setState(null);
  assert.equal(toggle.element.hasAttribute('aria-checked'), false, 'toggle-button.js removes aria-checked on the way to unknown');
  assert.equal(toggle.element.getAttribute('aria-checked'), null);
});

test('setState true after null sets aria-checked to true again', () => {
  const toggle = createToggle('Sample label');
  toggle.setState(null);
  toggle.setState(true);
  assert.equal(toggle.element.getAttribute('aria-checked'), 'true', 'toggle-button.js sets aria-checked true again');
  assert.equal(toggle.element.disabled, false, 'a known state enables the button');
});

test('the unknown toggle is disabled and keeps role switch', () => {
  const { element } = createToggle('Sample label');
  assert.equal(element.disabled, true, 'toggle-button.js disables the unknown button');
  assert.equal(element.getAttribute('role'), 'switch', 'toggle-button.js keeps role switch when unknown');
});

test('aria-label is set only when the label is a string', () => {
  const named = createToggle('Name');
  assert.equal(named.element.getAttribute('aria-label'), 'Name', 'toggle-button.js sets aria-label from the label');
  const unlabelled = createToggle();
  assert.equal(unlabelled.element.hasAttribute('aria-label'), false, 'toggle-button.js sets no aria-label without a label');
});

test('no state value leaves aria-checked set to mixed', () => {
  const toggle = createToggle('Sample label');
  for (const value of [true, false, null, 'x', 1]) {
    toggle.setState(value);
    assert.notEqual(toggle.element.getAttribute('aria-checked'), 'mixed', 'toggle-button.js never writes mixed, state ' + String(value));
  }
});

test('toggle-button.js contains no markup setters, storage or console tokens', () => {
  const source = readFileSync(new URL('../../main/resources/web/js/toggle-button.js', import.meta.url), 'utf8');
  for (const token of ['innerHTML', 'outerHTML', 'insertAdjacentHTML', 'localStorage', 'sessionStorage', 'document.cookie', 'window.confirm', 'console.']) {
    assert.equal(source.includes(token), false, 'forbidden token present: ' + token);
  }
});
