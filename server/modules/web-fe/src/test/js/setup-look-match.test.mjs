import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { pageSheets } from './page-sheets.mjs';

// The setup page takes the look of the app's first-run page: a title, the explanatory line under it, and the column
// of fields and buttons below. The wrappers sit on the markup of the setup section, and the look is
// in css/setup-look.css, which the page takes in once, after css/controls.css.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');

const HTML = read('index.html');
const SHEETS = pageSheets(read);
const CONTROLS_LINK = '<link rel="stylesheet" href="css/controls.css">';

// The text of one section of the page, from its opening tag to its closing tag.
function sectionOf(html, id) {
  const open = html.indexOf(`<section id="${id}"`);
  if (open < 0) return '';
  const close = html.indexOf('</section>', open);
  return html.slice(open, close < 0 ? html.length : close);
}

const SETUP = sectionOf(HTML, 'view-setup');

test('setup-look-match: the title and the explanatory line open the setup section, in that order', () => {
  assert.match(SETUP, /^<section id="view-setup" class="view" hidden>\n<h1>Set up the admin account<\/h1>\n<p class="note">The first account on a new server becomes its admin\./);
  assert.match(SETUP, /<div id="register-root" class="register"><\/div>/);
});

test('setup-look-match: setup-look.css is linked exactly once, after controls.css', () => {
  assert.equal(SHEETS.filter((path) => path === 'css/setup-look.css').length, 1);
  assert.ok(HTML.indexOf(CONTROLS_LINK) >= 0, 'controls.css link is missing');
  assert.ok(SHEETS.indexOf('css/setup-look.css') > SHEETS.indexOf('css/controls.css'), 'setup-look.css is not after controls.css');
});

test('setup-look-match: setup-look.css draws the title, the lines and the button column with tokens', () => {
  const css = existsSync(new URL('css/setup-look.css', WEB)) ? read('css/setup-look.css') : '';
  assert.match(css, /#view-setup > h1 \{[^}]*margin: 0 0 var\(--space-s\)/);
  assert.match(css, /#view-setup > \.note \{[^}]*margin: 0 0 var\(--space-m\)/);
  assert.match(css, /#view-setup \.register \{[^}]*display: flex/);
  assert.match(css, /#view-setup \.register \{[^}]*gap: var\(--space-s\)/);
  assert.doesNotMatch(css, /#[0-9a-fA-F]{3,8}\b/, 'a hex colour literal is in setup-look.css');
});

// The sheet text and the body of one rule in it, by its selector.
function sheet() {
  return existsSync(new URL('css/setup-look.css', WEB)) ? read('css/setup-look.css') : '';
}

function ruleOf(css, selector) {
  const escaped = selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const m = css.match(new RegExp(`${escaped} \\{([^}]*)\\}`));
  return m ? m[1] : null;
}

test('setup-look-match: the setup title turns off the site capitals and letter-spacing', () => {
  const block = ruleOf(sheet(), '#view-setup > h1');
  assert.ok(block !== null, 'no rule for the setup title');
  assert.match(block, /text-transform: none;/);
  assert.match(block, /letter-spacing: normal;/);
});

test('setup-look-match: the setup title takes its face from the site sheet, not from a repeat', () => {
  const block = ruleOf(sheet(), '#view-setup > h1');
  assert.ok(block !== null, 'no rule for the setup title');
  assert.doesNotMatch(block, /font-family:/);
});

test('setup-look-match: the setup line takes its colour from the site sheet, not from a repeat', () => {
  const block = ruleOf(sheet(), '#view-setup > .note');
  assert.ok(block !== null, 'no rule for the setup line');
  assert.doesNotMatch(block, /color:/);
});

test('setup-look-match: the sheet header cites the first-run page and not the sign-in face', () => {
  const css = sheet();
  const header = css.slice(0, css.indexOf('#view-setup'));
  assert.match(header, /first-run page/);
  assert.doesNotMatch(header, /sign-in/);
});
