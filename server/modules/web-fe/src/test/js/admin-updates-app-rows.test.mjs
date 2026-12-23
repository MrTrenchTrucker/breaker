import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { mountAdminUpdates } from '../../main/resources/web/js/admin-updates-view.js';
import { UPDATES_TEXTS } from '../../main/resources/web/js/admin-updates.js';

// The app-updates card draws the look of the app's Settings rows: a caps section title, a status line, a release
// notes row with its label at the left and its value at the right, and a trim separator above each row. The classes
// come from the view, and the rules come from css/admin-updates-look.css, which every value there reads from a token.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');
const SHEET = 'css/admin-updates-look.css';
const SHEET_EXISTS = existsSync(new URL(SHEET, WEB));
const SHEET_CSS = SHEET_EXISTS ? read(SHEET) : '';

globalThis.document = {
  createElement(tag) {
    return fakeElement(tag);
  },
};

function fakeElement(tag) {
  const element = {
    tag,
    children: [],
    listeners: [],
    text: '',
    className: '',
    disabled: false,
  };
  Object.defineProperty(element, 'textContent', {
    enumerable: true,
    get() { return element.text; },
    set(next) {
      element.text = next;
      element.children = []; // Setting the text clears the children, as the browser does.
    },
  });
  element.appendChild = (child) => { element.children.push(child); return child; };
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  element.click = () => {
    for (const listener of element.listeners) {
      if (listener.type === 'click') listener.fn();
    }
  };
  return element;
}

function netOf(body) {
  return {
    getLatest: async () => ({ status: 200, body }),
  };
}

async function flush() {
  for (let i = 0; i < 30; i += 1) await Promise.resolve();
}

function mount(net = netOf({ version: '1.2.3', version_code: 42, notes: 'Bug fixes and improvements' })) {
  const root = fakeElement('root');
  const view = mountAdminUpdates(root, { net });
  return { root, view };
}

// The rules of a sheet: each selector of a rule with its declarations. Comments are removed first.
function rulesOf(css) {
  const flat = flatCss(css);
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

function flatCss(css) {
  return css.replace(/\/\*[\s\S]*?\*\//g, '');
}

// The value of one declaration of a rule, or undefined.
function declOf(rule, property) {
  const found = rule.body.split(';').map((text) => text.trim()).find((text) => text.startsWith(property + ':'));
  return found === undefined ? undefined : found.slice(property.length + 1).trim();
}

function ruleFor(selector) {
  return rulesOf(SHEET_CSS).find((rule) => rule.selectors.includes(selector));
}

test('the app-updates heading carries the section title class', async () => {
  const { root } = mount();
  await flush();
  assert.equal(root.children[0].className, 'admin-section-title', 'the heading has the class admin-section-title');
  assert.equal(root.children[0].textContent, UPDATES_TEXTS.heading);
});

test('the message area carries the status class', async () => {
  const { root } = mount();
  await flush();
  assert.equal(root.children[2].className, 'admin-status', 'the message element has the class admin-status');
});

test('the release notes row has its label and its notes in the row classes', async () => {
  const { root } = mount();
  await flush();
  root.children[1].click();
  await flush();
  const notesRow = root.children[2].children[1];
  assert.ok(notesRow, 'the notes row is drawn');
  assert.equal(notesRow.className, 'admin-row admin-row-notes', 'the notes row has the classes admin-row and admin-row-notes');
  assert.equal(notesRow.children[0].className, 'admin-row-label', 'the label has the class admin-row-label');
  assert.equal(notesRow.children[1].className, 'admin-notes', 'the notes block has the class admin-notes');
});

test('the page links the updates look sheet after the controls sheet', () => {
  const html = read('index.html');
  const controls = html.indexOf('href="css/controls.css"');
  const look = html.indexOf('href="' + SHEET + '"');
  assert.ok(look >= 0, 'index.html: links css/admin-updates-look.css');
  assert.ok(look > controls, 'index.html: links css/admin-updates-look.css after css/controls.css');
});

test('the updates look sheet exists and sets no literal colour and no literal length', () => {
  assert.equal(SHEET_EXISTS, true, 'css/admin-updates-look.css exists');
  const flat = flatCss(SHEET_CSS);
  assert.doesNotMatch(flat, /#[0-9a-fA-F]{3,8}\b/, 'css: a hex colour literal is set');
  assert.doesNotMatch(flat, /\b(?:rgba?|hsla?)\(/, 'css: a functional colour literal is set');
  assert.doesNotMatch(flat, /\b\d+(?:\.\d+)?(?:px|rem|em|vh|vw)\b/, 'css: a literal length is set');
});

test('the section title rule is caps, muted and in the display face, all from tokens', () => {
  const rule = ruleFor('.admin-section-title');
  assert.ok(rule, 'css: a rule for .admin-section-title');
  assert.equal(declOf(rule, 'text-transform'), 'uppercase', 'css: .admin-section-title is uppercase');
  assert.equal(declOf(rule, 'color'), 'var(--color-text-muted)', 'css: .admin-section-title is muted');
  assert.equal(declOf(rule, 'font-family'), 'var(--font-display)', 'css: .admin-section-title is in the display face');
});

test('the row rule lays the label and the value across one line with a trim separator', () => {
  const rule = ruleFor('.admin-row');
  assert.ok(rule, 'css: a rule for .admin-row');
  assert.equal(declOf(rule, 'display'), 'flex', 'css: .admin-row is a flex row');
  assert.equal(declOf(rule, 'justify-content'), 'space-between', 'css: .admin-row puts the label left and the value right');
  assert.equal(declOf(rule, 'border-top'), 'thin solid var(--color-trim)', 'css: .admin-row has a trim separator above it');
});

test('the status line and the notes block take their faces and colours from tokens', () => {
  const status = ruleFor('.admin-status');
  assert.ok(status, 'css: a rule for .admin-status');
  assert.equal(declOf(status, 'color'), 'var(--color-text-muted)', 'css: .admin-status is muted');
  const notes = ruleFor('.admin-notes');
  assert.ok(notes, 'css: a rule for .admin-notes');
  assert.equal(declOf(notes, 'font-family'), 'var(--font-mono)', 'css: .admin-notes is in the mono face');
  assert.equal(declOf(notes, 'white-space'), 'pre-wrap', 'css: .admin-notes keeps its line breaks');
});

test('the view sets no inline style on any element', () => {
  const source = readFileSync(new URL('../../main/resources/web/js/admin-updates-view.js', import.meta.url), 'utf8');
  assert.equal(source.includes('.style'), false, 'admin-updates-view.js sets no element style');
  assert.equal(source.includes('style='), false, 'admin-updates-view.js writes no style attribute');
});
