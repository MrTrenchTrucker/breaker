import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { mountAdminTokens } from '../../main/resources/web/js/admin-tokens-view.js';

// The look of the agent-token view in the app's Settings style: rows with a label on the left and a value on the
// right, fields with a screen-reader name, a polite status line, the one-time panel, the confirm block on the surface
// fill, and a look sheet that gives every class of the view its colour and spacing from the tokens.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const VIEW_SOURCE = readFileSync(new URL('js/admin-tokens-view.js', WEB), 'utf8');
const SHEET = 'css/admin-tokens-look.css';

// A plain element: properties are plain, children are kept in order, and a click runs the click listeners.
function fakeElement(tag) {
  const element = {
    tag,
    children: [],
    listeners: [],
    text: '',
    value: '',
    disabled: false,
    hidden: false,
    type: '',
    className: '',
    ariaLabel: '',
    ariaLive: '',
  };
  Object.defineProperty(element, 'textContent', {
    enumerable: true,
    get() { return element.text; },
    set(next) { element.text = next; },
  });
  Object.defineProperty(element, 'firstChild', {
    get() { return element.children[0] ?? null; },
  });
  element.appendChild = (child) => { element.children.push(child); return child; };
  element.removeChild = (child) => {
    const index = element.children.indexOf(child);
    if (index >= 0) element.children.splice(index, 1);
    return child;
  };
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  return element;
}

globalThis.document = { createElement: (tag) => fakeElement(tag) };

// The list read never settles, so the mount does not write rows of its own over the test rows.
function mount() {
  const root = fakeElement('root');
  const net = {
    listTokens: () => new Promise(() => {}),
    createToken: async () => ({ status: 400, body: null }),
    revokeToken: async () => ({ status: 204, body: null }),
  };
  const { render } = mountAdminTokens(root, {
    getToken: () => 'tok',
    onSignedOut() {},
    net,
    format: (value) => String(value),
  });
  return { root, render };
}

// The view builds its root children in a set order: list, message, secret panel, four form controls, the create
// button, and the revoke confirm last.
const listOf = (root) => root.children[0];
const messageOf = (root) => root.children[1];
const secretPanelOf = (root) => root.children[2];
const formControlsOf = (root) => root.children.slice(3, 7).map((row) => row.children[1]);
const confirmOf = (root) => root.children[8];

const SAMPLE = [{ id: 'a1', name: 'ci', owner_username: 'alice', scope: 'transcribe', expires_text: 'never' }];

test('the token rows take the app row class, the name cell takes the name class and the meta cells the meta class', () => {
  const { root, render } = mount();
  render.showTokens(SAMPLE);
  const row = listOf(root).children[0];
  assert.equal(row.className, 'admin-tokens-row', 'the row has the app row class');
  assert.equal(row.children[0].className, 'admin-tokens-name', 'the name cell has the name class');
  for (const cell of row.children.slice(1, 4)) {
    assert.equal(cell.className, 'admin-tokens-meta', 'owner, scope and expiry cells have the meta class');
  }
});

test('the create fields take the field class and each carries a screen-reader name', () => {
  const { root } = mount();
  for (const field of formControlsOf(root)) {
    assert.match(field.className, /(^|\s)admin-tokens-field(\s|$)/, 'a create field has the field class');
    assert.equal(typeof field.ariaLabel === 'string' && field.ariaLabel.trim() !== '', true, 'a create field has a screen-reader name');
  }
});

test('the status line is a polite live region with its look class', () => {
  const { root } = mount();
  assert.equal(messageOf(root).className, 'admin-tokens-message', 'the status line has the message class');
  assert.equal(messageOf(root).ariaLive, 'polite', 'the status line announces its text politely');
});

test('the one-time panel and the revoke confirm take their look classes', () => {
  const { root } = mount();
  const panel = secretPanelOf(root);
  assert.equal(panel.className, 'admin-tokens-secret', 'the one-time panel has the secret class');
  assert.equal(panel.children[0].className, 'admin-tokens-secret-label', 'the panel label has its class');
  assert.equal(panel.children[1].className, 'admin-tokens-secret-value', 'the token value has its class');
  const confirm = confirmOf(root);
  assert.equal(confirm.className, 'actions', 'the confirm keeps exactly the shared actions class');
  assert.equal(confirm.children[0].className, 'admin-tokens-confirm-text', 'the confirm question has its class');
});

test('the look sheet exists and gives every admin-tokens class the view sets a rule', () => {
  assert.ok(existsSync(new URL(SHEET, WEB)), 'css/admin-tokens-look.css is missing');
  const flat = readFileSync(new URL(SHEET, WEB), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
  const names = new Set();
  for (const match of VIEW_SOURCE.matchAll(/className = '([^']*)'/g)) {
    for (const name of match[1].split(' ')) if (name.startsWith('admin-tokens-')) names.add(name);
  }
  assert.ok(names.size >= 8, 'the scan reads the view classes: ' + [...names].join(' '));
  for (const name of names) {
    assert.ok(new RegExp('\\.' + name + '(?![\\w-])').test(flat), `css/admin-tokens-look.css has no rule for .${name}`);
  }
});

test('the look sheet holds no colour literal and sets the confirm on the surface fill with the large pad', () => {
  assert.ok(existsSync(new URL(SHEET, WEB)), 'css/admin-tokens-look.css is missing');
  const flat = readFileSync(new URL(SHEET, WEB), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
  assert.doesNotMatch(flat, /#[0-9A-Fa-f]{3,8}\b|rgba?\(|hsla?\(/, 'css/admin-tokens-look.css holds a colour literal');
  const RULE = '.actions:has(> .admin-tokens-confirm-text) {';
  const start = flat.indexOf(RULE);
  assert.notEqual(start, -1, 'css/admin-tokens-look.css has no rule that starts with the confirm selector');
  const block = flat.slice(start, flat.indexOf('}', start) + 1);
  assert.match(block, /background:\s*var\(--color-surface\)/, 'the confirm block sets the surface fill from its token');
  assert.match(block, /padding:\s*var\(--space-l\)/, 'the confirm block pads with the large space token');
});
