// The Home row of the menu drawer. The rows are read from index.html and placed in a fake drawer, and the page runs
// with its real menu and router. A tap goes from the row to the drawer to the document; then the link sets the
// fragment, and the page hears of it only when the fragment changes, as in a browser.

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { BOX_PUB, KEK, VERIFIER, loginAnswer, poisoned, saltAnswer } from './signin-fixtures.mjs';
import { fakeDocument, fakeElement } from './site-dom-fixtures.mjs';

const HTML = readFileSync(new URL('../../main/resources/web/index.html', import.meta.url), 'utf8');
const OPEN = 'site-nav-open';
const VIEWS = ['home', 'reset', 'setup', 'history', 'devices', 'settings', 'download'];
const IDS = [
  ...VIEWS.map((name) => 'view-' + name), 'nav-menu', 'site-banner', 'site-who',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card',
  'mic-root', 'mic-card', 'server-value', 'last-dictation-row', 'last-dictation-value', 'transcript-card', 'last-transcript',
  'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root', 'admin-wrapper',
];

// The rows of the drawer in document order, each with its tag, attributes and text.
function rowsOf(html) {
  const start = html.indexOf('<div class="nav-items">');
  const part = html.slice(start, html.indexOf('</nav>', start));
  return [...part.matchAll(/<(a|button)\b([^>]*)>([^<]*)<\/\1>/g)].map(([, tag, head, text]) => {
    const attrs = {};
    for (const [, name, value] of head.matchAll(/([a-z-]+)(?:="([^"]*)")?/g)) attrs[name] = value ?? '';
    return { tag, attrs, text };
  });
}

function drawer(rows) {
  const nav = fakeElement('nav', 'site-nav');
  const classes = new Set();
  nav.classList = { add: (name) => classes.add(name), remove: (name) => classes.delete(name), contains: (name) => classes.has(name) };
  for (const { tag, attrs, text } of rows) {
    const row = fakeElement(tag, attrs.id);
    for (const [name, value] of Object.entries(attrs)) row.setAttribute(name, value);
    row.text = text;
    row.hidden = 'hidden' in attrs;
    row.closest = (selector) => {
      const parts = selector.split(',').map((part) => part.trim());
      return [row, nav].find((element) => parts.includes(element.tag) || parts.includes('#' + element.id)) ?? null;
    };
    nav.appendChild(row);
  }
  nav.querySelector = () => nav.children.find((row) => !row.hidden) ?? null;
  return nav;
}

const reply = (status, body) => ({ status, json: async () => body });
const flush = () => new Promise((resolve) => setImmediate(resolve));

async function openPage({ hash = '', signedIn = false } = {}) {
  const doc = fakeDocument(IDS);
  const nav = drawer(rowsOf(HTML));
  const el = doc.elements;
  el['site-nav'] = nav;
  for (const row of nav.children) el[row.id] = row;
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  const listening = (owner) => { owner.listeners = []; owner.addEventListener = (type, fn) => owner.listeners.push({ type, fn }); return owner; };
  const send = (owner, type, event) => { for (const l of owner.listeners) if (l.type === type) l.fn(event); };
  listening(doc);
  const win = listening({ isSecureContext: true });
  globalThis.document = doc;
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  const location = { hash, origin: 'http://page.test:8080', host: 'page.test:8080' };
  const history = { replaceState(state, unused, url) { location.hash = url; } };
  const fetch = async (url) => {
    if (url === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (url === '/v1/auth/login') return reply(200, loginAnswer().body);
    if (url === '/v1/sync/pending-sealed') return reply(200, []);
    return reply(204, null);
  };
  const crypto = {
    available: true,
    derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }),
    boxPublicKey: async () => new Uint8Array(BOX_PUB),
  };
  const mic = { mounted: 0, ended: 0 };
  const fill = (root) => { root.appendChild(fakeElement('div')); return { load: async () => {} }; };
  const mounts = {
    register: fill, reset: fill, transcriptions: fill, devices: fill, download: fill, settings: fill, settingsSections: fill,
    admin: () => ({ refreshStatus: async () => {} }),
    mic: (root) => { mic.mounted += 1; fill(root); return { dispose() { mic.ended += 1; } }; },
  };
  initSitePage({ document: doc, window: win, location, history, fetch, crypto, clipboard: { writeText: async () => {} }, mounts });
  if (signedIn) {
    el['login-username'].value = 'account one';
    el['login-password'].value = 'typed sample text';
    await el['login-form'].fire('submit');
    assert.equal(el['nav-history'].hidden, false, 'the sign-in did not finish');
  }
  await flush();
  const goTo = async (next) => {
    if (location.hash !== next) { location.hash = next; send(win, 'hashchange', {}); }
    await flush();
  };
  const page = {
    el, nav, location, mic, goTo,
    isOpen: () => nav.classList.contains(OPEN),
    shown: () => VIEWS.filter((name) => !el['view-' + name].hidden),
    async openMenu() {
      const event = { target: el['nav-menu'] };
      await el['nav-menu'].fire('click', event);
      send(doc, 'click', event);
      assert.equal(page.isOpen(), true, 'the menu did not open');
    },
    async tapHome() {
      const row = nav.children.find((one) => one.text === 'Home');
      assert.ok(row, 'the menu has no Home row');
      assert.equal(row.hidden, false, 'the Home row is hidden');
      const event = { target: row };
      await row.fire('click', event);
      await nav.fire('click', event);
      send(doc, 'click', event);
      if (row.getAttribute('href') !== null) await goTo(row.getAttribute('href'));
    },
  };
  return page;
}

async function homeFrom(page, name) {
  await page.goTo('#' + name);
  assert.deepEqual(page.shown(), [name], 'the ' + name + ' page did not open');
  await page.openMenu();
  await page.tapHome();
  assert.deepEqual(page.shown(), ['home'], 'the Home row did not open Home from ' + name);
  assert.equal(page.location.hash, '#home', 'the address does not name Home after a tap from ' + name);
  assert.equal(page.isOpen(), false, 'the Home row left the menu open from ' + name);
}

test('the Home row is the first row of the menu and is shown without a session', () => {
  const [first] = rowsOf(HTML);
  assert.equal(first.text, 'Home', 'the first row of the menu is not Home');
  assert.equal('hidden' in first.attrs, false, 'the Home row is hidden in the markup');
});

test('signed in, the Home row opens Home from every other page and closes the menu', async () => {
  const page = await openPage({ signedIn: true });
  for (const name of VIEWS.slice(1)) await homeFrom(page, name);
});

test('signed out, the Home row opens Home from the reset, setup and download pages and empties them', async () => {
  const page = await openPage();
  for (const [name, root] of [['reset', 'reset-root'], ['setup', 'register-root'], ['download', 'download-root']]) {
    await homeFrom(page, name);
    assert.equal(page.el[root].children.length, 0, 'the ' + name + ' page kept its form after the tap');
  }
});

test('on Home the Home row closes the menu and leaves the page as it is', async () => {
  for (const signedIn of [false, true]) {
    const page = await openPage({ signedIn });
    await page.goTo('#home');
    await page.openMenu();
    await page.tapHome();
    assert.equal(page.isOpen(), false, 'the Home row left the menu open on Home');
    assert.deepEqual(page.shown(), ['home'], 'the Home page is not shown after a tap on Home');
    assert.equal(page.location.hash, '#home', 'the address changed on Home');
  }
});

test('a tap on the Home row on Home does not end a dictation', async () => {
  const page = await openPage({ signedIn: true });
  await page.goTo('#home');
  const before = { ...page.mic };
  assert.ok(before.mounted > 0, 'the microphone is not on Home');
  await page.openMenu();
  await page.tapHome();
  assert.deepEqual(page.mic, before, 'the tap ended or replaced the microphone on Home');
});

test('opening the menu puts the focus on the Home row, signed in and signed out', async () => {
  for (const signedIn of [false, true]) {
    const page = await openPage({ signedIn });
    await page.openMenu();
    const focused = page.nav.children.filter((row) => row.focused).map((row) => row.text);
    assert.deepEqual(focused, ['Home'], 'the focus is not on the Home row');
  }
});

test('the Home row has the markup of the other link rows', () => {
  const rows = rowsOf(HTML);
  const shape = (id) => {
    const row = rows.find((one) => one.attrs.id === id);
    assert.ok(row, 'the menu has no row ' + id);
    return { tag: row.tag, attrs: Object.keys(row.attrs).filter((name) => name !== 'hidden') };
  };
  assert.deepEqual(shape('nav-home'), shape('nav-history'), 'the Home row differs from the History row');
});

test('no menu row carries a mark of the current page, on any page', async () => {
  const page = await openPage({ signedIn: true });
  for (const name of VIEWS) {
    await page.goTo('#' + name);
    const marked = page.nav.children.filter((row) => row.getAttribute('aria-current') !== null || /current|active/.test(row.className));
    assert.deepEqual(marked.map((row) => row.text), [], 'a menu row is marked on ' + name);
  }
});
