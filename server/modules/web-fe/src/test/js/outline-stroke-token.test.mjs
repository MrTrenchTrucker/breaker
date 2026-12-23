import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

// Outline widths follow the app: it draws every box and control outline at 4/3 dp (HomeGeometry.kt BOX_OUTLINE_DP,
// ControlsGeometry.kt OUTLINE_DP), and the sheets draw it with the var(--stroke) token of css/tokens.css. Fields and
// the theme track use the same app constant (TextFieldView.kt, SegmentedRowView.kt). Row lines and dividers are a
// thin trim line of 1px. The facts are read from the served sheets as text.

const CSS_DIR = new URL('../../main/resources/web/css/', import.meta.url);

// The rules of a sheet: each selector list with its declarations, in sheet order. Comments are removed first.
function rulesOf(sheet) {
  const bare = readFileSync(new URL(sheet, CSS_DIR), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
  const rules = [];
  for (const chunk of bare.split('}')) {
    const brace = chunk.lastIndexOf('{');
    if (brace < 0) continue;
    const selectors = chunk.slice(0, brace).split('{').pop().split(',').map((s) => s.trim().replace(/\s+/g, ' '));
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

// The last declaration of a property among the rules that list the selector, or undefined.
function valueOf(sheet, selector, property) {
  const hit = rulesOf(sheet).filter((rule) => rule.selectors.includes(selector) && property in rule.declarations);
  return hit.length ? hit[hit.length - 1].declarations[property] : undefined;
}

// Each row is [sheet, selector, property, expected value].
function assertDeclarations(rows) {
  for (const [sheet, selector, property, expected] of rows) {
    assert.equal(valueOf(sheet, selector, property), expected, `${sheet}: ${selector} { ${property} }`);
  }
}

const ENABLED = ':not(:disabled):not([aria-disabled="true"])';
const LIP = '0 4px 0 0 color-mix(in srgb, var(--color-accent) 65%, black)';
const RING = 'inset 0 0 0 var(--stroke) var(--color-accent)';

test('the card outlines are drawn at the stroke token', () => {
  assertDeclarations([
    ['site.css', '.card', 'border', 'var(--stroke) solid var(--color-trim)'],
    ['site.css', '.banner', 'border', 'var(--stroke) solid var(--color-warning)'],
    ['home-shell-look.css', '.transcript-card', 'border', 'var(--stroke) solid var(--color-accent)'],
    ['history-look.css', '.history > div > .history-row', 'border', 'var(--stroke) solid var(--color-accent)'],
  ]);
});

test('the button outlines are drawn at the stroke token', () => {
  assertDeclarations([
    ['controls.css', 'button', 'box-shadow', `${RING}, ${LIP}`],
    ['controls.css', `button:active${ENABLED}`, 'box-shadow', RING],
    ['controls.css', '.button-outline', 'box-shadow', `${RING}, ${LIP}`],
    ['controls.css', `.button-outline:active${ENABLED}`, 'box-shadow', RING],
    ['controls.css', 'button:disabled', 'border', 'var(--stroke) solid var(--color-text-muted)'],
  ]);
});

test('the field outlines and the theme track outline are drawn at the stroke token', () => {
  assertDeclarations([
    ['controls.css', 'input[type="text"]', 'border', 'var(--stroke) solid var(--color-accent)'],
    ['settings-look.css', '.theme-segments', 'border', 'var(--stroke) solid var(--color-text-muted)'],
    ['admin-tokens-look.css', '.admin-tokens-field', 'border', 'var(--stroke) solid var(--color-accent)'],
    ['admin-users-look.css', '.admin-users > select', 'border', 'var(--stroke) solid var(--color-accent)'],
    ['admin-users-look.css', '.admin-users > select:disabled', 'border', 'var(--stroke) solid var(--color-text-muted)'],
  ]);
});

test('control: the row lines, the theme cell divider and the card top edge keep their widths', () => {
  const pair = '.theme-segments .theme-btn[aria-pressed="false"] + .theme-btn[aria-pressed="false"]';
  assertDeclarations([
    ['site.css', '.card', 'border-top', '6px solid var(--color-primary)'],
    ['site.css', '.history > div > div', 'border-bottom', '1px solid var(--color-surface)'],
    ['settings-look.css', '.settings-section', 'border-bottom', '1px solid var(--color-trim)'],
    ['settings-look.css', pair, 'border-left', '1px solid var(--color-trim)'],
    ['admin-tokens-look.css', '.admin-tokens-row', 'border-bottom', '1px solid var(--color-trim)'],
  ]);
});

test('the drawer divider is a 1px line, not a stroke outline', () => {
  assertDeclarations([['site.css', '.nav-divider', 'border-top', '1px solid var(--color-trim)']]);
});
