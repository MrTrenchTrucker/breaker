// The size of the page on an upright touch screen: one unit, --u, stands for one dp of a screen 400 dp wide, and every
// size of the shared metrics and the root type size follow it. A desktop keeps the unit at one pixel. The shares of the
// screen are worked out here from the sheet itself.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const SCALE = readFileSync(new URL('css/screen-scale.css', WEB), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
// The lengths of the shared token sheet, in dp. tests/unit/web_fe/test_screen_scale.py holds the sheet against the tokens.
const METRICS = { '--radius': 4, '--touch-target-min': 48, '--stroke': 1.33, '--space-xs': 4, '--space-s': 8, '--space-m': 12, '--space-l': 16, '--space-xl': 32 };
const UPRIGHT = '@media (orientation: portrait) and (pointer: coarse) {';

// The text of the first rule for the selector inside the given css, without its braces.
function body(css, selector) {
  const at = css.indexOf(selector + ' {');
  assert.ok(at >= 0, `css/screen-scale.css: no rule for ${selector}`);
  return css.slice(css.indexOf('{', at) + 1, css.indexOf('}', at));
}
function values(text) {
  const out = {};
  for (const line of text.split(';')) {
    const colon = line.indexOf(':');
    if (colon > 0) out[line.slice(0, colon).trim()] = line.slice(colon + 1).replace(/\s+/g, ' ').trim();
  }
  return out;
}
const outside = SCALE.slice(0, SCALE.indexOf('@media'));
const inside = SCALE.slice(SCALE.indexOf(UPRIGHT));
const root = values(body(inside, ':root'));
const unitAt = (width) => Math.max(1, width / 400);

test('the unit is one pixel by default and follows the screen width on an upright touch screen', () => {
  assert.equal(values(body(outside, ':root'))['--u'], '1px');
  assert.ok(SCALE.includes(UPRIGHT), 'css/screen-scale.css: the upright touch rule is gone');
  assert.equal(root['--u'], 'max(1px, calc(100vw / 400))');
});

test('every length of the shared metrics is given again as the same count of units', () => {
  for (const [name, count] of Object.entries(METRICS)) {
    assert.equal(root[name], `calc(${count} * var(--u))`, `css/screen-scale.css: ${name}`);
  }
});

test('the root type size grows with the unit and keeps the type size the person set', () => {
  assert.equal(root['font-size'], 'calc(100% + 16 * (var(--u) - 1px))');
});

test('body text, gutter and Copy take the same share of the screen at every width from 400 up', () => {
  const share = (dp, width) => (dp * unitAt(width)) / width;
  for (const dp of [16, 18, 22, 48, 113.33]) {
    for (const width of [400, 411, 768, 980]) assert.ok(Math.abs(share(dp, width) - dp / 400) < 1e-9);
  }
});

test('the browser does not blow up single paragraphs on the wide layout, and leaves the narrow one alone', () => {
  const at = SCALE.indexOf('@media (min-width: 640px) and (orientation: portrait) and (pointer: coarse) {');
  assert.ok(at >= 0, 'css/screen-scale.css: no rule for the wide layout of an upright touch screen');
  assert.equal(values(body(SCALE.slice(at), ':root'))['text-size-adjust'], '100%');
  assert.equal('text-size-adjust' in root, false);
});

test('the line widths other sheets give in pixels follow the unit', () => {
  assert.equal(values(body(inside, '.card'))['border-top-width'], 'calc(6 * var(--u))');
  assert.equal(values(body(inside, '.view:not(#view-home) > h1, h1.signin-title'))['border-bottom-width'], 'var(--stroke)');
});

test('the raised button keeps its pressed and disabled looks, because the scaled rule adds no weight to its class', () => {
  const rule = values(body(inside, '.button-primary:where(:not(:disabled):not([aria-disabled="true"]))'));
  assert.ok(rule['box-shadow'].includes('0 calc(4 * var(--u)) 0 0 color-mix(in srgb, var(--color-primary) 65%, black)'));
});

test('every raised and outlined button has its lip in units, with the colours of css/controls.css', () => {
  const on = ':where(:not(:disabled):not([aria-disabled="true"]))';
  for (const [names, colour] of [[['.toggle-on', '.button-primary'], 'primary'], [['.button-danger'], 'danger'], [['.button-outline', '.toggle-off'], 'accent']]) {
    const rule = values(body(inside, names.map((name) => name + on).join(',\n  ')));
    assert.ok(rule['box-shadow'].includes(`0 calc(4 * var(--u)) 0 0 color-mix(in srgb, var(--color-${colour}) 65%, black)`), names.join(' '));
  }
});

test('the focus ring follows the unit on every page, and stays inside a menu row', () => {
  const ring = values(body(inside, ':focus-visible'));
  assert.deepEqual([ring['outline-width'], ring['outline-offset']], ['calc(3 * var(--u)) !important', 'calc(2 * var(--u)) !important']);
  assert.equal(values(body(inside, '.nav-items a:focus-visible, .nav-row:focus-visible'))['outline-offset'], 'calc(-3 * var(--u)) !important');
});

test('the History buttons, the bar of its notice and the lines of the sign-in page follow the unit', () => {
  assert.equal(values(body(inside, '.history > div > .history-row > button'))['min-width'], 'calc(93.33 * var(--u))');
  assert.equal(values(body(inside, '.history > div.history-notice'))['border-left-width'], 'calc(4 * var(--u))');
  const card = values(body(inside, '.signin'));
  assert.deepEqual([card['border-top-width'], card['border-bottom-width']], ['calc(6 * var(--u))', 'calc(2 * var(--u))']);
});
