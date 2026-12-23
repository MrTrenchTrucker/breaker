import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';
import { mountAdminService } from '../../main/resources/web/js/admin-service-view.js';

// The look of the transcription service section against the app's Settings rows. Each row holds its label at the left
// and its control at the right, and a 1px trim hairline sits under each row. The sheet is read from its file and the
// rows from the DOM the view builds, so a missing rule or a missing row turns a named test red.

globalThis.document = fakeDocument();

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');
const LOOK_SHEET = 'css/admin-service-look.css';

const classNamesOf = (element) => element.className.split(' ').filter((name) => name !== '');
const hasClass = (element, name) => classNamesOf(element).includes(name);

const down = async () => ({ status: 503, body: null });

function mountService() {
  const root = fakeElement('div');
  mountAdminService(root, {
    getToken: () => 'tok',
    onSignedOut() {},
    net: { getService: down, saveService: down, testService: down },
  }, fakeDocument());
  return root;
}

test('each service field sits in a row of its own: the four rows carry the service-row class', () => {
  const root = mountService();
  const rows = walk(root).filter((element) => hasClass(element, 'service-row'));
  assert.equal(rows.length, 4, 'admin-service-view.js: the name, base URL, API key and Enabled fields are four service-row rows');
});

test('a text field row holds its label first and its input second', () => {
  const root = mountService();
  const rows = walk(root).filter((element) => hasClass(element, 'service-row') && element.children.length === 2 && element.children[1].tag === 'input');
  assert.equal(rows.length, 3, 'admin-service-view.js: three text rows hold an input after their label');
  for (const row of rows) {
    assert.equal(row.children[0].tag, 'label', 'admin-service-view.js: the first child of a text row is its label');
  }
});

test('the Enabled row holds its visible name at the left and the switch after it, the switch keeps its name', () => {
  const root = mountService();
  const row = walk(root).find((element) => hasClass(element, 'service-row') && walk(element).some((child) => child.attributes.role === 'switch'));
  assert.ok(row, 'admin-service-view.js: no service-row holds the switch');
  assert.equal(row.children[0].textContent, 'Enabled', 'admin-service-view.js: the first child of the switch row is the visible name Enabled');
  assert.equal(row.children[1].attributes.role, 'switch', 'admin-service-view.js: the second child of the switch row is the switch');
  assert.equal(row.children[1].attributes['aria-label'], 'Enabled', 'admin-service-view.js: the switch keeps the Enabled name for a screen reader');
});

test('the look sheet is a new css file: the rows draw a trim hairline, the status line and the field error use tokens', () => {
  assert.equal(existsSync(new URL(LOOK_SHEET, WEB)), true, 'css/admin-service-look.css is missing');
  const css = read(LOOK_SHEET).replace(/\/\*[\s\S]*?\*\//g, '');
  assert.doesNotMatch(css, /#[0-9A-Fa-f]{3,8}\b|rgba?\(|hsla?\(/, 'css/admin-service-look.css holds a colour literal');
  assert.match(css, /\.service-row\s*\{[^}]*display:\s*flex/, 'css/admin-service-look.css: the .service-row rule is a flex row');
  assert.match(css, /\.service-row\s*\{[^}]*border-bottom:\s*1px solid var\(--color-trim\)/, 'css/admin-service-look.css: the .service-row rule draws a 1px hairline in var(--color-trim)');
  assert.match(css, /\.service-state\s*\{[^}]*color:\s*var\(--color-text-muted\)/, 'css/admin-service-look.css: the .service-state rule sets the muted text token');
  assert.match(css, /\.field-error\s*\{[^}]*color:\s*var\(--color-danger\)/, 'css/admin-service-look.css: the .field-error rule sets the danger token');
});

test('the view sets no inline style and no colour literal, the look comes from the sheet', () => {
  const source = read('js/admin-service-view.js');
  assert.doesNotMatch(source, /\.style\b|style=/, 'admin-service-view.js: sets an inline style');
  assert.doesNotMatch(source, /#[0-9A-Fa-f]{3,8}\b|rgba?\(|hsla?\(/, 'admin-service-view.js: holds a colour literal');
});
