// The Cancel control of the home microphone: a real button with a label, hidden until a
// take runs, that calls its handler once per click and sends nothing. The control is built
// on a fake document, so the test runs without a browser. The label is passed in by the
// caller; the test uses the app's own word for the control, and holds no words of its own.

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createCancelButton } from '../../main/resources/web/js/mic-cancel.js';
import { MIC_SHAPES, MARK_OUTLINE } from '../../main/resources/web/js/mic-shapes.js';

const LABEL = 'Cancel';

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

// A plain element with the parts of the DOM the control uses. Every attribute write is
// recorded, so a test can see exactly what the control carries.
function fakeElement(tag) {
  const element = {
    tagName: tag.toUpperCase(),
    className: '',
    type: '',
    hidden: false,
    src: '',
    alt: '',
    children: [],
    listeners: [],
    attributes: {},
  };
  element.setAttribute = (name, value) => {
    element.attributes[name] = String(value);
    if (name === 'class') element.className = String(value);
  };
  element.getAttribute = (name) => (Object.hasOwn(element.attributes, name) ? element.attributes[name] : null);
  element.hasAttribute = (name) => Object.hasOwn(element.attributes, name);
  element.appendChild = (child) => { element.children.push(child); return child; };
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  element.click = () => {
    for (const listener of element.listeners) {
      if (listener.type === 'click') listener.fn();
    }
  };
  return element;
}

const fakeDoc = { createElement: (tag) => fakeElement(tag), createElementNS: (ns, tag) => fakeElement(tag) };

// Runs one body with a spy in place of fetch, and puts the real fetch back afterwards.
async function withFetchSpy(body) {
  const realFetch = globalThis.fetch;
  const spy = { calls: 0 };
  globalThis.fetch = () => { spy.calls += 1; return Promise.resolve({ ok: true }); };
  try {
    await body(spy);
  } finally {
    globalThis.fetch = realFetch;
  }
}

test('the cancel control is a real BUTTON with type button, its class and data-mic cancel', () => {
  const button = createCancelButton(fakeDoc, () => {}, LABEL);
  assert.equal(button.tagName, 'BUTTON', 'mic-cancel: the control must be a real button element');
  assert.equal(button.type, 'button', 'mic-cancel: the control must have type button, so it never submits a form');
  assert.equal(button.className, 'cb-mic-cancel', 'mic-cancel: the control class is cb-mic-cancel');
  assert.equal(button.getAttribute('data-mic'), 'cancel', 'mic-cancel: the control carries data-mic cancel');
});

test('the control carries the label it is given as its aria-label', () => {
  const button = createCancelButton(fakeDoc, () => {}, LABEL);
  assert.equal(button.getAttribute('aria-label'), 'Cancel', 'mic-cancel: aria-label must be the label the caller passed');
  const other = createCancelButton(fakeDoc, () => {}, 'Annuler');
  assert.equal(other.getAttribute('aria-label'), 'Annuler', 'mic-cancel: aria-label must follow the label passed, not a word of its own');
});

test('the control is hidden by default', () => {
  const button = createCancelButton(fakeDoc, () => {}, LABEL);
  assert.equal(button.hidden, true, 'mic-cancel: the control must start hidden until a take runs');
});

test('the control contains one svg mark with no src, aria-hidden true, focusable false and the cb-mic-mark class', () => {
  const button = createCancelButton(fakeDoc, () => {}, LABEL);
  assert.equal(button.children.length, 1, 'mic-cancel: the control must hold exactly one child');
  const mark = button.children[0];
  assert.equal(mark.tagName, 'SVG', 'mic-cancel: the child must be an svg, not an img');
  assert.equal(mark.getAttribute('src'), null, 'mic-cancel: the mark carries no src, its shape is the picture data');
  assert.equal(mark.getAttribute('aria-hidden'), 'true', 'mic-cancel: the mark is decorative, so it is hidden from assistive technology');
  assert.equal(mark.getAttribute('focusable'), 'false', 'mic-cancel: the mark cannot take focus');
  assert.equal(mark.className, 'cb-mic-mark', 'mic-cancel: the mark carries the cb-mic-mark class');
  assert.equal(mark.children[0].children[0].getAttribute('d'), MIC_SHAPES.cancel.paths[0], 'mic-cancel: the mark path is the cancel picture data');
  assert.equal(mark.children[0].children[0].getAttribute('d'), 'M710 371.93L586.93 495L710 618.07L635.07 693L512 569.93L388.93 693L314 618.07L437.07 495L314 371.93L388.93 297L512 420.07L635.07 297Z', 'mic-cancel: the mark path data is pinned as this literal, so a change in the picture module alone is caught');
});

test('one click calls onCancel exactly once, with no arguments', () => {
  const calls = [];
  const button = createCancelButton(fakeDoc, (...args) => { calls.push(args); }, LABEL);
  button.click();
  assert.equal(calls.length, 1, 'mic-cancel: one click must call onCancel once');
  assert.equal(calls[0].length, 0, 'mic-cancel: onCancel is called with no arguments');
});

test('two clicks call onCancel twice, one per click', () => {
  let count = 0;
  const button = createCancelButton(fakeDoc, () => { count += 1; }, LABEL);
  button.click();
  button.click();
  assert.equal(count, 2, 'mic-cancel: each click must reach onCancel once, no more and no less');
});

test('keyboard reaches the control as a native click: no tabindex, no key listeners', () => {
  const button = createCancelButton(fakeDoc, () => {}, LABEL);
  assert.equal(button.hasAttribute('tabindex'), false, 'mic-cancel: a real button needs no tabindex hack');
  const types = button.listeners.map((listener) => listener.type);
  assert.deepEqual(types, ['click'], 'mic-cancel: the only listener is click, so Enter and Space act through the native button click');
});

test('a click sends no request: fetch is never called', async () => {
  await withFetchSpy(async (spy) => {
    let count = 0;
    const button = createCancelButton(fakeDoc, () => { count += 1; }, LABEL);
    button.click();
    assert.equal(count, 1, 'mic-cancel: the click reaches onCancel');
    assert.equal(spy.calls, 0, 'mic-cancel: the cancel control must not call fetch');
  });
});

test('the control writes no inline style attribute', () => {
  const button = createCancelButton(fakeDoc, () => {}, LABEL);
  assert.equal(button.hasAttribute('style'), false, 'mic-cancel: no inline style, CSP stays style-src self');
  assert.equal(button.children[0].hasAttribute('style'), false, 'mic-cancel: the mark carries no inline style either');
});

test('the cancel control is not drawn on a background of its own colour: its fill differs from the button background', () => {
  const background = declared('.cb-mic-cancel', 'background');
  const fill = declared('.cb-mic-cancel .cb-mic-mark path', 'fill');
  assert.ok(background !== null && fill !== null, 'mic-cancel: the button background and the cross fill must both be in the style sheet');
  assert.notEqual(fill, background, 'mic-cancel: the cross fill is the button background token, so the cross cannot be seen on its button');
});

test('the cancel button has background none and border 0, and no other background or border value', () => {
  assert.deepEqual(declaredAll('.cb-mic-cancel', 'background'), ['none'], 'mic-cancel: every background rule of the control must be none');
  assert.deepEqual(declaredAll('.cb-mic-cancel', 'border'), ['0'], 'mic-cancel: every border rule of the control must be 0');
  for (const prop of ['background-color', 'background-image', 'border-color', 'border-width', 'border-style', 'border-top', 'border-right', 'border-bottom', 'border-left']) {
    assert.deepEqual(declaredAll('.cb-mic-cancel', prop), [], `mic-cancel: the control must not declare ${prop}`);
  }
  for (const { prop, value } of controlDeclarations('.cb-mic-cancel')) {
    if (prop === 'border-radius') continue;
    if (prop === 'background') assert.equal(value, 'none', 'mic-cancel: a background rule of the control, its :hover and [hidden] rules included, must be none');
    else if (prop === 'border') assert.equal(value, '0', 'mic-cancel: a border rule of the control, its :hover and [hidden] rules included, must be 0');
    else assert.ok(!prop.startsWith('background-') && !prop.startsWith('border-'), `mic-cancel: the control must not declare ${prop} in any of its rules`);
  }
});

test('the cancel cross is outlined in the ring trim token', () => {
  assert.equal(declared('.cb-mic-cancel .cb-mic-mark path', 'stroke'), 'var(--mic-art-ring)', 'mic-cancel: the cross outline is not var(--mic-art-ring)');
});

// The trim is 22 units: 22 / 1024 of the view box, the app's trim ratio, scaled to this mark's 1024-unit
// view box as 22 / 1024 x 1024 = 22. The values are app literals, and the test checks that the shapes module's MARK_OUTLINE equals them.
test('the cancel cross path carries the outline width, the miter join and the miter limit', () => {
  assert.deepEqual({ ...MARK_OUTLINE }, { width: 22, join: 'miter', miterLimit: 10 }, 'mic-cancel: the outline constant differs from the app values');
  const button = createCancelButton(fakeDoc, () => {}, LABEL);
  const path = button.children[0].children[0].children[0];
  assert.equal(path.getAttribute('stroke-width'), '22', 'mic-cancel: the cross path stroke width is not the outline width');
  assert.equal(path.getAttribute('stroke-linejoin'), 'miter', 'mic-cancel: the cross path join is not miter');
  assert.equal(path.getAttribute('stroke-miterlimit'), '10', 'mic-cancel: the cross path miter limit is not 10');
});
