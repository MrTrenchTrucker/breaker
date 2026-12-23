import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';

// The users section of the admin page takes the look of the app's Settings rows: the dropdown is a field, the rows
// stack with the row gap, the confirm block sits on the surface fill, the one-time code is set in the mono face, and
// the focus ring shows on the dropdown. The look is one sheet, css/admin-users-look.css, and every value in it is a
// token from css/tokens.css. The view's DOM is not changed by this look, so its structure tests stay as they are.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const SHEET = 'css/admin-users-look.css';

const sheetText = () => (existsSync(new URL(SHEET, WEB)) ? readFileSync(new URL(SHEET, WEB), 'utf8') : '');

// The rules of a sheet: each selector with its declarations. Comments are removed first.
function rulesOf(css) {
  const flat = css.replace(/\/\*[\s\S]*?\*\//g, '');
  const rules = [];
  for (const chunk of flat.split('}')) {
    const brace = chunk.lastIndexOf('{');
    if (brace < 0) continue;
    rules.push({
      selectors: chunk.slice(0, brace).split(',').map((selector) => selector.trim()),
      body: chunk.slice(brace + 1),
    });
  }
  return rules;
}

// The value of one property in the first rule whose selector list names this selector, or undefined.
function valueOf(rules, selector, property) {
  const rule = rules.find((candidate) => candidate.selectors.includes(selector));
  if (!rule) return undefined;
  const declaration = rule.body.split(';').map((text) => text.trim()).find((text) => text.startsWith(property + ':'));
  return declaration === undefined ? undefined : declaration.slice(property.length + 1).trim();
}

test('the users section has its own look sheet', () => {
  assert.equal(existsSync(new URL(SHEET, WEB)), true, 'css/admin-users-look.css: the users look sheet is missing');
});

test('the users rows stack in a column with the row gap from the tokens', () => {
  const rules = rulesOf(sheetText());
  assert.equal(valueOf(rules, '.admin-users', 'display'), 'flex', 'css/admin-users-look.css: .admin-users is a flex row stack');
  assert.equal(valueOf(rules, '.admin-users', 'flex-direction'), 'column', 'css/admin-users-look.css: .admin-users stacks its rows in a column');
  assert.equal(valueOf(rules, '.admin-users', 'gap'), 'var(--space-m)', 'css/admin-users-look.css: .admin-users gap is var(--space-m)');
});

test('the dropdown is drawn as a field: accent outline, surface fill, site radius and touch height', () => {
  const rules = rulesOf(sheetText());
  assert.equal(valueOf(rules, '.admin-users > select', 'border'), 'var(--stroke) solid var(--color-accent)', 'css/admin-users-look.css: the dropdown border is the accent outline');
  assert.equal(valueOf(rules, '.admin-users > select', 'background'), 'var(--color-surface)', 'css/admin-users-look.css: the dropdown fill is the surface token');
  assert.equal(valueOf(rules, '.admin-users > select', 'border-radius'), 'var(--radius)', 'css/admin-users-look.css: the dropdown rounds with the site radius');
  assert.equal(valueOf(rules, '.admin-users > select', 'min-height'), 'var(--touch-target-min)', 'css/admin-users-look.css: the dropdown height is the touch target');
});

test('the dropdown shows a focus ring when it takes the keyboard', () => {
  const rules = rulesOf(sheetText());
  assert.equal(valueOf(rules, '.admin-users > select:focus-visible', 'outline'), '3px solid var(--color-accent)', 'css/admin-users-look.css: the dropdown focus ring is 3px in the accent token');
});

test('the confirm row sits on the surface fill with the app padding', () => {
  const rules = rulesOf(sheetText());
  assert.equal(valueOf(rules, '.admin-users > .actions', 'background'), 'var(--color-surface)', 'css/admin-users-look.css: the confirm row fill is the surface token');
  assert.equal(valueOf(rules, '.admin-users > .actions', 'padding'), 'var(--space-l)', 'css/admin-users-look.css: the confirm row pads with var(--space-l)');
});

test('the one-time code is set in the mono face and the own-name line keeps the muted colour', () => {
  const rules = rulesOf(sheetText());
  assert.equal(valueOf(rules, '.admin-users > div > span', 'font-family'), 'var(--font-mono)', 'css/admin-users-look.css: the code text is set in var(--font-mono)');
  assert.equal(valueOf(rules, '.admin-users > .note', 'color'), 'var(--color-text-muted)', 'css/admin-users-look.css: the note line is the muted text token');
});

test('the sheet exists and has no colour literal and no important flag', () => {
  const css = sheetText();
  assert.ok(css.length > 0, 'css/admin-users-look.css: the sheet is empty or missing');
  assert.doesNotMatch(css, /#[0-9A-Fa-f]{3,8}\b|rgba?\(|hsla?\(/, 'css/admin-users-look.css: a colour literal is in the sheet');
  assert.doesNotMatch(css, /!important/, 'css/admin-users-look.css: an !important flag is in the sheet');
});
