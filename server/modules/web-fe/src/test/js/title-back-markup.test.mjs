import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { parseHash } from '../../main/resources/web/js/web-router.js';
import { pageSheets } from './page-sheets.mjs';

// The back link of the Settings and History title bars. The app's title bar puts its back arrow first, in front of
// the title, and the arrow returns to the home screen. The markup is read from index.html and js/site-page.js.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const html = readFileSync(new URL('index.html', WEB), 'utf8');
const site = readFileSync(new URL('js/site-page.js', WEB), 'utf8');

const LINK = '<a class="title-back" href="#home" aria-label="Back"><svg class="title-back-mark" viewBox="0 0 48 48" aria-hidden="true"><path d="M36 12 L12 24 L36 36" fill="none" stroke="currentColor" stroke-width="3.33"/></svg></a>';

// The text of one view, from its opening tag to the next view's opening tag. The views are siblings, so the next
// view's tag is the end; the last view ends at the close of main.
function viewText(id) {
  const open = new RegExp('<section id="view-' + id + '" class="view"[^>]*>').exec(html);
  assert.ok(open, 'index.html: the ' + id + ' view is missing');
  const next = html.indexOf('<section id="view-', open.index + open[0].length);
  return html.slice(open.index, next < 0 ? html.indexOf('</main>') : next);
}

test('the Settings view opens with the back link, before its title', () => {
  const text = viewText('settings');
  assert.ok(text.startsWith('<section id="view-settings" class="view" hidden>\n' + LINK + '\n<h1>Settings</h1>'),
    'index.html: the Settings view does not open with the back link, then the h1 Settings');
});

test('the History view opens with the back link, before its title', () => {
  const text = viewText('history');
  assert.ok(text.startsWith('<section id="view-history" class="view" hidden>\n' + LINK + '\n<h1>History</h1>'),
    'index.html: the History view does not open with the back link, then the h1 History');
});

test('the back link appears exactly once in each of the two views, named Back and drawn as the app chevron', () => {
  assert.equal(html.split(LINK).length - 1, 2,
    'index.html: the back link markup is not present exactly twice (Settings and History)');
});

test('the back link points at a route the router reads as home', () => {
  const hrefs = [...html.matchAll(/<a class="title-back" href="([^"]*)"/g)].map((m) => m[1]);
  assert.equal(hrefs.length, 2, 'index.html: there are not two back links with an href');
  for (const href of hrefs) {
    assert.equal(parseHash(href), 'home', 'index.html: the back link href ' + href + ' is not the home route');
  }
});

test('the other views hold no back link: home, reset, setup, devices and download keep none', () => {
  for (const id of ['home', 'reset', 'setup', 'devices', 'download']) {
    const text = viewText(id);
    assert.ok(text.length > 100, 'index.html: the ' + id + ' view text is too short to check');
    assert.equal(text.includes('title-back'), false, 'index.html: the ' + id + ' view holds a back link');
  }
});

test('js/site-page.js keeps under 300 lines and names no back link', () => {
  const lines = site.replace(/\n$/, '').split('\n').length;
  assert.ok(lines < 300, 'js/site-page.js has ' + lines + ' lines, the cap is under 300');
  assert.equal(site.includes('title-back'), false, 'js/site-page.js names the back link');
});

test('the page adds no stylesheet link and no script tag', () => {
  assert.equal((html.match(/<link rel="stylesheet"/g) || []).length, 21, 'index.html: the stylesheet link count changed');
  assert.equal(pageSheets((path) => readFileSync(new URL(path, WEB), 'utf8')).length, 24, 'index.html: the count of the sheets it takes in changed');
  assert.equal((html.match(/<script[\s>]/g) || []).length, 2, 'index.html: the script tag count changed');
});
