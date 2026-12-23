import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

// The Settings theme choice is drawn as the app's segmented row (SegmentedRowView.kt): one outlined track holding
// equal-width cells, the chosen cell a raised primary face, the unchosen cells flat capitals, and a trim hairline only
// between two unchosen neighbours. The buttons stay real buttons. The file facts are read from the view and the sheet.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');

const VIEW = read('js/settings-view.js');
const SHEET = read('css/settings-look.css');
const HTML = read('index.html');

// The rules of a sheet: each selector with its declarations. Comments are removed first.
function rulesOf(css) {
  const bare = css.replace(/\/\*[\s\S]*?\*\//g, '');
  const rules = [];
  for (const chunk of bare.split('}')) {
    const brace = chunk.indexOf('{');
    if (brace < 0) continue;
    const selectors = chunk.slice(0, brace).split(',').map((s) => s.trim().replace(/\s+/g, ' '));
    const declarations = {};
    for (const text of chunk.slice(brace + 1).split(';')) {
      const colon = text.indexOf(':');
      if (colon < 0) continue;
      declarations[text.slice(0, colon).trim()] = text.slice(colon + 1).replace(/\s+/g, ' ').trim();
    }
    rules.push({ selectors, declarations });
  }
  return rules;
}

const RULES = rulesOf(SHEET);
const declarationOf = (selector, property) => {
  const hit = RULES.filter((rule) => rule.selectors.includes(selector) && property in rule.declarations);
  return hit.length ? hit[hit.length - 1].declarations[property] : undefined;
};

test('the theme choices sit in a theme-segments track inside the Settings section', () => {
  assert.ok(VIEW.includes("classList.add('theme-segments')"),
    'settings-view.js: the theme buttons are not placed in a .theme-segments wrapper');
});

test('the theme track is one outlined track with a token outline and radius', () => {
  assert.equal(declarationOf('.theme-segments', 'border'), 'var(--stroke) solid var(--color-text-muted)',
    'settings-look.css: .theme-segments has no outlined border from var(--color-text-muted)');
  assert.equal(declarationOf('.theme-segments', 'border-radius'), 'var(--radius)',
    'settings-look.css: .theme-segments border-radius is not var(--radius)');
});

test('the theme cells share the track width equally', () => {
  assert.equal(declarationOf('.theme-segments .theme-btn', 'flex'), '1 1 0',
    'settings-look.css: .theme-segments .theme-btn is not an equal-width flex cell');
});

test('an unchosen theme cell is flat: the track fill, no lip, no lit line, capitals', () => {
  const flat = '.theme-segments .theme-btn[aria-pressed="false"]';
  assert.equal(declarationOf(flat, 'background'), 'var(--color-surface)',
    'settings-look.css: an unchosen theme cell has a fill of its own, not the track fill');
  assert.equal(declarationOf(flat, 'box-shadow'), 'none',
    'settings-look.css: an unchosen theme cell keeps the raised lip or lit line');
  assert.equal(declarationOf(flat, 'text-transform'), 'uppercase',
    'settings-look.css: an unchosen theme cell is not drawn in capitals');
});

test('a hairline in the trim colour divides two unchosen theme cells', () => {
  const pair = '.theme-segments .theme-btn[aria-pressed="false"] + .theme-btn[aria-pressed="false"]';
  assert.equal(declarationOf(pair, 'border-left'), '1px solid var(--color-trim)',
    'settings-look.css: two unchosen theme cells have no trim hairline between them');
});

test('the chosen theme cell keeps the primary face and every theme button keeps aria-pressed', () => {
  assert.ok(VIEW.includes("btn.setAttribute('aria-pressed'"), 'settings-view.js: theme buttons lost aria-pressed');
  assert.ok(VIEW.includes("'button-primary'"), 'settings-view.js: the chosen theme button lost button-primary');
});

test('index.html links settings-look.css exactly once, after controls.css', () => {
  const link = 'href="css/settings-look.css"';
  assert.equal(HTML.split(link).length - 1, 1, 'index.html: css/settings-look.css is not linked exactly once');
  assert.ok(HTML.indexOf(link) > HTML.indexOf('href="css/controls.css"'),
    'index.html: css/settings-look.css is not linked after css/controls.css');
});
