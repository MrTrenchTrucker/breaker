import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { mountAdminStore } from '../../main/resources/web/js/admin-store-view.js';

// The store panel in the app's Settings look: a section root, a name row, a status line, a confirm block and a
// focus ring on the name field. The view is mounted into a minimal element, and the sheet and the page are read
// from the web root.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');
const SHEET = 'css/admin-store-look.css';

globalThis.document = {
  createElement(tag) {
    const element = { tag, children: [], className: '', listeners: [], textContent: '' };
    element.appendChild = (child) => { element.children.push(child); return child; };
    element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
    return element;
  },
};

const classesOf = (element) => element.className.split(' ').filter((name) => name !== '');

function mountRoot() {
  const root = document.createElement('div');
  mountAdminStore(root, {
    getToken: () => 'tok',
    onSignedOut() {},
    net: { clearStore: async () => ({ status: 200, body: { cleared: 0 } }) },
  });
  return root;
}

// The sheet text with its comments removed, so a comment cannot satisfy a rule.
function sheet() {
  return read(SHEET).replace(/\/\*[\s\S]*?\*\//g, '');
}

test('the store panel marks its root, its name row, its status line and its confirm row with the look classes', () => {
  const root = mountRoot();
  assert.ok(classesOf(root).includes('store-section'), 'the root has the store-section class');
  assert.ok(classesOf(root.children[0]).includes('store-row'), 'the name row has the store-row class');
  assert.ok(classesOf(root.children[2]).includes('store-status'), 'the status line has the store-status class');
  assert.ok(classesOf(root.children[3]).includes('actions'), 'the confirm row is an actions row');
});

test('the name field has the accessible name User name', () => {
  const root = mountRoot();
  const nameInput = root.children[0].children[1];
  assert.equal(nameInput.ariaLabel, 'User name', 'the name field has no accessible name');
});

test('index.html links css/admin-store-look.css right after css/controls.css', () => {
  const html = read('index.html');
  const controls = html.indexOf('<link rel="stylesheet" href="css/controls.css">');
  const look = html.indexOf('<link rel="stylesheet" href="css/admin-store-look.css">');
  assert.ok(controls >= 0, 'index.html: links css/controls.css');
  assert.equal(look, html.indexOf('\n', controls) + 1, 'index.html: css/admin-store-look.css is the line after css/controls.css');
});

test('css/admin-store-look.css draws the rows, the confirm block and the status line from the tokens', () => {
  assert.ok(existsSync(new URL(SHEET, WEB)), SHEET + ' is missing');
  const css = sheet();
  assert.match(css, /\.store-section\s*>\s*\.store-row\s*\{[^}]*border-bottom\s*:\s*1px solid var\(--color-trim\)/,
    SHEET + ': the store row rule draws a trim rule under each row');
  assert.match(css, /\.store-section\s*>\s*\.actions\s*\{[^}]*background\s*:\s*var\(--color-surface\)/,
    SHEET + ': the confirm block has the surface fill');
  assert.match(css, /\.store-status\s*\{[^}]*color\s*:\s*var\(--color-text-muted\)/,
    SHEET + ': the status line is muted text');
  for (const declaration of css.matchAll(/(?:^|[;{\s])(color|background|border[a-z-]*)\s*:\s*([^;}]*)/g)) {
    const value = declaration[2].trim();
    assert.ok(value === 'none' || value.includes('var(--'),
      SHEET + ': ' + declaration[1] + ' is not a token: ' + value);
  }
});

test('css/admin-store-look.css gives the name field a visible focus ring in the accent colour', () => {
  assert.ok(existsSync(new URL(SHEET, WEB)), SHEET + ' is missing');
  assert.match(sheet(), /\.store-row\s+input:focus-visible\s*\{[^}]*outline\s*:\s*3px solid var\(--color-accent\)/,
    SHEET + ': the name field has no focus ring');
});
