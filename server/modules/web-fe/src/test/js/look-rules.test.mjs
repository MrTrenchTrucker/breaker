import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

// File facts for the look of the website pages. The button look classes that the views set must have rules in
// css/controls.css, and the page must link that sheet after css/site.css. The rules are read from the sheet, and the
// classes from the source of the views, so a deleted rule or a misspelt class turns a named test red.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');

const CONTROLS = read('css/controls.css');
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
