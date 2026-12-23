// What a person must be able to read and hit on the website at every size: the links and the box of the sign-in card,
// long words, the notice line, the focus ring of the menu rows and the fields of the admin pages. The rules are read
// from the served sheets; the page itself runs on fakes with its real menu, Home cards and microphone.

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { mountMic } from '../../main/resources/web/js/mic-view.js';
import { createHomeStatus } from '../../main/resources/web/js/home-status.js';
import { PAGE_MESSAGES } from '../../main/resources/web/js/site-text.js';
import { BOX_PUB, KEK, VERIFIER, loginAnswer, poisoned, saltAnswer } from './signin-fixtures.mjs';
import { fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');
const HTML = read('index.html');

// The declarations of one selector of a sheet, outside its media blocks; a later rule wins.
function look(path, selector) {
  const css = read(path).replace(/\/\*[\s\S]*?\*\//g, '').replace(/@media[^{]*\{(?:[^{}]*\{[^{}]*\})*[^{}]*\}/g, '');
  const out = {};
  for (const [, heads, body] of css.matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
    if (!heads.split(',').map((head) => head.trim().replace(/\s+/g, ' ')).includes(selector)) continue;
    for (const text of body.split(';')) {
      const colon = text.indexOf(':');
      if (colon > 0) out[text.slice(0, colon).trim()] = text.slice(colon + 1).replace(/\s+/g, ' ').trim();
    }
  }
  return out;
}

// -- the sign-in card --

test('a link in a note has the accent colour, because the blue of a browser cannot be read on the dark page', () => {
  const link = look('css/site.css', '.note a');
  assert.equal(link.color, 'var(--color-accent)');
  assert.equal('text-decoration' in link, false, 'the links lose their underline, so only their colour tells them from the text');
});

test('the two links of the sign-in card are one touch size high', () => {
  const link = look('css/site.css', '#login-card .note a');
  assert.equal(link['min-height'], 'var(--touch-target-min)');
  assert.equal(link.display, 'flex', 'a link that is a run of text takes no least height');
  assert.equal(look('css/site.css', '#login-card .note').margin, 'var(--space-s) 0 0', 'the links have no gap between them');
});

test('the box of Keep me signed in grows with its words and stands beside them, one touch size high', () => {
  assert.match(HTML, /<div class="field keep-row">\s*<input id="login-keep" /);
  assert.equal(look('css/site.css', '.keep-row').display, 'flex', 'the words stand under the box');
  const box = look('css/site.css', '#login-keep');
  assert.equal(box.width, '1.25rem');
  assert.equal(box.height, box.width);
  assert.equal(box['accent-color'], 'var(--color-primary)');
  assert.equal(box.flex, 'none', 'the words squeeze the box');
  const words = look('css/site.css', '.keep-row label');
  assert.equal(words['min-height'], 'var(--touch-target-min)', 'the words are less than one touch size high');
  assert.equal(words['padding-left'], 'var(--space-s)');
  assert.equal(words.margin, '0', 'the words are pushed off the line of the box');
  const css = read('css/site.css');
  assert.ok(css.indexOf('.keep-row label {') > css.indexOf('.field label {'), 'the rule of a field label comes later and wins');
});

test('the sign-in card opens with the first heading of the signed-out page', () => {
  assert.match(HTML, /<section id="login-card" class="card">\s*<h1 class="login-title">Log In<\/h1>/);
  assert.equal(look('css/site.css', '.login-title')['font-size'], '1.3rem');
});

// -- long words --

test('a long word breaks instead of running out of the page, on every page', () => {
  assert.equal(look('css/site.css', 'body')['overflow-wrap'], 'break-word');
  assert.equal(look('css/admin-users-look.css', '.admin-users')['overflow-wrap'], 'anywhere');
  assert.equal(look('css/admin-store-look.css', '.store-section > .actions > span')['overflow-wrap'], 'anywhere');
  assert.equal(look('css/admin-tokens-look.css', '.admin-tokens-confirm-text')['overflow-wrap'], 'anywhere');
  assert.equal(look('css/signin.css', '.signin-logo')['max-width'], '100%');
});

test('the theme choice breaks into two rows before a word leaves its cell', () => {
  // The width is counted in rem: 304 px at the usual type size, which no phone goes under, and 608 px at twice of it.
  assert.match(read('css/settings-look.css'), /@media \(max-width: 19rem\) \{\s*\.theme-segments \{ flex-wrap: wrap; \}\s*\}/);
  assert.equal(look('css/settings-look.css', '.theme-segments .theme-btn')['min-width'], 'min-content');
});

test('the admin fields keep a readable type size and their room', () => {
  assert.equal(look('css/admin-users-look.css', '.admin-users > select')['font-size'], '1rem');
  assert.equal(look('css/admin-store-look.css', '.store-section > .store-row input')['min-width'], '0');
  assert.equal(look('css/admin-service-look.css', '.service-row')['flex-wrap'], 'wrap');
  assert.equal(look('css/admin-service-look.css', '.field-error').flex, '1 1 100%');
});

test('the sign-in page takes its wide look from a screen that lies or has a mouse, not from a phone that shrinks a wide page', () => {
  assert.match(read('css/signin.css'), /@media \(min-width: 640px\) and \(orientation: landscape\), \(min-width: 640px\) and \(pointer: fine\) \{/);
});

// -- the notice line --

test('a line that names nothing wrong is quiet, and the ring of a menu row lies inside the row', () => {
  assert.equal(look('css/site.css', '.banner').border, 'var(--stroke) solid var(--color-warning)');
  assert.equal(look('css/site.css', '.banner.is-notice')['border-color'], 'var(--color-trim)');
  for (const row of ['.nav-items a:focus-visible', '.nav-row:focus-visible']) {
    assert.equal(look('css/site.css', row)['outline-offset'], '-3px', row + ' is cut off by the menu');
  }
});

async function openPage({ pending = [] } = {}) {
  const ids = [...new Set([...HTML.matchAll(/\sid="([^"]+)"/g)].map((match) => match[1]))];
  const doc = fakeDocument(ids);
  const el = doc.elements;
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  doc.addEventListener = () => {};
  el['site-nav'].classList = { add() {}, remove() {}, contains: () => false };
  globalThis.document = doc;
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  const win = { isSecureContext: true, listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash: '', origin: 'http://page.test:8080', host: 'page.test:8080' };
  const reply = (status, body) => ({ status, headers: { get: () => null }, json: async () => body, text: async () => '' });
  const fetch = async (url) => {
    if (url === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (url === '/v1/auth/login') return reply(200, loginAnswer().body);
    if (url === '/v1/sync/pending-sealed') return pending === null ? reply(500, null) : reply(200, pending);
    return reply(204, null);
  };
  const fill = (root) => { root.appendChild(fakeElement('div')); return { load: async () => {} }; };
  const mounts = {
    register: fill, reset: fill, transcriptions: fill, devices: fill, download: fill, settings: fill, settingsSections: fill,
    admin: () => ({ refreshStatus: async () => {} }), mic: () => ({ dispose() {} }),
  };
  initSitePage({
    document: doc, window: win, location, history: { replaceState(state, unused, url) { location.hash = url; } }, fetch, mounts,
    crypto: { available: true, derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }), boxPublicKey: async () => new Uint8Array(BOX_PUB) },
    clipboard: { writeText: async () => {} },
  });
  el['login-username'].value = 'account one';
  el['login-password'].value = 'typed sample text';
  await el['login-form'].fire('submit');
  await new Promise((resolve) => setImmediate(resolve));
  return { el, goTo(hash) { location.hash = hash; for (const one of win.listeners) if (one.type === 'hashchange') one.fn({}); } };
}

test('the About row opens its page with no notice, and none stands over the next page', async () => {
  const page = await openPage();
  const line = () => [page.el['site-banner'].text, page.el['site-banner'].hidden];
  assert.match(HTML, /<a id="nav-about" href="#about">About<\/a>/, 'the About row leads to no page');
  await page.el['nav-about'].fire('click');
  page.goTo('#about');
  assert.deepEqual([page.el['view-about'].hidden, page.el['view-home'].hidden], [false, true], 'the About page did not open');
  assert.deepEqual(line(), ['', true], 'a notice stands in for the page');
  page.goTo('#history');
  assert.deepEqual(line(), ['', true], 'a notice stands over the next page');
});

test('the line about results that may be missing stays when another page opens', async () => {
  const page = await openPage({ pending: null });
  assert.equal(PAGE_MESSAGES.not_saved, 'Some agent results may be missing from History. Sign in again later to try once more.');
  assert.equal(page.el['site-banner'].text, PAGE_MESSAGES.not_saved);
  page.goTo('#history');
  assert.deepEqual([page.el['site-banner'].text, page.el['site-banner'].hidden], [PAGE_MESSAGES.not_saved, false]);
});

// -- the sentence of the take before --

test('"Copied." goes when the next take starts', async () => {
  const doc = fakeDocument(['mic-root', 'mic-card', 'home-app', 'home-notice', 'transcript-card', 'transcript-copy', 'last-transcript', 'server-value']);
  doc.documentElement = {};
  globalThis.document = doc;
  globalThis.getComputedStyle = () => ({ getPropertyValue: () => '6' });
  const { elements: el } = doc;
  const home = createHomeStatus({ document: { getElementById: (id) => el[id] ?? null }, host: 'page.test', copy: async () => 'COPIED' });
  home.setSignedIn(true);
  mountMic(el['mic-root'], {
    getToken: () => 'token one', isSecureContext: true, onResult: home.showDictation, onSentence: home.showSentence,
    capture: { start: async () => null, stop: () => Int16Array.of(1, 2), level: () => 0 }, net: {},
    setTimeout: () => 1, clearTimeout: () => {}, wait: async () => {}, requestAnimationFrame: () => 1, cancelAnimationFrame: () => {},
  });
  home.showDictation('hello there');
  await el['transcript-copy'].fire('click');
  assert.equal(el['home-notice'].text, 'Copied.');
  await walk(el['mic-root']).find((one) => one.getAttribute('data-mic') === 'talk').fire('click');
  await new Promise((resolve) => setImmediate(resolve));
  assert.deepEqual([el['home-notice'].text, el['home-notice'].hidden], ['', true], 'the notice of the take before stands over the new take');
  assert.equal(el['last-transcript'].text, 'hello there', 'the words left with the notice');
});
