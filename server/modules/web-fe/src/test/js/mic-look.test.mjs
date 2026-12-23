// The look of the Home microphone, read from css/mic-look.css: the sizes are the app's in dp, the button look of
// the site is taken off the three controls, the cross stands left of the microphone and the check right of it, the
// words of the status line are for screen readers only, and motion stops when the reader asks for less of it.

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const CSS = readFileSync(new URL('../../main/resources/web/css/mic-look.css', import.meta.url), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');

// The body of one block that starts with the header given, cut out by its braces.
function blockOf(css, header) {
  const start = css.indexOf(header);
  assert.notEqual(start, -1, `css/mic-look.css: ${header} is missing`);
  const open = css.indexOf('{', start);
  let depth = 0;
  for (let i = open; i < css.length; i += 1) {
    if (css[i] === '{') depth += 1;
    if (css[i] === '}') depth -= 1;
    if (depth === 0) return css.slice(open + 1, i);
  }
  throw new Error(`css/mic-look.css: ${header} is not closed`);
}
// The sheet with its media blocks and keyframes cut out, so a rule read from it holds in every setting.
const BASE = CSS.replace(/@(?:media|keyframes)[^{]*\{(?:[^{}]*\{[^{}]*\})*\s*\}/g, '');
function valuesOf(css, selector) {
  const found = {};
  for (const [, names, body] of css.matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
    if (!names.split(/,(?![^()]*\))/).map((name) => name.trim().replace(/\s+/g, ' ')).includes(selector)) continue;
    for (const line of body.split(';')) {
      const at = line.indexOf(':');
      if (at > 0) found[line.slice(0, at).trim()] = line.slice(at + 1).trim().replace(/\s+/g, ' ');
    }
  }
  return found;
}
const dp = (value) => Number(/^calc\((-?[\d.]+) \* var\(--u, 1px\)\)$/.exec(value)?.[1]);

// The app's numbers: the cell of 112.5 dp (HomeGeometry.MIC_SLOT_MAX_DP), the art at 0.9 of it (ArtMetrics.ART_FILL),
// the silhouette 584 of 1024 units wide, the mark 0.9 of that, and 8 dp at a tile of 64 dp between mark and outline.
const CELL = 112.5;
const UNIT = (CELL * 0.9) / 1024;
const SILHOUETTE = 584 * UNIT;
const MARK_SCALE = (0.9 * SILHOUETTE) / 396;
const GAP = (8 * CELL) / 64;

test('the cell and the art have the size of the app, in the unit of the page', () => {
  const button = valuesOf(BASE, '.cb-mic-button');
  assert.equal(dp(button.width), CELL);
  assert.equal(dp(button.height), CELL);
  assert.equal(dp(valuesOf(BASE, '.cb-mic-art').width), CELL * 0.9);
  assert.equal(valuesOf(BASE, '.cb-mic-art').overflow, 'visible', 'the glow is cut at the box of the art');
  assert.equal(valuesOf(BASE, '.cb-mic-art')['pointer-events'], 'none', 'the glow takes the taps of the controls beside it');
});

test('the cross and the check are at least 48 dp, stand one gap from the outline and at the height of the mic', () => {
  for (const selector of ['.cb-mic-cancel', '.cb-mic-send']) {
    const control = valuesOf(BASE, selector);
    assert.ok(dp(control.width) >= 48 && dp(control.height) >= 48, `${selector} is smaller than 48 dp`);
    assert.ok(Math.abs(dp(control.width) - 436 * MARK_SCALE) < 0.1, `${selector} does not draw its mark at the size of the app`);
  }
  // The mark's path starts 20 units inside its box, so the room of the microphone is the outline and both gaps less that.
  const room = SILHOUETTE + 2 * GAP - 2 * 20 * MARK_SCALE;
  for (const state of ['starting', 'recording', 'sending']) {
    const width = dp(valuesOf(BASE, `.cb-mic-button[data-state="${state}"]`).width);
    assert.ok(Math.abs(width - room) < 0.1, `${state}: the marks do not stand one gap from the outline`);
    // The outline is centred between the marks: its centre lies 36 units left of the centre of the art box.
    const shift = dp(valuesOf(BASE, `.cb-mic-button[data-state="${state}"] .cb-mic-art`).left?.replace('calc(50% + ', 'calc(').replace(/^calc\(([\d.]+) \* var\(--u, 1px\)\)$/, 'calc($1 * var(--u, 1px))'));
    assert.ok(Math.abs(shift - 36 * UNIT) < 0.1, `${state}: the outline is not centred between the marks`);
  }
  const root = valuesOf(BASE, '.mic-controls');
  assert.equal(root.display, 'grid');
  assert.equal(root['grid-template-columns'], '1fr auto 1fr');
  assert.equal(root['align-items'], 'center');
  assert.deepEqual([valuesOf(BASE, '.cb-mic-cancel')['grid-area'], valuesOf(BASE, '.cb-mic-cancel')['justify-self']], ['1 / 1', 'end']);
  assert.equal(valuesOf(BASE, '.cb-mic-button')['grid-area'], '1 / 2');
  assert.deepEqual([valuesOf(BASE, '.cb-mic-send')['grid-area'], valuesOf(BASE, '.cb-mic-send')['justify-self']], ['1 / 3', 'start']);
});

test('the cross and the check stand on the middle line of the outline, not of the cell', () => {
  // The outline's middle lies 12 units above the middle of the art box (TileArtRules.SILHOUETTE_CENTRE_Y).
  for (const selector of ['.cb-mic-cancel', '.cb-mic-send']) {
    assert.ok(Math.abs(dp(valuesOf(BASE, selector).top) + 12 * UNIT) < 0.01, `${selector} stands under the middle of the microphone`);
  }
});

test('a tap on the three controls is taken at once, and the pressed mark answers the finger', () => {
  for (const selector of ['.cb-mic-button', '.cb-mic-cancel', '.cb-mic-send']) {
    assert.equal(valuesOf(BASE, selector)['touch-action'], 'manipulation', `${selector} waits for a double tap`);
  }
  for (const selector of ['.cb-mic-cancel', '.cb-mic-send']) assert.equal(valuesOf(BASE, `${selector}:active .cb-mic-mark`).opacity, '0.7');
});

test('no box: the look of the site buttons is off the three controls at rest, pressed and disabled', () => {
  const pressed = ':active:not(:disabled):not([aria-disabled="true"])';
  for (const name of ['.cb-mic-button', '.cb-mic-cancel', '.cb-mic-send']) {
    const rest = valuesOf(BASE, name);
    assert.deepEqual([rest.background, rest.border, rest['box-shadow'], rest.padding], ['none', '0', 'none', '0'], name);
    // The rule names the element too, so it is stronger than the pressed rule of css/controls.css.
    const down = valuesOf(BASE, `button${name}${pressed}`);
    assert.deepEqual([down['box-shadow'], down.transform], ['none', 'none'], `${name} pressed`);
  }
  const off = valuesOf(BASE, 'button.cb-mic-button:disabled');
  assert.deepEqual([off.background, off.border], ['none', '0'], 'the disabled mic is drawn as a box');
  const card = valuesOf(BASE, '.mic-card');
  assert.deepEqual([card.background, card.border, card.padding], ['none', '0', '0'], 'the card of the mic is drawn as a box');
});

test('the status line is read out and not shown', () => {
  const line = valuesOf(BASE, '.cb-mic-status');
  assert.equal(line.position, 'absolute');
  assert.equal(line['clip-path'], 'inset(50%)');
  assert.equal(line.display, undefined);
});

test('the glow breathes at rest and pulses while a take is sent, at the speed and depth of the app', () => {
  assert.equal(valuesOf(BASE, '.cb-mic-button[data-state="idle"] .cb-mic-glow').animation, 'cb-mic-breathe 5500ms ease-in-out infinite');
  assert.equal(valuesOf(BASE, '.cb-mic-button[data-state="sending"] .cb-mic-glow').animation, 'cb-mic-send-pulse 3200ms linear infinite');
  assert.match(blockOf(CSS, '@keyframes cb-mic-breathe'), /50% \{ opacity: 0\.75; \}/);
  assert.match(blockOf(CSS, '@keyframes cb-mic-send-pulse'), /50% \{ opacity: 0\.6; \}/);
  assert.equal(valuesOf(BASE, '.cb-mic-glow').opacity, undefined, 'the sheet holds the strength the take level sets');
});

test('with reduced motion nothing moves and the glow keeps its full strength', () => {
  const block = blockOf(CSS, '@media (prefers-reduced-motion: reduce)');
  const glow = valuesOf(block, '.cb-mic-button[data-state] .cb-mic-glow');
  assert.deepEqual([glow.animation, glow.opacity], ['none', '1']);
  assert.equal(valuesOf(block, '.cb-mic-bar').transition, 'none');
});

test('with forced colours the glow is off, and a lit bar differs from a dark one', () => {
  const block = blockOf(CSS, '@media (forced-colors: active)');
  assert.equal(valuesOf(block, '.cb-mic-glow').display, 'none');
  assert.notEqual(valuesOf(block, '.cb-mic-bar').fill, valuesOf(block, '.cb-mic-seg[data-lit="true"] .cb-mic-bar').fill);
});

test('the halo and the body shades have a dark set for the system setting and for the chosen theme, and both are the same', () => {
  const chosen = valuesOf(BASE, ':root[data-theme="dark"] .mic-controls');
  const system = valuesOf(blockOf(CSS, '@media (prefers-color-scheme: dark)'), ':root:not([data-theme="light"]) .mic-controls');
  assert.deepEqual(chosen, system);
  assert.equal(chosen['--mic-halo'], 'var(--color-primary)');
  assert.equal(valuesOf(BASE, '.mic-controls')['--mic-halo'], 'color-mix(in srgb, var(--color-primary) 80%, black)');
});

test('each control has a focus ring', () => {
  for (const name of ['.cb-mic-button', '.cb-mic-cancel', '.cb-mic-send']) {
    assert.match(valuesOf(BASE, `button${name}:focus-visible`).outline ?? '', /^calc\(3 \* var\(--u, 1px\)\) solid var\(--color-accent\)$/);
  }
});
