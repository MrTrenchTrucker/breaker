import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';

// The markup of the menu drawer. The page is read from index.html, so a missing dim, a missing row or a
// menu button that does not point at the drawer turns a named test red.

const __dirname = dirname(fileURLToPath(import.meta.url));
const HTML_PATH = resolve(__dirname, '../../main/resources/web/index.html');
const SITE_PAGE_PATH = resolve(__dirname, '../../main/resources/web/js/site-page.js');
const readHtml = () => readFileSync(HTML_PATH, 'utf8');

test('the drawer markup holds the dim and the panel', () => {
  const html = readHtml();
  assert.ok(html.includes('<div class="nav-dim"'), 'the drawer has no dim element');
  assert.ok(html.includes('<div class="nav-panel">'), 'the drawer has no panel element');
});

test('the drawer panel holds the header, the rule and the rows', () => {
  const html = readHtml();
  for (const cls of ['nav-head', 'nav-rule', 'nav-items']) {
    assert.ok(html.includes(cls), 'the drawer panel is missing ' + cls);
  }
});

test('the menu button controls the drawer nav', () => {
  const html = readHtml();
  const button = html.match(/<button id="nav-menu"[^>]*>/);
  assert.ok(button, 'the menu button is not found');
  assert.match(button[0], /aria-controls="site-nav"/, 'the menu button does not point at the drawer nav');
  assert.ok(html.includes('<nav id="site-nav"'), 'the drawer nav is not found');
});

test('the drawer rows are present in the app order', () => {
  const html = readHtml();
  const order = ['nav-history', 'nav-settings', 'nav-how', 'nav-about', 'nav-signout', 'nav-devices', 'nav-download'];
  let lastIndex = -1;
  for (const id of order) {
    const index = html.indexOf('id="' + id + '"');
    assert.ok(index > lastIndex, 'the drawer row ' + id + ' is missing or out of order');
    lastIndex = index;
  }
});

test('the import map pins the menu toggle module', () => {
  const html = readHtml();
  assert.match(html, /"\/js\/menu-toggle\.js":\s*"sha256-[^"]+"/, 'the import map has no pin for the menu toggle module');
});

test('the page wires the drawer rows that have no page to the notice', () => {
  const page = readFileSync(SITE_PAGE_PATH, 'utf8');
  assert.match(page, /nav-how/, 'the page does not wire the How it works row');
  assert.match(page, /nav-about/, 'the page does not wire the About row');
  assert.match(page, /Not available yet\./, 'the drawer rows do not show the notice');
});
