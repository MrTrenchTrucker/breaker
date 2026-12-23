import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';

// The look of the website chrome against the app's title bar. The header bar is the app's row of one touch size under a
// gap of 16; its accent rule is the app's rule in the stroke width and the accent colour; the Get the App title is the app's
// italic display title. The rules are read from css/chrome-look.css and the markup from index.html; the menu row tests
// read every sheet that index.html links.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');
const CHROME_PATH = 'css/chrome-look.css';
const chromeExists = existsSync(new URL(CHROME_PATH, WEB));
const CHROME = chromeExists ? read(CHROME_PATH).replace(/\/\*[\s\S]*?\*\//g, '') : '';

test('the header bar is the app row under its gap of 16, and the menu button gives the row its touch size', () => {
  assert.ok(chromeExists, 'css/chrome-look.css is missing');
  assert.match(CHROME, /\.site-header\s*\{[^}]*padding:\s*var\(--space-l\) 0 0;/,
    'css/chrome-look.css: .site-header padding is not var(--space-l) 0 0');
  assert.match(read('css/site.css'), /\.menu-button\s*\{[^}]*\n  height:\s*var\(--touch-target-min\)/,
    'css/site.css: .menu-button height is not the touch size');
});

test('the header accent rule is the app rule in the stroke width and the accent colour token', () => {
  assert.ok(chromeExists, 'css/chrome-look.css is missing');
  assert.match(CHROME, /\.site-header\s*\{[^}]*border-bottom:\s*var\(--stroke\) solid var\(--color-accent\)/,
    'css/chrome-look.css: .site-header border-bottom is not var(--stroke) solid var(--color-accent)');
});

test('the Get the App page title is set in italic, as the app title is', () => {
  assert.ok(chromeExists, 'css/chrome-look.css is missing');
  assert.match(CHROME, /#view-download\s*>\s*h1\s*\{[^}]*font-style:\s*italic/,
    'css/chrome-look.css: #view-download > h1 does not set font-style: italic');
  const html = read('index.html');
  assert.ok(html.indexOf('id="view-download"') >= 0 && html.indexOf('<h1>Get the App</h1>') > html.indexOf('id="view-download"'),
    'index.html: the Get the App title is not inside the view-download section');
});

test('the chrome sheet is linked once in the head, after the controls sheet', () => {
  const lines = read('index.html').split('\n');
  const controls = lines.findIndex((line) => line === '<link rel="stylesheet" href="css/controls.css">');
  const chrome = lines.findIndex((line) => line === '<link rel="stylesheet" href="css/chrome-look.css">');
  assert.ok(controls >= 0, 'index.html: the controls.css link line is missing');
  assert.ok(chrome > controls, 'index.html: the chrome-look.css link is not after the controls.css link');
  assert.equal(lines.filter((line) => line === '<link rel="stylesheet" href="css/chrome-look.css">').length, 1,
    'index.html: the chrome-look.css link is not there exactly once');
});

test('every colour in the chrome sheet is a colour token and no literal colour is written', () => {
  assert.ok(chromeExists, 'css/chrome-look.css is missing');
  const colours = CHROME.match(/(?:^|[;{\s])(?:background|color|border-color|border-bottom|border-top|border-left|border-right|border)\s*:[^;}]*/g) || [];
  assert.ok(colours.length > 0, 'css/chrome-look.css: no colour declaration is read');
  for (const decl of colours) {
    assert.ok(!/#[0-9a-fA-F]{3,8}\b|\b(rgb|rgba|hsl|hsla)\(/.test(decl), 'css/chrome-look.css: a literal colour is written: ' + decl.trim());
    if (/(^|\s)(?:solid|dashed|dotted)\s/.test(decl)) {
      assert.match(decl, /var\(--color-[a-z-]+\)/, 'css/chrome-look.css: a border colour is not a colour token: ' + decl.trim());
    }
  }
});

// The menu rows. A row that is a button takes the base button look of css/controls.css, and a row that is a link does
// not. The tests resolve both rows over every sheet of index.html, in link order, by selector match, specificity and
// order, and compare the results. Rules inside an at-rule block are left out.

// What a link has for a property that no rule sets: the CSS initial value, inherit for an inherited property, and the
// browser's own pointer over a link.
const UNSET = {
  'box-shadow': 'none', transform: 'none', 'justify-content': 'normal', 'border-radius': '0', margin: '0',
  'font-weight': 'inherit', 'line-height': 'inherit', cursor: 'pointer',
};

const ROW_PARENTS = [
  { tag: 'html', classes: [], attrs: {}, states: [':root'] },
  { tag: 'body', classes: [], attrs: {} },
  { tag: 'nav', id: 'site-nav', classes: ['site-nav', 'site-nav-open'], attrs: {} },
  { tag: 'div', classes: ['nav-panel'], attrs: {} },
  { tag: 'div', classes: ['nav-items'], attrs: {} },
];
const BUTTON_ROWS = [...read('index.html').matchAll(/<button id="([^"]+)" class="nav-row"/g)]
  .map((row) => ({ tag: 'button', id: row[1], classes: ['nav-row'], attrs: { type: 'button' } }));
const LINK_ROW = { tag: 'a', id: 'nav-history', classes: [], attrs: { href: '#history' } };

// The rules of one sheet outside at-rule blocks, one entry for each selector.
function plainRules(css) {
  const rules = [];
  const flat = css.replace(/\/\*[\s\S]*?\*\//g, '');
  let start = 0;
  let open = -1;
  let depth = 0;
  for (let i = 0; i < flat.length; i += 1) {
    if (flat[i] === '{') {
      if (depth === 0) open = i;
      depth += 1;
    } else if (flat[i] === '}') {
      depth -= 1;
      if (depth > 0) continue;
      const head = flat.slice(start, open).trim();
      if (!head.startsWith('@')) {
        for (const selector of head.split(',')) rules.push({ selector: selector.trim(), body: flat.slice(open + 1, i) });
      }
      start = i + 1;
    }
  }
  return rules;
}

const PART = /:not\(([^)]*)\)|::?[a-z-]+(?:\([^)]*\))?|\[([a-z-]+)(?:="([^"]*)")?\]|#[\w-]+|\.[\w-]+|\*|[a-z][a-z0-9]*/g;

// The specificity of one compound selector on an element in the given states, or null when it does not match.
function compound(text, element, states) {
  let weight = [0, 0, 0];
  const add = (more) => { weight = weight.map((value, i) => value + more[i]); };
  for (const [part, not, attr, value] of text.matchAll(PART)) {
    if (not !== undefined) {
      if (compound(not, element, states) !== null) return null;
      add(not.startsWith('#') ? [1, 0, 0] : /^[.[:]/.test(not) ? [0, 1, 0] : [0, 0, 1]);
    } else if (attr !== undefined) {
      if (!(attr in element.attrs) || (value !== undefined && element.attrs[attr] !== value)) return null;
      add([0, 1, 0]);
    } else if (part[0] === ':') {
      if (!states.includes(part)) return null;
      add([0, 1, 0]);
    } else if (part[0] === '#') {
      if (element.id !== part.slice(1)) return null;
      add([1, 0, 0]);
    } else if (part[0] === '.') {
      if (!element.classes.includes(part.slice(1))) return null;
      add([0, 1, 0]);
    } else if (part !== '*') {
      if (element.tag !== part) return null;
      add([0, 0, 1]);
    }
  }
  return weight;
}

// The specificity of a whole selector on a menu row, or null. A child step is read as a descendant step; a sibling
// step is not a menu row rule and does not match.
function matchRow(selector, element, states, theme) {
  if (/[+~]/.test(selector)) return null;
  const steps = selector.replace(/>/g, ' ').trim().split(/\s+/);
  const total = compound(steps.pop(), element, states);
  if (total === null) return null;
  let parent = ROW_PARENTS.length - 1;
  while (steps.length > 0) {
    const step = steps.pop();
    let found = null;
    for (; parent >= 0 && found === null; parent -= 1) {
      const { attrs, states: held = [], ...rest } = ROW_PARENTS[parent];
      found = compound(step, { ...rest, attrs: held.includes(':root') ? { 'data-theme': theme } : attrs }, held);
    }
    if (found === null) return null;
    found.forEach((value, i) => { total[i] += value; });
  }
  return total;
}

// css/tokens.css holds custom properties only and lives in another module, so it is left out.
const PAGE_RULES = [...read('index.html').matchAll(/<link rel="stylesheet" href="([^"]+)">/g)]
  .map((link) => link[1]).filter((path) => path !== 'css/tokens.css').flatMap((path) => plainRules(read(path)));

// The declarations that win on a row, by property.
function winners(element, states, theme = 'light') {
  const won = new Map();
  for (const { selector, body } of PAGE_RULES) {
    const weight = matchRow(selector, element, states, theme);
    if (weight === null) continue;
    for (const text of body.split(';')) {
      const colon = text.indexOf(':');
      if (colon < 0) continue;
      const property = text.slice(0, colon).trim();
      const held = won.get(property);
      const lower = held !== undefined && (weight[0] - held.weight[0] || weight[1] - held.weight[1] || weight[2] - held.weight[2]) < 0;
      if (!lower) won.set(property, { weight, value: text.slice(colon + 1).replace(/\s+/g, ' ').trim() });
    }
  }
  return won;
}

// Every property that a rule sets on a button row or on the link row, where the two rows end up with another value.
// Each button row is read, in the light and in the dark theme.
function differences(states) {
  const valueOf = (won, property) => won.get(property)?.value ?? UNSET[property];
  return ['light', 'dark'].flatMap((theme) => BUTTON_ROWS.flatMap((row) => {
    const button = winners(row, states, theme);
    const link = winners(LINK_ROW, states, theme);
    return [...new Set([...button.keys(), ...link.keys()])]
      .filter((property) => valueOf(button, property) !== valueOf(link, property))
      .map((property) => `${row.id}, ${theme}, ${property}: button row ${valueOf(button, property)}, link row ${valueOf(link, property)}`);
  }));
}

test('a menu row that is a button has the look of a menu link at rest', () => {
  assert.ok(BUTTON_ROWS.length > 0, 'index.html: no button with the nav-row class is read');
  assert.deepEqual(differences([]), []);
});

test('a menu row that is a button has the look of a menu link under the pointer', () => {
  assert.notEqual(winners(LINK_ROW, [':hover']).get('color').value, winners(LINK_ROW, []).get('color').value,
    'css/site.css: the hover rule of the menu links is not read');
  assert.deepEqual(differences([':hover']), []);
});

test('a menu row that is a button has the look of a menu link while it is pressed', () => {
  assert.deepEqual(differences([':active']), []);
  assert.deepEqual(differences([':hover', ':active']), []);
});

test('a menu row that is a button keeps the focus outline of the buttons', () => {
  const plain = { tag: 'button', classes: [], attrs: { type: 'button' } };
  const outlines = (element, theme) => [...winners(element, [':focus-visible'], theme)]
    .filter(([property]) => property.startsWith('outline')).map(([property, held]) => property + ': ' + held.value).sort();
  assert.ok(outlines(plain, 'light').some((text) => /^outline: \d+px solid var\(--color-[a-z-]+\)$/.test(text)),
    'css/controls.css: the focus outline of the buttons is not read');
  for (const theme of ['light', 'dark']) {
    // The rows fill a list that cuts what stands out of it, so their ring lies inside; the ring itself is the same.
    const inside = outlines(plain, theme).map((text) => text.replace(/^outline-offset: .*$/, 'outline-offset: -3px'));
    for (const row of BUTTON_ROWS) assert.deepEqual(outlines(row, theme), inside, row.id + ', ' + theme);
  }
});

test('the menu button stays flat and in its place while it is pressed', () => {
  const button = { tag: 'button', classes: ['menu-button'], attrs: { type: 'button' } };
  for (const states of [[':active'], [':hover', ':active']]) {
    const look = winners(button, states);
    assert.equal(look.get('box-shadow').value, 'none', 'a pressed menu button draws a square round its lines');
    assert.equal(look.get('transform')?.value, 'none', 'a pressed menu button moves its lines');
  }
});
