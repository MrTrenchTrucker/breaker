import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { mountAdminHealth } from '../../main/resources/web/js/admin-health-view.js';

// The health line takes the row look of the app's settings rows: a class the sheet can style, and a sheet of its own
// that draws the row from the shared tokens only. The sheet is read from its file, so a missing file or a literal
// colour turns a named test red.

globalThis.document = {
  createElement() {
    const element = { tag: 'div', children: [], text: '', className: undefined };
    Object.defineProperty(element, 'textContent', {
      enumerable: true,
      get() { return element.text; },
      set(next) { element.text = next; },
    });
    element.appendChild = (child) => { element.children.push(child); return child; };
    return element;
  },
};

const SHEET = new URL('../../main/resources/web/css/admin-health-look.css', import.meta.url);

function sheetText() {
  assert.equal(existsSync(SHEET), true, 'css/admin-health-look.css is missing');
  return readFileSync(SHEET, 'utf8');
}

function rulesFor(css, selector) {
  const flat = css.replace(/\/\*[\s\S]*?\*\//g, '');
  return flat.split('}')
    .filter((chunk) => chunk.includes('{'))
    .map((chunk) => ({ head: chunk.slice(0, chunk.indexOf('{')).trim(), body: chunk.slice(chunk.indexOf('{') + 1) }))
    .filter((rule) => rule.head.split(',').map((part) => part.trim()).includes(selector))
    .map((rule) => rule.body)
    .join(';');
}

test('the view gives the health line the look class of the app row', () => {
  const root = { children: [], appendChild(child) { this.children.push(child); return child; } };
  mountAdminHealth(root, {
    getToken: () => null,
    net: { getHealth: async () => ({ status: 200, body: null }) },
  });
  assert.equal(root.children.length, 1, 'one line');
  assert.equal(root.children[0].className, 'admin-health-line', 'the line carries the class admin-health-line');
});

test('css/admin-health-look.css exists in the web css folder', () => {
  assert.equal(existsSync(SHEET), true, 'css/admin-health-look.css is missing');
});

test('the health row is a flex row with the site gap and the app text colour from the tokens', () => {
  const css = sheetText();
  const body = rulesFor(css, '.admin-health-line');
  assert.match(body, /display\s*:\s*flex/, '.admin-health-line sets display: flex');
  assert.match(body, /gap\s*:\s*var\(--space-m\)/, '.admin-health-line sets gap: var(--space-m)');
  assert.match(body, /color\s*:\s*var\(--color-text\)/, '.admin-health-line sets color: var(--color-text)');
});

test('the health row draws a separator from the tokens and sets no literal colour', () => {
  const css = sheetText();
  const body = rulesFor(css, '.admin-health-line');
  assert.match(body, /border-bottom\s*:[^;]*var\(--color-/, '.admin-health-line draws its separator from a colour token');
  assert.doesNotMatch(css, /#[0-9a-fA-F]{3,8}\b|\brgba?\(|\bhsla?\(/, 'css/admin-health-look.css holds a literal colour');
});
