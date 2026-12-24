import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';

// The look of the shared drop-down, css/select-look.css: a large arrow set in from the edge, room for it beside the
// text, the field look of the site, a focus ring and a disabled look. These tests read the text of the sheet; which rule
// wins on a page is seen only in a browser.

const SHEET = new URL('../../main/resources/web/css/select-look.css', import.meta.url);
const BASE = 'select.select-field';

const sheetText = () => (existsSync(SHEET) ? readFileSync(SHEET, 'utf8').replace(/\/\*[\s\S]*?\*\//g, '') : '');

// Each selector with its declarations. The sheet has no nested rule.
function rulesOf(css) {
  return css.split('}').filter((chunk) => chunk.includes('{')).map((chunk) => {
    const [head, body] = chunk.split('{');
    const declarations = new Map();
    for (const text of body.split(';')) {
      const colon = text.indexOf(':');
      if (colon > 0) declarations.set(text.slice(0, colon).trim(), text.slice(colon + 1).trim().replace(/\s+/g, ' '));
    }
    return { selectors: head.split(',').map((selector) => selector.trim()), declarations };
  });
}

function valueOf(selector, property) {
  const rule = rulesOf(sheetText()).find((r) => r.selectors.includes(selector) && r.declarations.has(property));
  return rule?.declarations.get(property);
}

// A list value split at the commas that stand outside of brackets.
function layers(value = '') {
  const out = [''];
  let depth = 0;
  for (const sign of value) {
    if (sign === '(') depth += 1;
    if (sign === ')') depth -= 1;
    if (sign === ',' && depth === 0) out.push('');
    else out[out.length - 1] += sign;
  }
  return out.map((layer) => layer.trim());
}

// A length as a count of the site's unit. In this sheet a length is a part of the token --space-l, which is 16 of those
// units: calc(0.5625 * var(--space-l)) is 9. Anything else is not a count.
const PART = /calc\((\d+(?:\.\d+)?) \* var\(--space-l\)\)/g;
const units = (value = '') => [...value.matchAll(PART)].map((match) => Number(match[1]) * 16);

// The arrow as it is drawn: for each picture of the background its kind, its width, height and distance from the
// right edge.
function pictures() {
  const images = layers(valueOf(BASE, 'background-image'));
  const sizes = layers(valueOf(BASE, 'background-size'));
  const places = layers(valueOf(BASE, 'background-position'));
  return images.map((image, i) => ({
    image,
    width: units(sizes[i])[0],
    height: units(sizes[i])[1],
    right: places[i]?.startsWith('right ') ? units(places[i])[0] : undefined,
  }));
}

const halves = () => pictures().filter((picture) => /^linear-gradient\(to top (left|right),/.test(picture.image));

test('sheet: every selector is one of the shared drop-down or of its label', () => {
  const selectors = rulesOf(sheetText()).flatMap((rule) => rule.selectors);
  assert.ok(selectors.length > 0, 'css/select-look.css is missing or empty');
  for (const selector of selectors) {
    assert.match(selector, /^(select\.select-field|\.select-label)(:[a-z-]+)?$/);
  }
});

test('arrow: the arrow of the browser is off and a filled triangle 18 by 11 stands in its place', () => {
  assert.equal(valueOf(BASE, 'appearance'), 'none');
  assert.equal(valueOf(BASE, 'background-repeat'), 'no-repeat');
  const [first, second] = halves();
  assert.equal(halves().length, 2, 'the triangle is two halves');
  assert.notEqual(first.image, second.image, 'one half for each side');
  assert.equal(first.width + second.width, 18);
  assert.equal(first.height, 11);
  assert.equal(second.height, 11);
  for (const half of halves()) assert.match(half.image, /transparent 50%, var\(--select-arrow\) 50%\)$/);
  assert.equal(valueOf(BASE, '--select-arrow'), 'var(--color-accent)');
});

test('arrow: it stands in the middle of its own field of 44, away from the edge, with a line to its left', () => {
  const [near, far] = halves().sort((a, b) => a.right - b.right);
  assert.equal(far.right, near.right + near.width, 'the two halves touch');
  assert.ok(near.right >= 12, 'at least 12 between the triangle and the outline: ' + near.right);
  assert.equal(near.right + far.right + far.width, 44, 'the triangle is in the middle of the field');
  const lines = pictures().filter((picture) => picture.right === 44);
  assert.equal(lines.length, 1, 'one line closes the field');
  assert.equal(lines[0].image, 'linear-gradient(var(--select-arrow), var(--select-arrow))');
});

test('text: the right padding keeps every name clear of the arrow and a long name ends in dots', () => {
  const padding = (valueOf(BASE, 'padding') ?? '').match(/calc\([^)]*\)\)|var\([^)]*\)/g) ?? [];
  assert.equal(padding.length, 4, 'top, right, bottom and left padding');
  assert.ok(units(padding[1])[0] >= 56, 'right padding: ' + padding[1]);
  assert.equal(valueOf(BASE, 'text-overflow'), 'ellipsis');
  assert.equal(valueOf(BASE, 'width'), '100%');
  assert.equal(valueOf(BASE, 'min-width'), '0');
});

test('field: the look of the site fields, from the tokens', () => {
  assert.equal(valueOf(BASE, 'background-color'), 'var(--color-surface)');
  assert.equal(valueOf(BASE, 'border'), 'var(--stroke) solid var(--color-accent)');
  assert.equal(valueOf(BASE, 'border-radius'), 'var(--radius)');
  assert.equal(valueOf(BASE, 'color'), 'var(--color-text)');
  assert.equal(valueOf(BASE, 'font-family'), 'var(--font-body)');
  assert.equal(valueOf(BASE, 'font-size'), '1rem');
  assert.equal(valueOf(BASE, 'min-height'), 'var(--touch-target-min)');
  assert.equal(valueOf(BASE, 'margin'), '0');
  assert.equal(valueOf(BASE, 'background'), undefined, 'the short form would wipe the arrow');
});

test('focus: a ring of 3 in the accent token', () => {
  assert.equal(valueOf(BASE + ':focus-visible', 'outline'), '3px solid var(--color-accent)');
});

test('disabled: muted words, outline and arrow', () => {
  const selector = BASE + ':disabled';
  assert.equal(valueOf(selector, 'color'), 'var(--color-text-muted)');
  assert.equal(valueOf(selector, 'border-color'), 'var(--color-text-muted)');
  assert.equal(valueOf(selector, '--select-arrow'), 'var(--color-text-muted)');
});

test('label: bold, in the text colour, on its own line', () => {
  assert.equal(valueOf('.select-label', 'display'), 'block');
  assert.equal(valueOf('.select-label', 'font-weight'), '700');
  assert.equal(valueOf('.select-label', 'color'), 'var(--color-text)');
});

test('sheet: every length is a part of a token, none a count of the unit', () => {
  const css = sheetText();
  assert.ok(css.length > 0, 'css/select-look.css is missing or empty');
  assert.doesNotMatch(css, /var\(--u\)/);
});

test('sheet: no colour of its own, no address and no important flag', () => {
  const css = sheetText();
  assert.ok(css.length > 0, 'css/select-look.css is missing or empty');
  assert.doesNotMatch(css, /#[0-9A-Fa-f]{3,8}\b|\b(rgba?|hsla?|hwb|lab|lch|color-mix)\(/, 'a colour literal');
  assert.doesNotMatch(css, /[:\s,](black|white|green|gray|grey|red)\b/, 'a named colour');
  assert.doesNotMatch(css, /url\(|data:|@import|!important/);
});

// `.admin-users > select` sets the whole background and is as strong as the rule of this sheet: linked later, it wipes
// the arrow.
test('page: the sheet is linked after the sheets of the fields it dresses and before the screen scale', () => {
  const page = readFileSync(new URL('../../main/resources/web/index.html', import.meta.url), 'utf8');
  const linked = [...page.matchAll(/<link rel="stylesheet" href="css\/([a-z-]+)\.css">/g)].map((match) => match[1]);
  const place = (name) => {
    assert.equal(linked.filter((sheet) => sheet === name).length, 1, 'one link of ' + name);
    return linked.indexOf(name);
  };
  const own = place('select-look');
  for (const earlier of ['admin-users-look', 'admin-tokens-look', 'admin-store-look']) {
    assert.ok(place(earlier) < own, 'linked after ' + earlier);
  }
  assert.ok(own < place('screen-scale'), 'linked before screen-scale');
});
