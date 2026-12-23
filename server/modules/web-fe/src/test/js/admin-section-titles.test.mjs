import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

// The admin section titles take the look of the app's section headings (sectionLabel in SettingsBlocks.kt): the display
// face, in capitals, in the muted text slot, with no letter spacing and the small space under the title. Every admin card
// heading carries the class admin-section-title, and the rule for that class is in css/admin-updates-look.css, which
// index.html links on every page load. The test reads the files of the web tree next to it.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');
const SHEET = 'css/admin-updates-look.css';
const CARD_TITLES = ['Services', 'Users', 'Agent tokens', 'Transcription store', 'Settings', 'Transcription service'];

// The rules of a sheet: each selector list with its declaration text. Comments are removed first.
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

// The value of one declaration in a rule, or undefined when the rule does not set it.
function declOf(rule, property) {
  if (rule === undefined) return undefined;
  const found = rule.body.split(';').map((text) => text.trim()).find((text) => text.startsWith(property + ':'));
  return found === undefined ? undefined : found.slice(property.length + 1).trim();
}

function titleRule() {
  return rulesOf(read(SHEET)).find((rule) => rule.selectors.includes('.admin-section-title'));
}

// The class rule sets the caps, muted and display look the app heading has.
test('control: the admin-section-title rule is caps, muted and in the display face', () => {
  const rule = titleRule();
  assert.ok(rule, 'css/admin-updates-look.css: no rule for .admin-section-title');
  assert.equal(declOf(rule, 'text-transform'), 'uppercase', 'the title rule is not set in capitals');
  assert.equal(declOf(rule, 'color'), 'var(--color-text-muted)', 'the title rule is not the muted text token');
  assert.equal(declOf(rule, 'font-family'), 'var(--font-display)', 'the title rule is not in the display face');
});

// The gap under the title is the small space, as the app heading box gives it.
test('control: the admin-section-title rule keeps the small space under the title', () => {
  assert.equal(declOf(titleRule(), 'margin'), '0 0 var(--space-s)', 'the title rule does not keep the small space under the title');
});

// The site rule for h1, h2 and h3 sets 0.02em of letter spacing; the app heading sets none.
test('the admin-section-title rule sets no letter spacing, as the app heading does', () => {
  assert.equal(declOf(titleRule(), 'letter-spacing'), 'normal', 'css/admin-updates-look.css: .admin-section-title does not set letter-spacing: normal');
});

// The class rule reaches a card heading only through its class.
test('every admin card heading carries the admin-section-title class', () => {
  const html = read('index.html');
  const start = html.indexOf('<section id="admin-wrapper"');
  const end = html.indexOf('<section id="view-download"');
  assert.ok(start >= 0 && end > start, 'index.html: the admin wrapper is not where this test expects it');
  const admin = html.slice(start, end);
  for (const title of CARD_TITLES) {
    assert.ok(admin.includes('<h2 class="admin-section-title">' + title + '</h2>'),
      'index.html: the heading ' + title + ' has no admin-section-title class');
  }
});

// A browser draws an h2 in bold; the app heading is in the normal weight of the display face.
test('the admin-section-title rule sets the normal weight, as the app heading does', () => {
  assert.equal(declOf(titleRule(), 'font-weight'), 'normal', 'css/admin-updates-look.css: .admin-section-title does not set font-weight: normal');
});

// The card heading is the only title of the transcription service form.
test('the transcription service view draws no second title', () => {
  const source = read('js/admin-service-view.js');
  assert.equal(source.includes('service-title'), false, 'js/admin-service-view.js: a title paragraph with the service-title class is drawn');
});

// No element carries the service-title class, so the sheet holds no rule for it.
test('the service-title rule is gone from the service look sheet', () => {
  const rules = rulesOf(read('css/admin-service-look.css'));
  assert.equal(rules.some((rule) => rule.selectors.includes('.service-title')), false,
    'css/admin-service-look.css: a .service-title rule is in the sheet');
});
