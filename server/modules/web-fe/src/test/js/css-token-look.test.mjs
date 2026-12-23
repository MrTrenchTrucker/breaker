import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';

// The website sheets draw their colours and lengths from css/tokens.css. A declaration may keep a raw length only
// when it is a stroke, a type size or tracking, a control lip or press travel (by property, see PROPERTY_REASON), or
// one of the geometry literals listed in GEOMETRY, each with its reason. The app fact pinned here: the app draws the
// status dot as one step S square (ScreenRenderer.kt, dotOf: pixelsOf(theme, Space.S)), so the dash is var(--space-s).

const CSS_DIR = new URL('../../main/resources/web/css/', import.meta.url);
const SHEETS = readdirSync(CSS_DIR).filter((name) => name.endsWith('.css')).sort();

const PROPERTY_REASON = new Map([
  ['border', 'line widths: row lines, dividers and marks keep set widths; the outlines of cards and controls use the stroke token'],
  ['border-top', 'line widths: row lines, dividers and marks keep set widths; the outlines of cards and controls use the stroke token'],
  ['border-bottom', 'line widths: row lines, dividers and marks keep set widths; the outlines of cards and controls use the stroke token'],
  ['border-left', 'line widths: row lines, dividers and marks keep set widths; the outlines of cards and controls use the stroke token'],
  ['outline', 'focus ring width: tokens.css has no focus token'],
  ['outline-offset', 'focus ring offset: tokens.css has no focus token'],
  ['font-size', 'type scale: tokens.css has no font-size token; the app sets its type by text role'],
  ['letter-spacing', 'tracking: tokens.css has no tracking token; the app sets its type by text role'],
  ['box-shadow', 'control lip and lit line: the 3D geometry of the button look, not a colour or a spacing token'],
  ['transform', 'control press travel: the 3D geometry of the button look, not a colour or a spacing token'],
]);

// Geometry literals, keyed by selector, property and value as written. Each entry names its reason.
const GEOMETRY = new Map([
  ['.menu-button|gap|4.67px', 'menu bar spacing, the app spaces its menu lines by HomeGeometry (ScreenRenderer.kt menuIconOf)'],
  ['.menu-bar|width|22.67px', 'menu bar width, the app draws its menu line from HomeGeometry.topBar'],
  ['.menu-bar|height|3.33px', 'menu bar height, the app draws its menu line from HomeGeometry.topBar'],
  ['.site-main|max-width|64rem', 'page reading width: tokens.css has no width token'],
  ['.brand-logo|height|2.25rem', 'logo art height: tokens.css has no art-size token'],
  ['.brand-logo|height|2.75rem', 'logo art height at the tablet width: tokens.css has no art-size token'],
  ['.hero-logo|width|clamp(16rem, 45vw, 28rem)', 'home art width: tokens.css has no art-size token'],
  ['.mic-art|width|clamp(8rem, 40vw, 11.25rem)', 'home mic art width: copied from the app home art geometry'],
  ['.mic-art|width|clamp(6rem, 22vh, 9rem)', 'home mic art width in landscape: copied from the app home art geometry'],
  ['.stripes .stripe|height|6.67px', 'speed-line bar thickness: copied from the app home art geometry'],
  ['.stripes .stripe|margin-bottom|5.33px', 'speed-line bar gap: copied from the app home art geometry'],
  ['.stripes .stripe-1|width|200px', 'speed-line bar length: copied from the app home art geometry'],
  ['.stripes .stripe-2|width|260px', 'speed-line bar length: copied from the app home art geometry'],
  ['.stripes .stripe-2|margin-left|26.67px', 'speed-line bar offset: copied from the app home art geometry'],
  ['.stripes .stripe-3|width|146.67px', 'speed-line bar length: copied from the app home art geometry'],
  ['.stripes .stripe-4|width|173.33px', 'speed-line bar length: copied from the app home art geometry'],
  ['.stripes .stripe-4|margin-left|166.67px', 'speed-line bar offset: copied from the app home art geometry'],
  ['.nav-panel|width|min(266.667px, 85vw)', 'drawer panel width, pinned by menu-drawer-look.test.mjs'],
  ['.nav-art|width|2rem', 'drawer art width: tokens.css has no art-size token'],
  ['.nav-art|width|1.5rem', 'drawer art width in landscape: tokens.css has no art-size token'],
  ['.nav-rule|height|1.33px', 'drawer rule thickness: copied from the app drawer'],
  ['.signin|max-width|28rem', 'sign-in column width: tokens.css has no width token'],
  ['.signin|max-width|32rem', 'sign-in column width at the wide width: tokens.css has no width token'],
  ['.signin-logo|width|clamp(11rem, 55vw, 16rem)', 'sign-in logo width: tokens.css has no art-size token'],
  ['button.toggle[role="switch"]|min-width|4.5rem', 'switch width: tokens.css has no control-size token'],
  ['.history > div > .history-row > button|min-width|93.33px', 'History entry buttons: compact floor, no token fits the app floor'],
]);

const LENGTH = /(?<![\w.-])\d*\.?\d+(?:px|rem|em|vh|vw)\b/;
const TOKEN_CALL = /var\([^()]*\)/g;
const SHADE = /color-mix\(in srgb, var\(--color-[a-z-]+\) \d+%, (?:black|white)\)/g;
const NAMED = /\b(?:black|white|red|green|blue|gray|grey|silver|yellow|orange|purple|navy|teal|maroon|lime|aqua|fuchsia|olive|pink|brown)\b/;
const FUNCTION_COLOUR = /#[0-9a-fA-F]{3,8}\b|\b(?:rgba?|hsla?)\(/;

// Every declaration of a sheet with the selector it belongs to. An @media header ends in a brace, so the selector
// is the text after the last brace before the declarations.
function declarationsOf(sheet, css) {
  const out = [];
  const bare = css.replace(/\/\*[\s\S]*?\*\//g, '');
  for (const chunk of bare.split('}')) {
    const brace = chunk.lastIndexOf('{');
    if (brace < 0) continue;
    const selector = chunk.slice(0, brace).split('{').pop().trim().replace(/\s+/g, ' ');
    for (const text of chunk.slice(brace + 1).split(';')) {
      const colon = text.indexOf(':');
      if (colon < 0) continue;
      out.push({
        sheet,
        selector,
        property: text.slice(0, colon).trim(),
        value: text.slice(colon + 1).replace(/\s+/g, ' ').trim(),
      });
    }
  }
  return out;
}

const DECLARATIONS = SHEETS.flatMap((sheet) => declarationsOf(sheet, readFileSync(new URL(sheet, CSS_DIR), 'utf8')));
const valueOf = (selector, property) => DECLARATIONS.find((d) => d.selector === selector && d.property === property)?.value;

// The raw lengths the sheets use that are neither a token nor a listed literal, and the listed keys that are used.
const usedKeys = new Set();
const rawLengthProblems = [];
for (const decl of DECLARATIONS) {
  if (!LENGTH.test(decl.value.replace(TOKEN_CALL, 'token'))) continue;
  if (PROPERTY_REASON.has(decl.property)) continue;
  const key = `${decl.selector}|${decl.property}|${decl.value}`;
  if (GEOMETRY.has(key)) {
    usedKeys.add(key);
    continue;
  }
  rawLengthProblems.push(`${decl.sheet} ${decl.selector} { ${decl.property}: ${decl.value} }`);
}

test('the status dash is one step S square, as the app draws its dot', () => {
  assert.equal(valueOf('.status-dash', 'width'), 'var(--space-s)',
    'site.css: .status-dash width is not var(--space-s); the app dot is pixelsOf(Space.S), ScreenRenderer.kt dotOf');
  assert.equal(valueOf('.status-dash', 'height'), 'var(--space-s)',
    'site.css: .status-dash height is not var(--space-s); the app dot is pixelsOf(Space.S), ScreenRenderer.kt dotOf');
});

test('every length in the website sheets is a token, zero, or a listed literal', () => {
  assert.deepEqual(rawLengthProblems, [], 'raw lengths outside var() and outside the listed literals');
});

test('every listed geometry literal is used by a declaration of the sheets', () => {
  const unused = [...GEOMETRY.keys()].filter((key) => !usedKeys.has(key));
  assert.deepEqual(unused, [], 'listed geometry literals that no declaration uses');
});

test('the website sheets name no colour except the shade ends of a color-mix and the keyword transparent', () => {
  const problems = [];
  for (const decl of DECLARATIONS) {
    const value = decl.value.replace(SHADE, 'shade').replace(/\btransparent\b/g, 'none');
    if (FUNCTION_COLOUR.test(value) || NAMED.test(value)) problems.push(`${decl.sheet} ${decl.selector} { ${decl.property}: ${decl.value} }`);
  }
  assert.deepEqual(problems, [], 'raw colours in the website sheets');
});
