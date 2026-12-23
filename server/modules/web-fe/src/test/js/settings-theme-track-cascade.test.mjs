import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

// The theme track is one outlined track: its cells touch (no gap, no wrap), its stroke is the muted text token as the
// app's OUTLINE part is, and the trim hairline between two unchosen cells is not cancelled by the flat-cell rule on
// hover or on press. The facts are read from the sheet.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const SHEET = readFileSync(new URL('css/settings-look.css', WEB), 'utf8');

// The rules of a sheet: each selector with its declarations, in sheet order. Comments are removed first.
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
const ruleIndex = (selector, property) =>
  RULES.map((rule, i) => (rule.selectors.includes(selector) && property in rule.declarations ? i : -1))
    .filter((i) => i >= 0).pop() ?? -1;

// Specificity as the count of ids, classes, attributes and pseudo-classes; the argument of :not() counts, :not itself does not.
const specificityOf = (selector) => {
  const s = selector.replace(/:not\(/g, '(');
  return (s.match(/#|\.|\[|:(?!:)/g) || []).length;
};

const BASE = '.theme-segments .theme-btn[aria-pressed="false"]';
const PAIR = `${BASE} + .theme-btn[aria-pressed="false"]`;
const HOVER = ':hover:not(:disabled):not([aria-disabled="true"])';
const ACTIVE = ':active:not(:disabled):not([aria-disabled="true"])';

test('the theme track has no gap and no wrap between its cells', () => {
  assert.equal(declarationOf('.theme-segments', 'flex-wrap'), 'nowrap',
    'settings-look.css: .theme-segments does not stop the wrap from controls.css');
  assert.equal(declarationOf('.theme-segments', 'gap'), '0',
    'settings-look.css: .theme-segments keeps the gap from controls.css between the cells');
});

test('the theme track stroke is the muted text token, the app outline colour', () => {
  assert.equal(declarationOf('.theme-segments', 'border'), 'var(--stroke) solid var(--color-text-muted)',
    'settings-look.css: .theme-segments stroke is not var(--color-text-muted)');
});

test('the trim hairline between two unchosen theme cells survives rest, hover and press', () => {
  for (const state of ['', HOVER, ACTIVE]) {
    const flat = `${BASE}${state}`;
    const divider = `${PAIR}${state}`;
    const label = state || 'rest';
    assert.equal(declarationOf(divider, 'border-left'), '1px solid var(--color-trim)',
      `settings-look.css: no trim hairline between two unchosen theme cells at ${label}`);
    const flatAt = ruleIndex(flat, 'border');
    const dividerAt = ruleIndex(divider, 'border-left');
    if (flatAt >= 0) {
      assert.ok(dividerAt > flatAt && specificityOf(divider) >= specificityOf(flat),
        `settings-look.css: the flat-cell border at ${label} is not beaten by the hairline rule`);
    }
  }
});
