import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';

// The look of the admin settings rows. The view sets the row and message classes, and css/admin-settings-look.css,
// linked after css/controls.css, defines them from the colour, space and radius tokens of css/tokens.css.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');
const LOOK = 'css/admin-settings-look.css';
const look = () => (existsSync(new URL(LOOK, WEB)) ? read(LOOK) : '');

test('the admin settings look sheet exists and is not empty', () => {
  assert.ok(look().length > 0, 'css/admin-settings-look.css: the sheet is missing or empty');
});

test('index.html links the admin settings look sheet after controls.css', () => {
  const html = read('index.html');
  const controls = html.indexOf('href="css/controls.css"');
  const sheet = html.indexOf('href="css/admin-settings-look.css"');
  assert.ok(sheet >= 0, 'index.html: links css/admin-settings-look.css');
  assert.ok(sheet > controls, 'index.html: links css/admin-settings-look.css after css/controls.css');
});

test('the settings view sets the row and message classes that the look sheet defines', () => {
  const view = read('js/admin-settings-view.js');
  assert.match(view, /box\.className = 'admin-settings-row';/,
    'js/admin-settings-view.js: each row box sets the admin-settings-row class');
  assert.match(view, /message\.className = 'admin-settings-message';/,
    'js/admin-settings-view.js: the message line sets the admin-settings-message class');
  assert.match(look(), /\.admin-settings-row\s*\{/, 'css/admin-settings-look.css: no rule for .admin-settings-row');
  assert.match(look(), /\.admin-settings-message\s*\{/, 'css/admin-settings-look.css: no rule for .admin-settings-message');
});

test('the row rule sits on the page background with a hairline under it, from the tokens', () => {
  const css = look();
  assert.match(css, /\.admin-settings-row\s*\{[^}]*background:\s*var\(--color-bg\)/,
    'css/admin-settings-look.css: .admin-settings-row sets background: var(--color-bg)');
  assert.match(css, /\.admin-settings-row\s*\{[^}]*border-bottom:\s*1px solid /,
    'css/admin-settings-look.css: .admin-settings-row draws a one pixel hairline under the row');
  assert.doesNotMatch(css, /#[0-9A-Fa-f]{3,8}\b|rgba?\(|hsla?\(/,
    'css/admin-settings-look.css: holds a colour literal, the colours must come from the tokens');
});

test('the switch inside a settings row has a visible focus ring from the accent token', () => {
  assert.match(look(), /\.admin-settings-row\s+\.toggle:focus-visible\s*\{[^}]*outline:\s*3px solid var\(--color-accent\)/,
    'css/admin-settings-look.css: no focus-visible outline on the row switch from var(--color-accent)');
});
