import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { mountSettings, SETTINGS_MESSAGES } from '../../main/resources/web/js/settings-view.js';
import { mountPasswordChange } from '../../main/resources/web/js/password-change-view.js';
import { fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';

// The app's Settings look, read from the classes and structure the web views set. The section title is the legend of
// the settings fieldset, in capitals and the muted text slot. The help lines are settings-help lines. The three theme
// buttons sit in one action row. The password change form has its fields, its status line and one action row. The look
// rules are in css/settings-look.css, which index.html links after css/controls.css, and every colour in that sheet is
// a token.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');
const LOOK_SHEET = 'css/settings-look.css';

function classNamesOf(element) {
  return element.className.split(' ').filter((name) => name !== '');
}

function withClassList(element) {
  const store = (names) => { element.className = [...new Set(names)].join(' '); };
  element.classList = {
    add(name) { store([...classNamesOf(element), name]); },
    remove(name) { store(classNamesOf(element).filter((item) => item !== name)); },
    contains(name) { return classNamesOf(element).includes(name); },
  };
  return element;
}

const doc = {
  ...fakeDocument(),
  createElement: (tag) => withClassList(fakeElement(tag)),
};
globalThis.document = doc;

const hasClass = (element, name) => classNamesOf(element).includes(name);
const elementsWith = (root, name) => walk(root).filter((element) => hasClass(element, name));

// The rules of a sheet with comments removed: each selector list with its declaration text.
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

test('settings look: the section title is the legend of the settings fieldset, with the settings-title class', () => {
  const root = fakeElement('section');
  mountSettings(root, { setTheme() {}, document: doc, initial: null });
  const fieldset = walk(root).find((element) => element.tag === 'fieldset');
  const legend = walk(root).find((element) => element.tag === 'legend');
  assert.ok(fieldset, 'the settings view holds a fieldset');
  assert.ok(hasClass(fieldset, 'settings-section'), 'the fieldset carries the settings-section class');
  assert.ok(legend, 'the fieldset has a legend');
  assert.equal(legend.textContent, SETTINGS_MESSAGES.appearance);
  assert.ok(hasClass(legend, 'settings-title'), 'the legend carries the settings-title class');
});

test('settings look: the three theme buttons sit in one action row', () => {
  const root = fakeElement('section');
  mountSettings(root, { setTheme() {}, document: doc, initial: null });
  const rows = elementsWith(root, 'actions');
  assert.equal(rows.length, 1, 'exactly one element carries the actions class');
  const buttons = walk(rows[0]).filter((element) => element.tag === 'button');
  assert.equal(buttons.length, 3, 'the action row holds System, Light and Dark');
  assert.ok(buttons.every((button) => hasClass(button, 'theme-btn')), 'each button in the row is a theme button');
});

test('settings look: the help line and the sign-out sentence are settings-help lines in that order', () => {
  const root = fakeElement('section');
  mountSettings(root, { setTheme() {}, document: doc, initial: null });
  const lines = elementsWith(root, 'settings-help');
  assert.deepEqual(lines.map((line) => line.textContent), [SETTINGS_MESSAGES.help, SETTINGS_MESSAGES.session]);
});

test('password change look: the form has the settings-form class and its submit sits in one action row', () => {
  const root = fakeElement('section');
  mountPasswordChange(root, { run: async () => 'changed', onDone() {} });
  const form = walk(root).find((element) => element.tag === 'form');
  assert.ok(form, 'the password change view holds a form');
  assert.ok(hasClass(form, 'settings-form'), 'the form carries the settings-form class');
  const rows = elementsWith(root, 'actions');
  assert.equal(rows.length, 1, 'exactly one element carries the actions class');
  assert.ok(walk(rows[0]).some((element) => element.tag === 'button'), 'the submit button sits in the action row');
});

test('password change look: the status line is a settings-help line', () => {
  const root = fakeElement('section');
  mountPasswordChange(root, { run: async () => 'changed', onDone() {} });
  const status = walk(root).find((element) => element.getAttribute('role') === 'status');
  assert.ok(status, 'the form has its status line');
  assert.ok(hasClass(status, 'settings-help'), 'the status line carries the settings-help class');
});

test('settings look: index.html links css/settings-look.css once, after css/controls.css', () => {
  const html = read('index.html');
  const look = html.indexOf('href="css/settings-look.css"');
  const controls = html.indexOf('href="css/controls.css"');
  assert.ok(look >= 0, 'index.html links css/settings-look.css');
  assert.equal(html.split('css/settings-look.css').length - 1, 1, 'index.html links css/settings-look.css exactly once');
  assert.ok(look > controls, 'index.html links css/settings-look.css after css/controls.css');
});

test('settings-look.css: the section title is capitals in the muted token, the help lines are the muted token', () => {
  assert.ok(existsSync(new URL(LOOK_SHEET, WEB)), 'css/settings-look.css is missing');
  const rules = rulesOf(read(LOOK_SHEET));
  assert.equal(valueOf(rules, '.settings-title', 'text-transform'), 'uppercase', 'css/settings-look.css: .settings-title is set in capitals');
  assert.equal(valueOf(rules, '.settings-title', 'color'), 'var(--color-text-muted)', 'css/settings-look.css: .settings-title is the muted text token');
  assert.equal(valueOf(rules, '.settings-help', 'color'), 'var(--color-text-muted)', 'css/settings-look.css: .settings-help is the muted text token');
});

test('settings-look.css: the section headings of the settings page take the muted text token', () => {
  assert.ok(existsSync(new URL(LOOK_SHEET, WEB)), 'css/settings-look.css is missing');
  const rules = rulesOf(read(LOOK_SHEET));
  assert.equal(valueOf(rules, '.settings h3', 'color'), 'var(--color-text-muted)', 'css/settings-look.css: .settings h3 is the muted text token');
});

test('settings-look.css: no colour is a literal, every colour declaration names a colour token', () => {
  assert.ok(existsSync(new URL(LOOK_SHEET, WEB)), 'css/settings-look.css is missing');
  const css = read(LOOK_SHEET).replace(/\/\*[\s\S]*?\*\//g, '');
  assert.doesNotMatch(css, /#[0-9A-Fa-f]{3,8}\b|rgba?\(|hsla?\(|\b(?:black|white)\b/, 'css/settings-look.css: a colour literal is present');
  const colourProps = new Set(['color', 'background', 'background-color', 'border-color', 'border-bottom-color', 'border-top-color', 'outline-color']);
  const declarations = [...css.matchAll(/([a-z-]+)\s*:\s*([^;{}]+)/g)].map((match) => [match[1], match[2].trim()]);
  for (const [property, value] of declarations) {
    if (colourProps.has(property)) {
      assert.match(value, /var\(--color-[a-z-]+\)/, `css/settings-look.css: ${property}: ${value} does not name a colour token`);
    }
    if (property === 'border' || property === 'border-bottom' || property === 'border-top') {
      if (/(solid|dashed|dotted|double)/.test(value)) {
        assert.match(value, /var\(--color-[a-z-]+\)/, `css/settings-look.css: ${property}: ${value} has no colour token`);
      }
    }
  }
});
