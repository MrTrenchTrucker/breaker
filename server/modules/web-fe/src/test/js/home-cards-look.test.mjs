// The look of the Home cards against the app's Home. The sizes are the app's dp (HomeGeometry.kt, ScreenRenderer.kt,
// BoxLook.kt, ControlsGeometry.kt, tokens.kt); one dp is var(--u), which css/screen-scale.css sets. The rules are read
// from the served sheet as text.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const SHELL = readFileSync(new URL('css/home-shell-look.css', WEB), 'utf8');
const SITE = readFileSync(new URL('css/site.css', WEB), 'utf8');

// The declarations of every rule outside an @media block whose selector list holds the selector, later ones last.
function declarations(css, selector) {
  const bare = css.replace(/\/\*[\s\S]*?\*\//g, '').replace(/@media[^{]*\{(?:[^{}]*\{[^{}]*\})*\s*\}/g, '');
  const out = {};
  for (const chunk of bare.split('}')) {
    const brace = chunk.lastIndexOf('{');
    if (brace < 0 || !chunk.slice(0, brace).split(',').map((s) => s.trim()).includes(selector)) continue;
    for (const line of chunk.slice(brace + 1).split(';')) {
      const colon = line.indexOf(':');
      if (colon > 0) out[line.slice(0, colon).trim()] = line.slice(colon + 1).replace(/\s+/g, ' ').trim();
    }
  }
  return out;
}
function assertRule(selector, expected) {
  const found = declarations(SHELL, selector);
  for (const [property, value] of Object.entries(expected)) {
    assert.equal(found[property], value, `css/home-shell-look.css: ${selector} { ${property} }`);
  }
}

test('Home is one centred column of 480 dp at most', () => {
  assertRule('#view-home', { 'max-width': 'calc(480 * var(--u))', margin: '0 auto' });
  for (const css of [SHELL, SITE]) {
    assert.equal(/#view-home[^{}]*\{[^}]*grid/.test(css), false, 'Home is laid out in more than one column');
  }
});

test('the status card is a flat surface panel with the accent bar at its left and square corners', () => {
  assertRule('.status-card', {
    background: 'var(--color-surface)',
    'border-left': 'calc(4 * var(--u)) solid var(--color-accent)',
    padding: 'var(--space-l) var(--space-l) var(--space-l) var(--space-m)',
    gap: 'var(--space-s)',
    margin: '0 0 var(--space-xl)',
  });
  assert.equal('border-radius' in declarations(SHELL, '.status-card'), false, 'the status card has round corners');
});

test('the titles are the display text of the app: 22 dp, normal weight, with no tracking', () => {
  for (const selector of ['.status-title', '.talk-title']) {
    assertRule(selector, { 'font-size': '1.375rem', 'font-weight': '400', 'letter-spacing': '0' });
  }
  assertRule('.home-app', { 'font-size': '1.125rem' });
  assertRule('.status-title', { 'min-height': 'var(--touch-target-min)' });
});

test('a status row is two equal halves, the value in the right one, its square at the top', () => {
  assertRule('.status-row', { display: 'flex', 'align-items': 'flex-start' });
  for (const selector of ['.status-label', '.status-cell']) assertRule(selector, { flex: '1 1 0', 'min-width': '0' });
  assertRule('.status-cell', { 'align-items': 'flex-start' });
  assertRule('.status-dash', { flex: 'none', background: 'var(--color-accent)' });
  assertRule('.status-dash.is-off', { background: 'var(--color-text-muted)' });
  assertRule('.status-row.is-waiting', { visibility: 'hidden' });
});

test('a hidden status row keeps its place, so the mic stays where it is when the answer comes', () => {
  const kept = declarations(SHELL, '.status-row[hidden] + .status-row')['margin-top'];
  // One line of the row and one gap of the card, in the type size of the row, so it also fits with large text.
  assert.equal(kept, 'calc(1.33em + var(--space-s))');
  assertRule('.home-app', { 'line-height': '1.33' });
  assertRule('.status-card', { gap: 'var(--space-s)' });
  assert.equal('font-size' in declarations(SHELL, '.status-row'), false, 'the row has a type size of its own');
  const html = readFileSync(new URL('index.html', WEB), 'utf8');
  assert.match(html, /id="speech-row" hidden>.*<\/div>\n<div class="status-row"><span class="status-label">Server</, 'no row stands right under the speech row');
});

test('the talk words are at the left, and the line under them is muted', () => {
  assertRule('.talk', { margin: 'var(--space-s) 0 var(--space-l)' });
  assertRule('.talk-line', { margin: '0', color: 'var(--color-text-muted)' });
  assert.equal(/text-align\s*:\s*center/.test(SHELL), false, 'css/home-shell-look.css centres a text');
});

test('the transcript card is a surface box in the accent outline, with a muted heading, time and empty line', () => {
  assertRule('.transcript-card', {
    background: 'var(--color-surface)',
    border: 'var(--stroke) solid var(--color-accent)',
    padding: 'calc(var(--space-l) - var(--stroke))',
    gap: 'var(--space-s)',
  });
  assertRule('.transcript-title', { 'font-family': 'var(--font-body)', 'font-size': '1.125rem', 'font-weight': '400', color: 'var(--color-text-muted)' });
  assertRule('.transcript-time', { color: 'var(--color-text-muted)' });
  assertRule('.transcript-text.is-empty', { color: 'var(--color-text-muted)' });
  assertRule('.transcript-text', { 'overflow-wrap': 'anywhere' });
});

test('Copy is the raised button of the app: 113.33 by 48 dp, its 4 dp lip inside', () => {
  assertRule('.transcript-card .button-primary', {
    'min-width': 'calc(113.33 * var(--u))',
    'min-height': 'var(--touch-target-min)',
    'font-weight': '400',
    'box-shadow': 'inset 0 calc(-4 * var(--u)) 0 0 color-mix(in srgb, var(--color-primary) 65%, black), '
      + 'inset 0 calc(2 * var(--u)) 0 0 color-mix(in srgb, var(--color-primary) 70%, white)',
  });
});

test('the notice line is plain text right under the card', () => {
  assertRule('.home-notice', { margin: '0', color: 'var(--color-text)' });
});

test('the three stripes have the spans of the app, cut at the page gutter, the middle one in the soft shade', () => {
  assertRule('.stripes', { overflow: 'hidden', 'pointer-events': 'none' });
  assertRule('.stripes .stripe', { height: 'calc(6.67 * var(--u))', 'margin-bottom': 'calc(5.33 * var(--u))', transform: 'skewX(-12deg)', background: 'var(--color-primary)' });
  assertRule('.stripes .stripe-1', { width: 'calc(200 * var(--u))', 'margin-left': 'calc(-1 * var(--space-l))' });
  assertRule('.stripes .stripe-2', { width: 'calc(260 * var(--u))', 'margin-left': 'calc(26.67 * var(--u) - var(--space-l))', background: 'var(--stripe-soft)' });
  assertRule('.stripes .stripe-3', { width: 'calc(146.67 * var(--u))', 'margin-left': 'calc(-1 * var(--space-l))' });
  assert.equal(SHELL.includes('stripe-4'), false, 'a fourth stripe is drawn');
  assertRule('.stripes', { '--stripe-soft': 'color-mix(in srgb, var(--color-primary) 30%, white)' });
  assert.equal((SHELL.match(/--stripe-soft: color-mix\(in srgb, var\(--color-primary\) 70%, black\)/g) || []).length, 2,
    'the dark soft shade is not set for both the dark scheme and the dark theme');
});

test('site.css holds no rule of the Home cards, none of the microphone and no hero', () => {
  const bare = SITE.replace(/\/\*[\s\S]*?\*\//g, '');
  for (const name of ['.hero', '.status-card', '.status-row', '.status-dash', '.transcript-', '.stripe', '.tap-hint', '.cb-mic']) {
    assert.equal(bare.includes(name), false, `css/site.css: a rule for ${name} is left`);
  }
});
