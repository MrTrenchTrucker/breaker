// The send control of the home mic card: a real button with the caller's label, one
// onSend per click, and no send from a control that is hidden or disabled. The control
// is built on a fake document with the parts it uses, so the test runs in node without a
// browser.

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createSendButton } from '../../main/resources/web/js/mic-send.js';
import { MIC_SHAPES, MARK_OUTLINE } from '../../main/resources/web/js/mic-shapes.js';

// The style sheet with its comments removed; declared() reads one property of the rules with one exact selector.
const CSS = readFileSync(new URL('../../main/resources/web/css/mic-look.css', import.meta.url), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
function declared(selector, prop) {
  let value = null;
  for (const [, selectorText, body] of CSS.matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
    if (selectorText.trim() !== selector) continue;
    for (const declaration of body.split(';')) {
      const at = declaration.indexOf(':');
      if (at > 0 && declaration.slice(0, at).trim() === prop) value = declaration.slice(at + 1).trim();
    }
  }
  return value;
}

// Every value of one property in every rule whose selector list names the selector exactly, in source order.
function declaredAll(selector, prop) {
  const values = [];
  for (const [, selectorText, body] of CSS.matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
    if (!selectorText.split(',').map((part) => part.trim()).includes(selector)) continue;
    for (const declaration of body.split(';')) {
      const at = declaration.indexOf(':');
      if (at > 0 && declaration.slice(0, at).trim() === prop) values.push(declaration.slice(at + 1).trim());
    }
  }
  return values;
}

// Every declaration in every rule that names the control alone, or names it with a pseudo-class or an
// attribute after it, as { prop, value } in source order.
function controlDeclarations(control) {
  const found = [];
  for (const [, selectorText, body] of CSS.matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
    const names = selectorText.split(',').map((part) => part.trim());
    const named = names.some((part) => part === control || part.startsWith(`${control}:`) || part.startsWith(`${control}[`));
    if (!named) continue;
    for (const declaration of body.split(';')) {
      const at = declaration.indexOf(':');
      if (at > 0) found.push({ prop: declaration.slice(0, at).trim(), value: declaration.slice(at + 1).trim() });
    }
  }
  return found;
}

function fakeElement(tag) {
  const element = {
    tag,
    children: [],
    listeners: [],
    attributes: {},
    className: '',
    type: '',
    hidden: false,
    disabled: false,
  };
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

const doc = { createElement: (tag) => fakeElement(tag), createElementNS: (ns, tag) => fakeElement(tag) };

test('the send control is a real button with the given label and starts hidden', () => {
  const button = createSendButton(doc, () => {}, 'Done');
  assert.equal(button.tag, 'button');
  assert.equal(button.type, 'button');
  assert.equal(button.className, 'cb-mic-send');
  assert.equal(button.getAttribute('data-mic'), 'send');
  assert.equal(button.getAttribute('aria-label'), 'Done');
  assert.equal(button.hidden, true, 'the send control is not hidden before a take is recording');
});

test('the send control contains one svg mark with no src, aria-hidden true, focusable false and the cb-mic-mark class', () => {
  const button = createSendButton(doc, () => {}, 'Done');
  assert.equal(button.children.length, 1, 'the send control does not hold exactly one mark');
  const mark = button.children[0];
  assert.equal(mark.tag, 'svg', 'the send mark is an svg, not an img');
  assert.equal(mark.getAttribute('src'), null, 'the send mark carries no src, its shape is the picture data');
  assert.equal(mark.getAttribute('aria-hidden'), 'true', 'the send mark is hidden from assistive technology');
  assert.equal(mark.getAttribute('focusable'), 'false', 'the send mark cannot take focus');
  assert.equal(mark.className, 'cb-mic-mark');
  assert.equal(mark.children[0].children[0].getAttribute('d'), MIC_SHAPES.send.paths[0], 'the send mark path is the send picture data');
  assert.equal(mark.children[0].children[0].getAttribute('d'), 'M314 518.5L459.86 664.35L710 385.69L643.1 325.65L456.36 533.79L377.53 454.96Z', 'mic-send: the mark path data is pinned as this literal, so a change in the picture module alone is caught');
});

test('one click on a visible send control calls onSend once', () => {
  let sent = 0;
  const button = createSendButton(doc, () => { sent += 1; }, 'Done');
  button.hidden = false;
  button.click();
  assert.equal(sent, 1, 'one click on a visible send control did not call onSend once');
});

test('a click on a hidden send control does nothing', () => {
  let sent = 0;
  const button = createSendButton(doc, () => { sent += 1; }, 'Done');
  button.click();
  assert.equal(sent, 0, 'a click on a hidden send control called onSend');
});

test('a click on a disabled send control does nothing', () => {
  let sent = 0;
  const button = createSendButton(doc, () => { sent += 1; }, 'Done');
  button.hidden = false;
  button.disabled = true;
  button.click();
  assert.equal(sent, 0, 'a click on a disabled send control called onSend');
});

test('the send check is not drawn on a background of its own colour: its fill differs from the button background', () => {
  const background = declared('.cb-mic-send', 'background');
  const fill = declared('.cb-mic-send .cb-mic-mark path', 'fill');
  assert.ok(background !== null && fill !== null, 'mic-send: the button background and the check fill must both be in the style sheet');
  assert.notEqual(fill, background, 'mic-send: the check fill is the button background token, so the check cannot be seen on its button');
});

test('the send button has background none and border 0, and no other background or border value', () => {
  assert.deepEqual(declaredAll('.cb-mic-send', 'background'), ['none'], 'mic-send: every background rule of the control must be none');
  assert.deepEqual(declaredAll('.cb-mic-send', 'border'), ['0'], 'mic-send: every border rule of the control must be 0');
  for (const prop of ['background-color', 'background-image', 'border-color', 'border-width', 'border-style', 'border-top', 'border-right', 'border-bottom', 'border-left']) {
    assert.deepEqual(declaredAll('.cb-mic-send', prop), [], `mic-send: the control must not declare ${prop}`);
  }
  for (const { prop, value } of controlDeclarations('.cb-mic-send')) {
    if (prop === 'border-radius') continue;
    if (prop === 'background') assert.equal(value, 'none', 'mic-send: a background rule of the control, its :hover and [hidden] rules included, must be none');
    else if (prop === 'border') assert.equal(value, '0', 'mic-send: a border rule of the control, its :hover and [hidden] rules included, must be 0');
    else assert.ok(!prop.startsWith('background-') && !prop.startsWith('border-'), `mic-send: the control must not declare ${prop} in any of its rules`);
  }
});

test('the send check is outlined in the ring trim token', () => {
  assert.equal(declared('.cb-mic-send .cb-mic-mark path', 'stroke'), 'var(--mic-art-ring)', 'mic-send: the check outline is not var(--mic-art-ring)');
});

// The trim is 22 units: 22 / 1024 of the view box, the app's trim ratio, scaled to this mark's 1024-unit
// view box as 22 / 1024 x 1024 = 22. The values are app literals, and the test checks that the shapes module's MARK_OUTLINE equals them.
test('the send check path carries the outline width, the miter join and the miter limit', () => {
  assert.deepEqual({ ...MARK_OUTLINE }, { width: 22, join: 'miter', miterLimit: 10 }, 'mic-send: the outline constant differs from the app values');
  const button = createSendButton(doc, () => {}, 'Done');
  const path = button.children[0].children[0].children[0];
  assert.equal(path.getAttribute('stroke-width'), '22', 'mic-send: the check path stroke width is not the outline width');
  assert.equal(path.getAttribute('stroke-linejoin'), 'miter', 'mic-send: the check path join is not miter');
  assert.equal(path.getAttribute('stroke-miterlimit'), '10', 'mic-send: the check path miter limit is not 10');
});
