import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

// The complete-reset sheet names no mask and no margin of its own. A dot mask on the reset code box hides the
// code from the person typing it, while assistive technology reads the value, so the code is shown as
// typed text. The app draws its submit control and its state line in one box with no spacing of their own.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const SHEET = new URL('css/reset-look.css', WEB);

function sheet() {
  return readFileSync(SHEET, 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
}

test('the reset code box is shown as typed text: no text-security mask on #reset-code', () => {
  assert.doesNotMatch(sheet(), /-webkit-text-security\s*:/, 'a text-security mask is set in css/reset-look.css');
});

test('the button row and the status line take no margin of their own', () => {
  assert.doesNotMatch(sheet(), /\bmargin(?:-top|-bottom)?\s*:/, 'a margin rule is set in css/reset-look.css');
});
