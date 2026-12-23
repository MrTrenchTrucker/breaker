// The pages beside Home: a length a page sheet gives in pixels is given again as the same count of units on an upright
// touch screen. The counts are compared with the pixels of the page sheets themselves, so a length that changes in one
// place only turns a test red.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';

const CSS = new URL('../../main/resources/web/css/', import.meta.url);
const SCALE = 'screen-scale.css';
const UPRIGHT = '(orientation: portrait) and (pointer: coarse)';
const ENABLED = ':where(:not(:disabled):not([aria-disabled="true"]))';

// Splits a selector list at the commas that stand outside brackets.
function selectorsOf(text) {
  const parts = [''];
  let depth = 0;
  for (const c of text) {
    if (c === '(') depth += 1;
    if (c === ')') depth -= 1;
    if (c === ',' && depth === 0) parts.push('');
    else parts[parts.length - 1] += c;
  }
  return parts.map((part) => part.trim());
}

// The rules of a sheet in order: the media query around the rule ('' for none), its selectors, its declarations.
function rulesOf(name) {
  const css = readFileSync(new URL(name, CSS), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '').replace(/\s+/g, ' ');
  const rules = [];
  let media = '';
  let selectors = null;
  let text = '';
  for (const c of css) {
    if (c === '{') {
      if (text.trim().startsWith('@media')) media = text.trim().slice(6).trim();
      else selectors = selectorsOf(text);
      text = '';
    } else if (c === '}') {
      if (selectors === null) media = '';
      else rules.push({ media, selectors, values: valuesOf(text) });
      selectors = null;
      text = '';
    } else text += c;
  }
  return rules;
}
function valuesOf(text) {
  const values = {};
  for (const line of text.split(';')) {
    const colon = line.indexOf(':');
    if (colon > 0) values[line.slice(0, colon).trim()] = line.slice(colon + 1).trim();
  }
  return values;
}

const RULES = new Map(readdirSync(CSS).filter((name) => name.endsWith('.css')).map((name) => [name, rulesOf(name)]));

// The last value a sheet gives the selector for the property in that media query.
function valueOf(name, selector, property, media = '') {
  const hits = RULES.get(name).filter((rule) => rule.media === media && rule.selectors.includes(selector) && property in rule.values);
  return hits.length ? hits[hits.length - 1].values[property] : undefined;
}
const scaled = (selector, property) => valueOf(SCALE, selector, property, UPRIGHT);
const inUnits = (value) => value.replace(/([\d.]+)px/g, 'calc($1 * var(--u))');

test('the focus ring keeps its width and its gap in units, over every sheet that draws one', () => {
  let rings = 0;
  for (const [name, rules] of RULES) {
    for (const rule of rules) {
      const ring = /^(\d+px) solid/.exec(rule.values.outline ?? '');
      if (!ring || !rule.selectors.every((selector) => selector.includes(':focus-visible'))) continue;
      rings += 1;
      assert.equal(scaled(':focus-visible', 'outline-width'), `${inUnits(ring[1])} !important`, `css/${SCALE}: the ring of css/${name}`);
      assert.equal(scaled(':focus-visible', 'outline-offset'), `${inUnits(rule.values['outline-offset'])} !important`, `css/${SCALE}: the ring gap of css/${name}`);
    }
  }
  assert.ok(rings >= 5, 'the scan finds the rings of the site, the buttons, the fields and the sign-in page');
});

test('every raised or outlined button gets its lip and its lit line in units, in the shades of css/controls.css', () => {
  let faces = 0;
  for (const rule of RULES.get('controls.css')) {
    const shadow = rule.values['box-shadow'] ?? '';
    if (!/ 0 4px 0 0 /.test(shadow)) continue;
    for (const selector of rule.selectors.filter((one) => /^\.(button|toggle)-[a-z]+$/.test(one))) {
      faces += 1;
      assert.equal(scaled(selector + ENABLED, 'box-shadow'), inUnits(shadow), `css/${SCALE}: the lip of ${selector}`);
    }
  }
  assert.equal(faces, 5, 'css/controls.css: the scan finds the raised, the outlined and the red faces');
});

test('the History buttons keep their floor and the notice its edge bar in units', () => {
  const button = '.history > div > .history-row > button';
  assert.equal(scaled(button, 'min-width'), inUnits(valueOf('history-look.css', button, 'min-width')));
  const bar = valueOf('history-look.css', '.history > div.history-notice', 'border-left').split(' ')[0];
  assert.equal(scaled('.history > div.history-notice', 'border-left-width'), inUnits(bar));
});

test('three History buttons at their floor stand in one row on the wide layout of an upright phone', () => {
  const floor = Number(/calc\(([\d.]+) \*/.exec(scaled('.history > div > .history-row > button', 'min-width') ?? '')?.[1]);
  const width = 980;
  const unit = width / 400;
  assert.ok((3 * floor + 2 * 8) * unit <= width - 2 * (16 + 16) * unit, `floor ${floor}`);
});

test('the sign-in page keeps its top and bottom lines in units', () => {
  for (const side of ['border-top', 'border-bottom']) {
    assert.equal(scaled('.signin', `${side}-width`), inUnits(valueOf('signin.css', '.signin', side).split(' ')[0]), side);
  }
});

test('the sign-in page takes its large look on a wide page only when the page is across or has a mouse', () => {
  const wide = RULES.get('signin.css').filter((rule) => /min-width: 640px/.test(rule.media)).map((rule) => rule.media);
  assert.ok(wide.length >= 2, 'css/signin.css: the large look is gone');
  for (const media of wide) {
    assert.equal(media, '(min-width: 640px) and (orientation: landscape), (min-width: 640px) and (pointer: fine)');
  }
});

test('the button of the store row gives way on a narrow page', () => {
  assert.equal(valueOf('admin-store-look.css', '.store-section > .store-row > button', 'flex'), '0 1 auto');
});
