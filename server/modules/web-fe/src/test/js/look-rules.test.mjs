import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

// File facts for the look of the website pages. The button look classes that the views set must have rules in
// css/controls.css, and the page must link that sheet after css/site.css. The rules are read from the sheet, and the
// classes from the source of the views, so a deleted rule or a misspelt class turns a named test red.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');

const CONTROLS = read('css/controls.css');
const SITE = read('css/site.css');
const LOOK_CLASSES = ['button-primary', 'button-outline', 'button-danger'];

// The views of the four pages (History, Settings, Devices and Get the app) and the module that mounts the Settings
// clear section, all read from their source.
const VIEWS = [
  'js/transcriptions-view.js',
  'js/clear-transcriptions-mount.js',
  'js/settings-view.js',
  'js/password-change-view.js',
  'js/devices-view.js',
  'js/download-view.js',
];

// The rules of a sheet: each selector of a rule with its declarations. Comments are removed first, and the selector
// is the text after the last brace before the declarations.
function rulesOf(css) {
  const flat = css.replace(/\/\*[\s\S]*?\*\//g, '');
  const rules = [];
  for (const chunk of flat.split('}')) {
    const brace = chunk.lastIndexOf('{');
    if (brace < 0) continue;
    rules.push({
      selectors: chunk.slice(0, brace).split(',').map((selector) => selector.trim()),
      body: chunk.slice(brace + 1),
    });
  }
  return rules;
}

// The sheet text with its comments removed.
function flatCss(css) {
  return css.replace(/\/\*[\s\S]*?\*\//g, '');
}

// The index of the brace that closes the brace opened at the given index.
function closeOf(text, open) {
  let depth = 0;
  for (let index = open; index < text.length; index += 1) {
    if (text[index] === '{') depth += 1;
    if (text[index] === '}') {
      depth -= 1;
      if (depth === 0) return index;
    }
  }
  return text.length;
}

// The text inside the braces of the first @media block whose query starts with the given text, or an empty string.
function mediaInside(css, query) {
  const flat = flatCss(css);
  const start = flat.indexOf(query);
  if (start < 0) return '';
  const open = flat.indexOf('{', start);
  return flat.slice(open + 1, closeOf(flat, open));
}

// The sheet text with every @media block removed, so that only the rules outside a media query are read from it.
function outsideMedia(css) {
  let text = flatCss(css);
  for (let start = text.indexOf('@media'); start >= 0; start = text.indexOf('@media')) {
    const open = text.indexOf('{', start);
    text = text.slice(0, start) + text.slice(closeOf(text, open) + 1);
  }
  return text;
}

// The value of one property in the first rule whose selector list names this selector, or undefined.
function valueOf(rules, selector, property) {
  const rule = rules.find((candidate) => candidate.selectors.includes(selector));
  if (!rule) return undefined;
  const declaration = rule.body.split(';').map((text) => text.trim()).find((text) => text.startsWith(property + ':'));
  return declaration === undefined ? undefined : declaration.slice(property.length + 1).trim();
}

// True when some rule names exactly this class as one of its selectors and its declarations set a background from a
// colour token. A pseudo-class rule of the same class does not count.
function classHasTokenBackground(css, name) {
  return rulesOf(css).some((rule) => rule.selectors.includes('.' + name)
    && /(^|[;\s{])background\s*:\s*var\(--color-/.test(rule.body));
}

test('controls.css gives the primary button class a background from the primary colour token', () => {
  assert.equal(classHasTokenBackground(CONTROLS, 'button-primary'), true,
    'controls.css: no rule for .button-primary sets background from var(--color-...)');
  assert.match(CONTROLS, /\.button-primary\s*,[\s\S]*?\{[^}]*background:\s*var\(--color-primary\)/,
    'controls.css: the .button-primary rule sets background: var(--color-primary)');
});

test('controls.css gives the outline button class a background from a colour token', () => {
  assert.equal(classHasTokenBackground(CONTROLS, 'button-outline'), true,
    'controls.css: no rule for .button-outline sets background from var(--color-...)');
});

test('controls.css gives the danger button class a background from the danger colour token', () => {
  assert.equal(classHasTokenBackground(CONTROLS, 'button-danger'), true,
    'controls.css: no rule for .button-danger sets background from var(--color-...)');
  assert.match(CONTROLS, /\.button-danger\s*\{[^}]*background:\s*var\(--color-danger\)/,
    'controls.css: the .button-danger rule sets background: var(--color-danger)');
});

test('the website page links controls.css after site.css', () => {
  const html = read('index.html');
  const site = html.indexOf('href="css/site.css"');
  const controls = html.indexOf('href="css/controls.css"');
  assert.ok(site >= 0, 'index.html: links css/site.css');
  assert.ok(controls > site, 'index.html: links css/controls.css after css/site.css');
});

test('the views of the four pages set only button look classes that controls.css defines', () => {
  const used = new Set();
  for (const view of VIEWS) {
    for (const match of read(view).matchAll(/\bbutton-[a-z]+\b/g)) used.add(match[0]);
  }
  assert.ok(used.has('button-danger'), 'the scan reads the views: button-danger is set by one of them');
  for (const name of used) {
    assert.ok(LOOK_CLASSES.includes(name), `a view sets the class ${name}, which is not a controls.css look class`);
    assert.ok(new RegExp('\\.' + name + '(?![\\w-])').test(CONTROLS), `controls.css has no rule for ${name}`);
  }
});

test('the header logo is the small height by default and the large height from the tablet width up', () => {
  const site = read('css/site.css');
  assert.equal(valueOf(rulesOf(outsideMedia(site)), '.brand-logo', 'height'), '2.25rem', 'css/site.css: the base .brand-logo rule is 2.25rem');
  assert.equal(valueOf(rulesOf(mediaInside(site, '@media (min-width: 640px)')), '.brand-logo', 'height'), '2.75rem', 'css/site.css: the 640px media rule sets .brand-logo to 2.75rem');
});

test('the hero logo width is a clamp from sixteen to twenty-eight rem and its height is automatic', () => {
  const rules = rulesOf(outsideMedia(read('css/site.css')));
  assert.equal(valueOf(rules, '.hero-logo', 'width'), 'clamp(16rem, 45vw, 28rem)', 'css/site.css: .hero-logo width is clamp(16rem, 45vw, 28rem)');
  assert.equal(valueOf(rules, '.hero-logo', 'height'), 'auto', 'css/site.css: .hero-logo height is auto');
});

test('the hero logo dark image shows under a dark scheme or the dark theme and hides otherwise', () => {
  const site = read('css/site.css');
  const outside = rulesOf(outsideMedia(site));
  const dark = rulesOf(mediaInside(site, '@media (prefers-color-scheme: dark)'));
  assert.equal(valueOf(outside, '.hero-logo-dark', 'display'), 'none', 'css/site.css: .hero-logo-dark is hidden by default');
  assert.equal(valueOf(dark, ':root:not([data-theme="light"]) .hero-logo-light', 'display'), 'none', 'css/site.css: the dark scheme hides .hero-logo-light');
  assert.equal(valueOf(dark, ':root:not([data-theme="light"]) .hero-logo-dark', 'display'), 'block', 'css/site.css: the dark scheme shows .hero-logo-dark');
  assert.equal(valueOf(outside, ':root[data-theme="dark"] .hero-logo-light', 'display'), 'none', 'css/site.css: the dark theme hides .hero-logo-light');
  assert.equal(valueOf(outside, ':root[data-theme="dark"] .hero-logo-dark', 'display'), 'block', 'css/site.css: the dark theme shows .hero-logo-dark');
  assert.equal(valueOf(outside, ':root[data-theme="light"] .hero-logo-dark', 'display'), 'none', 'css/site.css: the light theme hides .hero-logo-dark');
});

test('the Home hero holds the light and the dark logo before its heading', () => {
  const html = read('index.html');
  const hero = html.indexOf('<div class="hero card">');
  const heading = html.indexOf('<h1>', hero);
  const images = [...html.matchAll(/<img class="hero-logo hero-logo-(?:light|dark)"[^>]*>/g)];
  assert.ok(hero >= 0, 'index.html: the hero card is missing');
  assert.equal(images.length, 2, 'index.html: the hero card does not hold exactly the light and the dark hero logo images');
  for (const image of images) {
    assert.ok(image.index > hero && image.index < heading, 'index.html: a hero logo image is not above the hero heading');
  }
});

test('the Home hero logo images use the logo files and the name Breaker as alt text', () => {
  const images = [...read('index.html').matchAll(/<img class="hero-logo hero-logo-(light|dark)" src="([^"]*)" alt="([^"]*)">/g)];
  assert.deepEqual(images.map((image) => [image[1], image[2], image[3]]), [
    ['light', 'img/breaker-logo-light.svg', 'Breaker'],
    ['dark', 'img/breaker-logo-dark.svg', 'Breaker'],
  ], 'index.html: the hero logo pair is the light and the dark logo with the name as alt text');
  for (const image of images) {
    assert.match(read(image[2]), /<svg[\s>]/, `index.html: ${image[2]} is not an svg image`);
  }
});

test('the Home hero card holds exactly one heading', () => {
  const html = read('index.html');
  const hero = html.indexOf('<div class="hero card">');
  assert.ok(hero >= 0, 'index.html: the hero card is missing');
  const card = html.slice(hero, html.indexOf('</div>', hero));
  const headings = card.match(/<h1[\s>]/g) || [];
  assert.equal(headings.length, 1, 'index.html: the hero card heading count is wrong');
});

test('site.css gives the source tag pill a small chip style from the tokens', () => {
  const rules = rulesOf(outsideMedia(SITE));
  const pill = rules.find((rule) => rule.selectors.includes('.source-tag'));
  assert.ok(pill !== undefined, 'css/site.css: no rule for .source-tag');
  assert.match(pill.body, /background\s*:\s*var\(--color-/,
    'css/site.css: the .source-tag rule sets background from a colour token');
  assert.equal(valueOf(rules, '.source-tag', 'border-radius'), 'var(--radius)',
    'css/site.css: the .source-tag rule rounds with the site radius');
  assert.equal(valueOf(rules, '.source-tag', 'color'), 'var(--color-text-muted)',
    'css/site.css: the .source-tag rule sets muted text');
});
