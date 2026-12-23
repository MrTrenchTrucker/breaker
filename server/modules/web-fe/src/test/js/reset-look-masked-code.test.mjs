import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';

// The complete-reset form on the site takes its look from css/reset-look.css. The status line takes the
// muted text token, the colour the app draws its state line in. The sheet is linked once on the page,
// after css/controls.css, and every colour it names is a token from css/tokens.css.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const SHEET = new URL('css/reset-look.css', WEB);
const PAGE = new URL('index.html', WEB);

test('the status line takes the muted text token, as the app state line does', () => {
  assert.equal(existsSync(SHEET), true, 'css/reset-look.css is missing');
  const css = readFileSync(SHEET, 'utf8');
  assert.match(css, /#reset-root > \[role="status"\]\s*\{[^}]*color:\s*var\(--color-text-muted\);[^}]*\}/);
});

test('the page links css/reset-look.css exactly once, after css/controls.css', () => {
  const html = readFileSync(PAGE, 'utf8');
  const look = html.indexOf('href="css/reset-look.css"');
  const controls = html.indexOf('href="css/controls.css"');
  assert.notEqual(look, -1, 'css/reset-look.css is not linked');
  assert.equal(html.split('href="css/reset-look.css"').length - 1, 1, 'css/reset-look.css is not linked exactly once');
  assert.ok(controls !== -1, 'css/controls.css is not linked');
  assert.ok(look > controls, 'css/reset-look.css comes before css/controls.css');
});

test('the sheet names no colour literal: every colour is a var() token', () => {
  assert.equal(existsSync(SHEET), true, 'css/reset-look.css is missing');
  const css = readFileSync(SHEET, 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
  assert.doesNotMatch(css, /#[0-9a-fA-F]{3,8}\b/, 'a hex colour literal is in css/reset-look.css');
  assert.doesNotMatch(css, /\b(?:rgba?|hsla?)\(/, 'a functional colour literal is in css/reset-look.css');
});
