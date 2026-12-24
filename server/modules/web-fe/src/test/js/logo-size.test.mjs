// The logo in the header and in the menu head: one picture at one size, higher than its rows, which keep their height. The sizes are
// worked out here from the sheets that index.html links, in units (one unit is one dp of the app).
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');
const HTML = read('index.html');
const HEADER = HTML.slice(HTML.indexOf('<header'), HTML.indexOf('</header>'));
const HEAD = HTML.slice(HTML.indexOf('<div class="nav-head">'), HTML.indexOf('<div class="nav-rule"'));
const SHEETS = [...HTML.matchAll(/<link rel="stylesheet" href="([^"]+)">/g)].map((match) => match[1]).filter((path) => path !== 'css/tokens.css');

// The picture: its size, the empty edges above and below the drawn part and the height of the capitals, in its own units.
const ART = { width: 1536, height: 640, above: 146, below: 110, capitals: 132 };
const DRAWN = ART.height - ART.above - ART.below;
// The drawn part and the height of the capitals under it fill the row.
const LOGO = (48 * ART.height) / (DRAWN + ART.capitals);
// The shared metrics, in units. screen-scale.test.mjs and test_screen_scale.py hold the sheets to these numbers.
const TOKENS = { '--touch-target-min': 48, '--space-xs': 4, '--space-s': 8, '--space-m': 12, '--space-l': 16, '--space-xl': 32 };

// Every rule of the linked sheets in order: the query it stands under ('' for none), its selectors and its declarations.
function rulesOf(css) {
  const out = [];
  const flat = css.replace(/\/\*[\s\S]*?\*\//g, '');
  const walk = (text, query) => {
    for (let at = 0; ;) {
      const open = text.indexOf('{', at);
      if (open < 0) return;
      let close = open;
      for (let depth = 0; close < text.length; close += 1) {
        if (text[close] === '{') depth += 1;
        if (text[close] === '}' && (depth -= 1) === 0) break;
      }
      const head = text.slice(at, open).trim().replace(/\s+/g, ' ');
      const inner = text.slice(open + 1, close);
      if (head.startsWith('@media')) walk(inner, head);
      else out.push({ query, selectors: head.split(',').map((one) => one.trim()), values: valuesOf(inner) });
      at = close + 1;
    }
  };
  walk(flat, '');
  return out;
}
function valuesOf(text) {
  const out = {};
  for (const line of text.split(';')) {
    const colon = line.indexOf(':');
    if (colon > 0) out[line.slice(0, colon).trim()] = line.slice(colon + 1).replace(/\s+/g, ' ').trim();
  }
  return out;
}
const RULES = SHEETS.flatMap((path) => rulesOf(read(path)));

// The value of a property for one selector: the last rule wins, over the rules outside a query and the ones of the query.
function value(selector, property, query = '') {
  let found;
  for (const rule of RULES) {
    if (rule.query !== '' && rule.query !== query) continue;
    if (rule.selectors.includes(selector) && property in rule.values) found = rule.values[property];
  }
  return found;
}

// A length in units: a token, or a count of units as a number or a fraction. Anything else is no known length.
function units(text) {
  const token = /^var\((--[a-z-]+)\)$/.exec(text ?? '');
  if (token) return TOKENS[token[1]] ?? NaN;
  const count = /^calc\(([\d.]+)(?: \* ([\d.]+) \/ ([\d.]+))? \* var\(--u, 1px\)\)$/.exec(text ?? '');
  return count ? (Number(count[1]) * Number(count[2] ?? 1)) / Number(count[3] ?? 1) : NaN;
}
const near = (left, right, words) => assert.ok(Math.abs(left - right) < 0.001, `${words}: ${left}, expected ${right}`);

// Every rule that gives a height to a selector, with its query, so that no width gets a height of its own.
const heightsOf = (selector) => RULES.filter((rule) => rule.selectors.includes(selector))
  .flatMap((rule) => ['height', 'min-height', 'max-height'].filter((name) => name in rule.values).map((name) => `${rule.query}${name}: ${rule.values[name]}`));

// The height of the logo as the sheets give it, and a part of the picture at that height.
const logoOf = () => units(value('.brand-logo', 'height'));
const part = (count) => (count * logoOf()) / ART.height;
// How far the header moves its logo up, from the share of its own height that the rule names.
const riseOf = () => (Number(/^translateY\(-([\d.]+)%\)$/.exec(value('.brand .brand-logo', 'transform') ?? '')?.[1]) / 100) * logoOf();

test('the logo is 59.53 units high, twice the height it had, at every width', () => {
  near(logoOf(), LOGO, 'css/site.css: the height of .brand-logo');
  assert.ok(part(DRAWN) > 1.9 * (30 * DRAWN) / ART.height, 'the drawn part is not about twice as high as it was');
  assert.equal(value('.brand-logo', 'width'), 'auto', 'css/site.css: the logo is stretched');
  assert.equal(heightsOf('.brand-logo').length, 1, 'the logo has a second height');
});

test('the header row is one touch target high at every width, as before the larger logo', () => {
  assert.deepEqual(heightsOf('.menu-button'), ['height: var(--touch-target-min)', 'min-height: var(--touch-target-min)'], 'the menu button gives the row another height');
  assert.deepEqual(heightsOf('.brand'), ['height: var(--touch-target-min)'], 'the logo link gives the row another height');
  assert.equal(value('.brand', 'position'), 'absolute', 'the logo link pushes the row');
  assert.deepEqual(heightsOf('.site-header'), [], 'the header has a height of its own');
  assert.deepEqual(RULES.filter((rule) => rule.selectors.includes('.site-header') && 'padding' in rule.values).map((rule) => rule.values.padding), ['var(--space-l) 0 0']);
});

test('the drawn part starts at the top of the header row and only the empty edge reaches over it', () => {
  near(riseOf(), part(ART.above), 'css/site.css: the logo of the header is not moved up by its empty edge');
  assert.ok(riseOf() <= TOKENS['--space-l'], 'the logo reaches out of the top of the page');
  assert.ok(logoOf() - riseOf() <= TOKENS['--touch-target-min'], 'the logo reaches over the rule under the header');
  for (const selector of ['.brand', '.site-header']) assert.equal(value(selector, 'overflow'), undefined, `${selector} cuts the logo`);
});

test('the logo keeps the empty space of the style guide in the header and touches no button', () => {
  const capitals = part(ART.capitals) - 0.001;
  assert.ok(TOKENS['--space-l'] >= capitals, 'the space above the logo is less than the height of the capitals');
  const below = TOKENS['--touch-target-min'] - (logoOf() - riseOf()) + part(ART.below);
  assert.ok(below >= capitals, `the space from the logo to the rule is ${below}, less than the capitals ${capitals}`);
  for (const width of [320, 360, 1280]) {
    const free = width / 2 - (logoOf() * ART.width) / ART.height / 2 - TOKENS['--space-l'] - TOKENS['--touch-target-min'];
    assert.ok(free >= capitals, `at ${width} the logo is ${free} from the menu button`);
  }
});

test('the menu head keeps its height, and the drawn part of the logo stays inside it and off the name', () => {
  assert.deepEqual(heightsOf('.nav-logo'), ['height: var(--space-xl)'], 'the box of the menu logo is not one XL step high');
  assert.equal(value('.nav-logo', 'display'), 'flex');
  assert.equal(value('.nav-logo', 'align-items'), 'center', 'the logo does not reach over its box by the same part above and below');
  for (const selector of ['.nav-logo', '.nav-head']) assert.equal(value(selector, 'overflow'), undefined, `${selector} cuts the logo`);
  assert.deepEqual(heightsOf('.nav-head'), [], 'the menu head has a height of its own');
  const box = units(value('.nav-logo', 'height'));
  const wide = '@media (min-width: 640px) and (orientation: landscape)';
  for (const [query, pad, high] of [['', 'var(--space-l)', 64], [wide, 'var(--space-m) var(--space-l)', 56]]) {
    assert.equal(value('.nav-head', 'padding', query), pad, 'the padding of the menu head changed');
    const above = units(pad.split(' ')[0]);
    near(2 * above + box, high, 'the height of the menu head without a person');
    const top = above + (box - logoOf()) / 2 + part(ART.above);
    assert.ok(top >= 0 && top + part(DRAWN) <= high, 'the drawn part of the logo leaves the menu head');
    // The name stands closer than the capitals are high: the larger logo was chosen over the space, and the head stays.
    const name = above + box + units(value('.site-who:not(:empty)', 'padding-top'));
    assert.ok(name - (top + part(DRAWN)) >= 4, 'the drawn part of the logo reaches the name of the person');
  }
});

const picturesOf = (markup) => [...markup.matchAll(/<img[^>]*>/g)].map((match) => match[0]);

test('the menu head shows the pictures of the header, with no icon and no typed word', () => {
  assert.deepEqual(picturesOf(HEAD), picturesOf(HEADER), 'index.html: the menu head does not hold the pictures of the header');
  assert.equal(picturesOf(HEAD).length, 2, 'index.html: the menu head does not hold one logo pair');
  assert.match(HEAD, /^<div class="nav-head"><span class="nav-logo"><img[^>]*><img[^>]*><\/span><div class="nav-person">/, 'index.html: the logo is not the first part of the menu head');
  assert.equal(HEAD.replace(/<[^>]*>/g, '').trim(), 'Signed in on this browser', 'index.html: the menu head holds a typed word');
});

test('in the menu the picture blends with the surface, so its filled ground is not seen as a box', () => {
  const blends = RULES.filter((rule) => 'mix-blend-mode' in rule.values).map((rule) => [rule.query, rule.selectors.join(', '), rule.values['mix-blend-mode']]);
  assert.deepEqual(blends.filter(([, selector]) => selector.includes('brand-logo')), [
    ['', '.nav-logo .brand-logo-light', 'multiply'],
    ['', '.nav-logo .brand-logo-dark', 'lighten'],
  ], 'css/site.css: white falls away by multiply, near-black by lighten, for every scheme and theme and in the menu alone');
  assert.equal(value('.nav-panel', 'background'), 'var(--color-surface)', 'the ground under the picture is not the surface');
  for (const selector of ['.nav-head', '.nav-logo']) {
    for (const property of ['background', 'isolation', 'z-index', 'opacity', 'transform', 'filter']) {
      assert.equal(value(selector, property), undefined, `${selector} has ${property}, so the picture may not blend with the panel`);
    }
  }
});

// The pictures of some markup that show for a scheme of the system and a theme of the page (null for none).
function shown(markup, scheme, theme) {
  const states = [':root' + (theme === null ? '' : `[data-theme="${theme}"]`)];
  const holds = (selector, name) => {
    if (selector === '.' + name) return true;
    if (selector === ':root:not([data-theme="light"]) .' + name) return theme !== 'light';
    return selector === states[0] + ' .' + name;
  };
  return picturesOf(markup).filter((picture) => {
    let display = 'inline';
    let weight = -1;
    for (const name of /class="([^"]*)"/.exec(picture)[1].split(' ')) {
      for (const rule of RULES) {
        if (!('display' in rule.values)) continue;
        if (rule.query !== '' && !(rule.query === '@media (prefers-color-scheme: dark)' && scheme === 'dark')) continue;
        for (const selector of rule.selectors.filter((one) => holds(one, name))) {
          const own = selector.startsWith(':root') ? 1 : 0;
          if (own >= weight) { weight = own; display = rule.values.display; }
        }
      }
    }
    return display !== 'none';
  }).map((picture) => /src="([^"]*)"/.exec(picture)[1]);
}

test('the header and the menu show the dark picture in the dark and the light one in the light', () => {
  for (const [place, markup] of [['header', HEADER], ['menu head', HEAD]]) {
    for (const [scheme, theme, want] of [['light', null, 'light'], ['dark', null, 'dark'], ['light', 'dark', 'dark'], ['dark', 'light', 'light'], ['dark', 'dark', 'dark'], ['light', 'light', 'light']]) {
      assert.deepEqual(shown(markup, scheme, theme), [`img/breaker-logo-${want}.svg`], `the ${place} with the system ${scheme} and the theme ${theme}`);
    }
  }
});
