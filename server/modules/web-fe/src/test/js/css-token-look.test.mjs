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
  [':root|--u|1px', 'the unit itself: one dp of the app is one pixel on a desktop'],
  [':root|--u|max(1px, calc(100vw / 400))', 'the unit itself: one dp of the app on an upright touch screen, 400 dp wide'],
  ['.site-main|max-width|64rem', 'page reading width: tokens.css has no width token'],
  ['.status-row[hidden] + .status-row|margin-top|calc(1.33em + var(--space-s))', 'the place of a hidden status row: one line at the line height of Home, and the gap of the card'],
  ['.nav-panel|width|min(266.667 * var(--u, 1px), 85vw)', 'drawer panel width, pinned by menu-drawer-look.test.mjs'],
  ['.menu-button|gap|calc(4.67 * var(--u, 1px))', 'the gap of the menu lines, 7 px of the art: HomeGeometry.kt (ScreenRenderer.kt menuIconOf)'],
  ['.menu-bar|width|calc(22.67 * var(--u, 1px))', 'the menu line, 34 px of the art: HomeGeometry.kt topBar'],
  ['.menu-bar|height|calc(3.33 * var(--u, 1px))', 'the menu line, 5 px of the art: HomeGeometry.kt topBar'],
  ['.brand-logo|height|calc(48 * 640 / 516 * var(--u, 1px))', 'the logo of the top bar and of the menu, 59.53 dp with the empty edges of the picture: HomeGeometry.kt LOGO_H_DP'],
  ['#login-keep|width|1.25rem', 'the box Keep me signed in: as big as its words, so it grows with them; tokens.css has no control-size token'],
  ['#login-keep|height|1.25rem', 'the box Keep me signed in: a square, see its width'],
  ['#view-home|max-width|calc(480 * var(--u))', 'the reading width of Home on a wide screen; the app fills its phone'],
  ['#how-root|max-width|calc(480 * var(--u))', 'the reading width of How it works on a wide screen, the one of Home; the app fills its phone'],
  ['#how-root > picture|max-width|calc(288 * var(--u))', 'the greatest width of an upright picture of the phone app: tokens.css has no art-size token'],
  ['#about-root|max-width|calc(480 * var(--u))', 'the reading width of About on a wide screen, the one of Home; the app fills its phone'],
  ['.about-row > .about-muted|max-width|calc(100% - 8.5rem)', 'the place of the chip beside the server address on a wide page: tokens.css has no chip-size token, and rem grows with the words of the chip'],
  ['.transcript-card .button-primary|min-width|calc(113.33 * var(--u))', 'the least width of a button: ControlsGeometry.kt BUTTON_MIN_WIDTH_DP'],
  ['.transcript-card .button-primary|padding|0 var(--space-l) calc(4 * var(--u))', 'the lip of a button inside its 48 dp: ControlsGeometry.kt'],
  ['.home-notice[hidden] + .stripes|margin-top|calc(var(--space-l) + 24 * var(--u))', 'the place of a hidden sentence line: 18 dp of type at the line height of Home'],
  ['.stripes .stripe|height|calc(6.67 * var(--u))', 'stripe thickness, 10 px of the art: HomeGeometry.kt STRIPE_H_DP'],
  ['.stripes .stripe|margin-bottom|calc(5.33 * var(--u))', 'stripe gap, a step of 18 px less the thickness: HomeGeometry.kt STRIPE_STEP_DP'],
  ['.stripes .stripe-1|width|calc(200 * var(--u))', 'stripe length: HomeGeometry.kt stripes'],
  ['.stripes .stripe-2|width|calc(260 * var(--u))', 'stripe length: HomeGeometry.kt stripes'],
  ['.stripes .stripe-2|margin-left|calc(26.67 * var(--u) - var(--space-l))', 'stripe start from the screen edge: HomeGeometry.kt stripes'],
  ['.stripes .stripe-3|width|calc(146.67 * var(--u))', 'stripe length: HomeGeometry.kt stripes'],
  ['.cb-mic-button|width|calc(112.5 * var(--u, 1px))', 'the cell of the mic: HomeGeometry.kt MIC_SLOT_MAX_DP'],
  ['.cb-mic-button|height|calc(112.5 * var(--u, 1px))', 'the cell of the mic: HomeGeometry.kt MIC_SLOT_MAX_DP'],
  ['.cb-mic-art|width|calc(101.25 * var(--u, 1px))', 'the art, 0.90 of the cell: TileArtRules.kt'],
  ['.cb-mic-art|height|calc(101.25 * var(--u, 1px))', 'the art, 0.90 of the cell: TileArtRules.kt'],
  ['.cb-mic-button[data-state="starting"], .cb-mic-button[data-state="recording"], .cb-mic-button[data-state="sending"]|width|calc(80.62 * var(--u, 1px))', 'the outline of the mic and 14 dp at each side: the ring of TileArt.kt'],
  ['.cb-mic-button[data-state="starting"] .cb-mic-art, .cb-mic-button[data-state="recording"] .cb-mic-art, .cb-mic-button[data-state="sending"] .cb-mic-art|left|calc(50% + 3.56 * var(--u, 1px))', 'the middle of the outline in the middle of the cell: the ring of TileArt.kt'],
  ['.cb-mic-cancel, .cb-mic-send|top|calc(-1.19 * var(--u, 1px))', 'the middle line of the outline, 12 units of the art above its middle: TileArt.kt'],
  ['.cb-mic-cancel, .cb-mic-send|width|calc(57.22 * var(--u, 1px))', 'the marks as the app draws them: TileArtRules.kt'],
  ['.cb-mic-cancel, .cb-mic-send|height|calc(57.22 * var(--u, 1px))', 'the marks as the app draws them: TileArtRules.kt'],
  ['.cb-mic-cancel::before, .cb-mic-send::before|top|calc(-27.64 * var(--u, 1px))', 'the touch area of a mark is as high as the cell: half of 112.5 less 57.22'],
  ['.cb-mic-cancel::before, .cb-mic-send::before|bottom|calc(-27.64 * var(--u, 1px))', 'the touch area of a mark is as high as the cell: half of 112.5 less 57.22'],
  ['.cb-mic-cancel::before|left|calc(-27.64 * var(--u, 1px))', 'the touch area of a mark goes out from the mic'],
  ['.cb-mic-send::before|right|calc(-27.64 * var(--u, 1px))', 'the touch area of a mark goes out from the mic'],
  ['.cb-mic-status|width|calc(1 * var(--u, 1px))', 'the line that is only read out: a box of one unit, cut away'],
  ['.cb-mic-status|height|calc(1 * var(--u, 1px))', 'the line that is only read out: a box of one unit, cut away'],
  ['.signin|max-width|28rem', 'sign-in column width: tokens.css has no width token'],
  ['.signin|max-width|32rem', 'sign-in column width at the wide width: tokens.css has no width token'],
  ['.signin-logo|width|clamp(11rem, 55vw, 16rem)', 'sign-in logo width: tokens.css has no art-size token'],
  ['button.toggle[role="switch"]|min-width|4.5rem', 'switch width: tokens.css has no control-size token'],
  ['.history > div > .history-row > button|min-width|93.33px', 'History entry buttons: compact floor, no token fits the app floor'],
]);

const LENGTH = /(?<![\w.-])\d*\.?\d+(?:px|rem|em|vh|vw)\b/;
// A number times the unit is a size of its own as much as a number of pixels. One sheet is held to the
// tokens and the app by tests of its own: css/screen-scale.css by screen-scale.test.mjs and test_screen_scale.py.
const UNIT_SIZE = /[\d.]+\s*\*\s*var\(--u\b/;
const UNIT_SHEETS = ['screen-scale.css'];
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
  const unitSize = UNIT_SIZE.test(decl.value) && !UNIT_SHEETS.includes(decl.sheet);
  if (!unitSize && !LENGTH.test(decl.value.replace(TOKEN_CALL, 'token'))) continue;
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
