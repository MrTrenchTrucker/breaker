import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';

// The look of the website chrome against the app's title bar. The header bar is the app's 72dp bar, built from the
// touch-size token; its accent rule is the app's 1.33dp rule in the accent colour; the Get the App title is the app's
// italic display title. The rules are read from css/chrome-look.css and the markup from index.html.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');
const CHROME_PATH = 'css/chrome-look.css';
const chromeExists = existsSync(new URL(CHROME_PATH, WEB));
const CHROME = chromeExists ? read(CHROME_PATH).replace(/\/\*[\s\S]*?\*\//g, '') : '';

test('the header bar is the app title bar height of 72dp, built from the touch-size token', () => {
  assert.ok(chromeExists, 'css/chrome-look.css is missing');
  assert.match(CHROME, /\.site-header\s*\{[^}]*min-height:\s*calc\(var\(--touch-target-min\)\s*\*\s*1\.5\)/,
    'css/chrome-look.css: .site-header min-height is not calc(var(--touch-target-min) * 1.5)');
});

test('the header accent rule is the app rule of 1.33px in the accent colour token', () => {
  assert.ok(chromeExists, 'css/chrome-look.css is missing');
  assert.match(CHROME, /\.site-header\s*\{[^}]*border-bottom:\s*1\.33px solid var\(--color-accent\)/,
    'css/chrome-look.css: .site-header border-bottom is not 1.33px solid var(--color-accent)');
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
