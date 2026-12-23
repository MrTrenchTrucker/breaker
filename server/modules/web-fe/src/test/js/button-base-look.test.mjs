import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { mountReset } from '../../main/resources/web/js/reset-view.js';

// The base button look in the served controls sheet, and the look class of the reset form's submit.
// The sheet is read as text; the submit is built on a small document that records what the view sets.

const CONTROLS = readFileSync(new URL('../../main/resources/web/css/controls.css', import.meta.url), 'utf8');

// The declarations of the rule whose selector list is exactly the given selectors, as { property: value }, or null.
function declarationsOf(css, selectors) {
  const bare = css.replace(/\/\*[\s\S]*?\*\//g, '');
  const wanted = [...selectors].sort().join(',');
  for (const match of bare.matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
    const listed = match[1].split(',').map((text) => text.trim()).sort().join(',');
    if (listed !== wanted) continue;
    const declarations = {};
    for (const text of match[2].split(';')) {
      const colon = text.indexOf(':');
      if (colon < 0) continue;
      declarations[text.slice(0, colon).trim()] = text.slice(colon + 1).replace(/\s+/g, ' ').trim();
    }
    return declarations;
  }
  return null;
}

const BASE = ['button', '.button'];
const PRESSED = [
  'button:active:not(:disabled):not([aria-disabled="true"])',
  '.button:active:not(:disabled):not([aria-disabled="true"])',
];
const DISABLED = ['button:disabled', '.button:disabled', '[aria-disabled="true"]', '.toggle-unknown'];

function fakeElement(tag) {
  return {
    tag,
    className: '',
    id: '',
    htmlFor: '',
    textContent: '',
    value: '',
    type: '',
    disabled: false,
    hidden: false,
    children: [],
    setAttribute() {},
    addEventListener() {},
    appendChild(child) {
      this.children.push(child);
      return child;
    },
  };
}

globalThis.document = { createElement: fakeElement };

test('the base button is not drawn with the surface fill of the disabled look', () => {
  const base = declarationsOf(CONTROLS, BASE);
  assert.ok(base, 'controls.css: no rule for button and .button');
  assert.notEqual(base.background, 'var(--color-surface)', 'controls.css: the base button background is the disabled surface fill');
  assert.equal(base.background, 'var(--color-bg)', 'controls.css: the base button background is the page fill of the outlined look');
});

test('the base button label and outline use the accent colour, not the muted one', () => {
  const base = declarationsOf(CONTROLS, BASE);
  assert.ok(base, 'controls.css: no rule for button and .button');
  assert.equal(base.color, 'var(--color-accent)', 'controls.css: the base button label is not the accent colour');
  assert.ok(base['box-shadow'].includes('inset 0 0 0 var(--stroke) var(--color-accent)'), 'controls.css: the base button outline is not the accent colour');
  assert.ok(!base['box-shadow'].includes('--color-text-muted'), 'controls.css: the base button lip or outline is the muted colour');
});

test('the pressed base button keeps the accent outline', () => {
  const pressed = declarationsOf(CONTROLS, PRESSED);
  assert.ok(pressed, 'controls.css: no pressed rule for button and .button');
  assert.equal(pressed['box-shadow'], 'inset 0 0 0 var(--stroke) var(--color-accent)', 'controls.css: the pressed base button outline is not the accent colour');
});

test('the disabled look stays flat and muted, and differs from the base look', () => {
  const base = declarationsOf(CONTROLS, BASE);
  const disabled = declarationsOf(CONTROLS, DISABLED);
  assert.ok(base, 'controls.css: no rule for button and .button');
  assert.ok(disabled, 'controls.css: no disabled rule');
  assert.equal(disabled.background, 'var(--color-surface)', 'controls.css: the disabled fill changed');
  assert.equal(disabled.color, 'var(--color-text-muted)', 'controls.css: the disabled label changed');
  assert.notEqual(base.background, disabled.background, 'controls.css: the base and disabled fills match');
  assert.notEqual(base.color, disabled.color, 'controls.css: the base and disabled labels match');
  const baseAt = CONTROLS.search(/^button,\n\.button \{/m);
  const disabledAt = CONTROLS.search(/^button:disabled,/m);
  assert.ok(baseAt >= 0 && disabledAt > baseAt, 'controls.css: the disabled rule must come after the base rule');
});

test('the reset form submit carries the button and button-primary classes, as the setup submit does', () => {
  const submit = mountReset(fakeElement('div'), { reset: async () => ({ ok: false, message: 'no' }) }).submit;
  assert.equal(submit.className, 'button button-primary');
});
