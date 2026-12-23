import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';

// File facts for the look of the Devices page, as the app's Devices screen draws it: each row shows the name in the
// text colour, the last seen line and the this-device mark in the muted colour; the empty and state lines are muted
// body text; the sign-out-all confirm block sits on the surface fill with the page padding. The page rules live in
// css/devices-look.css, which index.html links right after css/controls.css. Every colour and distance in that sheet
// is a token. The rules are read from the sheet, so a removed rule turns a named test red.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');
const LOOK = 'css/devices-look.css';
const LOOK_TEXT = existsSync(new URL(LOOK, WEB)) ? read(LOOK) : '';

// The rules of a sheet: each selector of a rule with its declarations. Comments are removed first.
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

// The declarations of every rule that lists exactly this selector, joined as one text.
function bodyOf(selector) {
  return rulesOf(LOOK_TEXT)
    .filter((rule) => rule.selectors.includes(selector))
    .map((rule) => rule.body)
    .join('\n');
}

test('index.html links css/devices-look.css once, after css/controls.css', () => {
  assert.ok(LOOK_TEXT.length > 0, 'css/devices-look.css: the sheet exists and is not empty');
  const lines = read('index.html').split('\n');
  const at = lines.indexOf('<link rel="stylesheet" href="css/controls.css">');
  const look = lines.indexOf('<link rel="stylesheet" href="css/devices-look.css">');
  assert.ok(at >= 0, 'index.html: links css/controls.css');
  assert.ok(look > at, 'index.html: links css/devices-look.css after css/controls.css');
  assert.equal(lines.filter((line) => line === '<link rel="stylesheet" href="css/devices-look.css">').length, 1,
    'index.html: links css/devices-look.css more than once');
});

test('css/devices-look.css paints with tokens only: no colour literal, no important flag', () => {
  assert.ok(LOOK_TEXT.length > 0, 'css/devices-look.css: the sheet exists and is not empty');
  assert.equal(/#[0-9a-fA-F]{3,8}\b/.test(LOOK_TEXT), false, 'css/devices-look.css: holds a hex colour literal');
  assert.equal(/\b(rgba?|hsla?)\(/.test(LOOK_TEXT), false, 'css/devices-look.css: holds an rgb or hsl colour literal');
  assert.equal(/!important/.test(LOOK_TEXT), false, 'css/devices-look.css: holds an !important flag');
  for (const rule of rulesOf(LOOK_TEXT)) {
    for (const declaration of rule.body.split(';')) {
      if (/^\s*(color|background|background-color)\s*:/.test(declaration)) {
        assert.match(declaration, /var\(--color-/,
          'css/devices-look.css: a colour declaration does not read a colour token: ' + declaration.trim());
      }
    }
  }
});

test('the device row name is drawn in the text colour', () => {
  assert.match(bodyOf('.devices > div > div > span'), /color:\s*var\(--color-text\)/,
    'css/devices-look.css: the row name span sets color: var(--color-text)');
});

test('the last seen line of a row is drawn in the muted text colour', () => {
  assert.match(bodyOf('.devices > div > div > span[title]'), /color:\s*var\(--color-text-muted\)/,
    'css/devices-look.css: the last seen span sets color: var(--color-text-muted)');
});

test('the this-device mark of a row is drawn in the muted text colour', () => {
  assert.match(bodyOf('.devices > div > div > .current'), /color:\s*var\(--color-text-muted\)/,
    'css/devices-look.css: the current marker sets color: var(--color-text-muted)');
});

test('the empty and state line under the list is muted body text', () => {
  assert.match(bodyOf('.devices > div:nth-child(2)'), /color:\s*var\(--color-text-muted\)/,
    'css/devices-look.css: the message line sets color: var(--color-text-muted)');
});

test('the sign-out-all confirm block sits on the surface fill with the large page padding', () => {
  const block = bodyOf('.devices > .actions');
  assert.match(block, /background:\s*var\(--color-surface\)/,
    'css/devices-look.css: the confirm block sets background: var(--color-surface)');
  assert.match(block, /padding:\s*var\(--space-l\)/,
    'css/devices-look.css: the confirm block sets padding: var(--space-l)');
});

test('the rename editor sits under its row with the small spacing', () => {
  assert.match(bodyOf('.devices > div > div > .actions'), /margin-top:\s*var\(--space-s\)/,
    'css/devices-look.css: the rename editor sets margin-top: var(--space-s)');
});
