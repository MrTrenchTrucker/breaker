// The way to the pages How it works and About. The menu rows are read from index.html, and the page runs with its real
// menu, router and microphone card in a small browser: a link makes an entry in the history, a button makes none, and
// the page hears of an address only when it changes.

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { mountMic } from '../../main/resources/web/js/mic-view.js';
import * as router from '../../main/resources/web/js/web-router.js';
import { BOX_PUB, KEK, VERIFIER, loginAnswer, poisoned, saltAnswer } from './signin-fixtures.mjs';
import { allText, fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const HTML = readFileSync(new URL('index.html', WEB), 'utf8');
const OPEN = 'site-nav-open';
const VIEWS = ['home', 'reset', 'setup', 'history', 'devices', 'settings', 'download', 'how', 'about'];
const PAGES = [
  { name: 'how', row: 'nav-how', title: 'How it works' },
  { name: 'about', row: 'nav-about', title: 'About' },
];
const FACES = [['signed out', false], ['signed in', true]];

// -- the browser --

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

// A store that keeps the record of a sign-in, so a second page can take the session over as a reload does.
function keptStore() {
  let held = null;
  return {
    available: () => true,
    persist: async (record) => { held = record; return true; },
    restore: async () => held,
    wipe: async () => { held = null; return true; },
  };
}

// A microphone that counts its takes, and a net that counts its uploads.
function fakeTake() {
  const calls = { start: 0, stop: 0, upload: 0 };
  return {
    calls,
    parts: {
      capture: { start: async () => { calls.start += 1; return null; }, stop: () => { calls.stop += 1; return Int16Array.of(100, -100, 300); }, level: () => 0 },
      net: { upload: async () => { calls.upload += 1; return { outcome: 'FAILED' }; }, pollJob: async () => ({ outcome: 'FAILED' }) },
      setTimeout: () => 1, clearTimeout: () => {}, wait: async () => {}, requestAnimationFrame: () => 1, cancelAnimationFrame: () => {},
    },
  };
}

const flush = async () => { for (let i = 0; i < 12; i += 1) await new Promise((resolve) => setImmediate(resolve)); };
const reply = (status, body) => ({ status, headers: { get: () => null }, json: async () => body, text: async () => '' });

async function openPage({ hash = '', signedIn = false, store = null, loginBody = {} } = {}) {
  const doc = fakeDocument([...new Set([...HTML.matchAll(/\sid="([^"]+)"/g)].map((match) => match[1]))]);
  const { elements: el } = doc;
  for (const [, id] of HTML.matchAll(/<[^>]*\sid="([^"]+)"[^>]*\shidden[^>]*>/g)) el[id].hidden = true;
  const nav = drawer(rowsOf(HTML));
  el['site-nav'] = nav;
  for (const row of nav.children) el[row.id] = row;
  let focused = null;
  for (const one of [el['nav-menu'], ...nav.children]) one.focus = () => { focused = one.id; };
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  const listening = (owner) => { owner.listeners = []; owner.addEventListener = (type, fn) => owner.listeners.push({ type, fn }); return owner; };
  const send = (owner, type, event) => { for (const one of [...owner.listeners]) if (one.type === type) one.fn(event); };
  listening(doc);
  const win = listening({ isSecureContext: true });
  globalThis.document = doc;
  globalThis.getComputedStyle = () => ({ getPropertyValue: () => '6' });
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  // The entries of the history; replaceState writes over the last one.
  const entries = [hash];
  const location = { get hash() { return entries.at(-1); }, origin: 'http://page.test:8080', host: 'page.test:8080' };
  const history = { replaceState(state, unused, url) { entries[entries.length - 1] = url; } };
  const fetch = async (url) => {
    if (url === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (url === '/v1/auth/login') return reply(200, { ...loginAnswer().body, ...loginBody });
    return url === '/v1/sync/pending-sealed' || url === '/v1/auth/devices' ? reply(200, []) : reply(204, null);
  };
  const crypto = {
    available: true,
    derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }),
    boxPublicKey: async () => new Uint8Array(BOX_PUB),
  };
  const take = fakeTake();
  const fill = (root) => { root.appendChild(fakeElement('div')); return { load: async () => {} }; };
  const mounts = {
    register: fill, reset: fill, transcriptions: fill, devices: fill, download: fill, settings: fill, settingsSections: fill,
    admin: () => ({ refreshStatus: async () => {} }), mic: (root, deps) => mountMic(root, { ...deps, ...take.parts }),
  };
  initSitePage({ document: doc, window: win, location, history, fetch, crypto, clipboard: { writeText: async () => {} }, mounts, store });
  if (signedIn) {
    el['login-username'].value = 'account one';
    el['login-password'].value = 'typed sample text';
    el['login-keep'].checked = store !== null;
    await el['login-form'].fire('submit');
    assert.equal(el['nav-history'].hidden, false, 'the sign-in did not finish');
  }
  await flush();
  const goTo = async (next) => {
    if (location.hash !== next) { entries.push(next); send(win, 'hashchange', {}); }
    await flush();
  };
  // A tap goes from the element to the drawer to the document; then a link sets the address.
  const tap = async (id) => {
    const element = el[id];
    assert.ok(element && !element.hidden, id + ' is not on the page');
    const event = { target: element, preventDefault() {} };
    await element.fire('click', event);
    if (nav.children.includes(element)) await nav.fire('click', event);
    send(doc, 'click', event);
    const href = element.getAttribute('href');
    if (href !== null) await goTo(href);
    await flush();
  };
  return {
    doc, el, nav, take, location, goTo, tap,
    focused: () => focused,
    isOpen: () => nav.classList.contains(OPEN),
    shown: () => VIEWS.filter((name) => el['view-' + name] !== undefined && !el['view-' + name].hidden),
    openRow: async (id) => { await tap('nav-menu'); assert.equal(nav.classList.contains(OPEN), true, 'the menu did not open'); await tap(id); },
    back: async () => {
      assert.ok(entries.length > 1, 'there is no page to go back to');
      const from = entries.pop();
      if (from !== location.hash) send(win, 'hashchange', {});
      await flush();
    },
  };
}

function stands(page, { name, title }, where) {
  assert.deepEqual(page.shown(), [name], 'the page "' + title + '" is not the open page ' + where);
  assert.equal(page.location.hash, '#' + name, 'the address does not name "' + title + '" ' + where);
  assert.equal(page.doc.title, title, 'the title of the window is wrong ' + where);
  const heads = walk(page.el[name + '-root']).filter((one) => one.tag === 'h1').map((one) => one.text);
  assert.deepEqual(heads, [title], 'the page "' + title + '" is not filled once ' + where);
}

// -- the way there --

for (const [face, signedIn] of FACES) {
  for (const one of PAGES) {
    test(face + ', the row "' + one.title + '" opens its page from every other page', async () => {
      const page = await openPage({ signedIn });
      const open = VIEWS.filter((name) => name !== one.name && (signedIn || !['history', 'devices', 'settings'].includes(name)));
      for (const from of open) {
        await page.goTo('#' + from);
        assert.deepEqual(page.shown(), [from], 'the page ' + from + ' did not open');
        await page.openRow(one.row);
        stands(page, one, 'after a tap on ' + from);
      }
    });
  }

  test(face + ', a tap on either row closes the menu, shows no line and gives the focus to the menu button', async () => {
    const page = await openPage({ signedIn });
    for (const one of PAGES) {
      await page.goTo('#home');
      await page.openRow(one.row);
      stands(page, one, 'after the tap');
      assert.equal(page.isOpen(), false, one.row + ' left the menu open');
      assert.equal(page.focused(), 'nav-menu', 'the focus is lost after ' + one.row);
      assert.deepEqual([page.el['site-banner'].text, page.el['site-banner'].hidden], ['', true], one.row + ' shows a line');
    }
  });

  test(face + ', the back key leaves either page for the page before it', async () => {
    const page = await openPage({ signedIn });
    await page.goTo('#home');
    await page.goTo('#download');
    for (const one of PAGES) await page.openRow(one.row);
    stands(page, PAGES[1], 'before the back key');
    await page.back();
    stands(page, PAGES[0], 'after the back key');
    assert.equal(page.el['about-root'].children.length, 0, 'the page About is not empty');
    await page.back();
    assert.deepEqual(page.shown(), ['download'], 'the back key does not lead to the page before');
    assert.equal(page.el['how-root'].children.length, 0, 'the page How it works is not empty');
  });
}

test('signed out, a reload keeps either page', async () => {
  for (const one of PAGES) stands(await openPage({ hash: '#' + one.name }), one, 'after a reload');
});

test('a reload with a kept sign-in keeps either page and the session', async () => {
  for (const one of PAGES) {
    const store = keptStore();
    const before = await openPage({ signedIn: true, store });
    await before.openRow(one.row);
    const page = await openPage({ hash: before.location.hash, store });
    stands(page, one, 'after a reload');
    assert.equal(page.el['nav-signout'].hidden, false, 'the session is gone after a reload');
  }
});

// -- an address the site does not know --

test('an unknown address goes to Home, signed in or not, and not to History', async () => {
  for (const [face, signedIn] of FACES) {
    const page = await openPage({ signedIn });
    for (const hash of ['#nope', '#how/1', '#ABOUT', '#how?x=1', '#']) {
      await page.goTo('#download');
      await page.goTo(hash);
      assert.deepEqual([page.shown(), page.location.hash], [['home'], '#home'], face + ': ' + hash + ' does not lead to Home');
    }
  }
  const store = keptStore();
  await openPage({ signedIn: true, store });
  const page = await openPage({ hash: '#nope', store });
  assert.equal(page.el['nav-signout'].hidden, false, 'the kept sign-in did not come back');
  assert.deepEqual(page.shown(), ['home'], 'a page opened at an unknown address with a kept sign-in is not Home');
});

test('no comment of the router names the history view as the fallback, and every view has a title', () => {
  const text = readFileSync(new URL('js/web-router.js', WEB), 'utf8').replace(/\n\/\/ ?/g, ' ');
  assert.doesNotMatch(text, /history view/i, 'js/web-router.js: a comment sends a person to History');
  assert.deepEqual(PAGES.map((one) => router.ROUTES[one.name]), ['any', 'any'], 'a page is not open to everyone');
  assert.deepEqual(Object.keys(router.TITLES ?? {}).sort(), Object.keys(router.ROUTES).sort(), 'a view has no title');
});

// -- the notice --

test('the notice "Not available yet" is in no page, script or sheet of the site', () => {
  const files = readdirSync(WEB, { recursive: true }).map(String).filter((path) => /\.(html|js|css)$/.test(path));
  for (const path of ['index.html', 'signin.html', 'js/site-page.js', 'js/menu-toggle.js']) assert.ok(files.includes(path), path + ' is not read');
  const found = files.filter((path) => /Not\s+available\s+yet/.test(readFileSync(new URL(path, WEB), 'utf8')));
  assert.deepEqual(found, [], 'the notice is on the site');
});

// -- the rows and the page beside them --

test('the rows of the two pages have the markup of the other link rows, and none is marked', async () => {
  const rows = rowsOf(HTML);
  const shape = (id) => {
    const row = rows.find((one) => one.attrs.id === id);
    assert.ok(row, 'the menu has no row ' + id);
    return [row.tag, ...Object.keys(row.attrs)];
  };
  const page = await openPage({ signedIn: true });
  for (const one of PAGES) {
    assert.deepEqual(shape(one.row), shape('nav-home'), one.row + ' differs from the Home row');
    await page.openRow(one.row);
    stands(page, one, 'after the tap');
    const marks = page.nav.children.filter((row) => row.getAttribute('aria-current') !== null || /current|active/.test(row.className));
    assert.deepEqual(marks.map((row) => row.id), [], 'a row is marked, and the rows of the other pages are not');
  }
});

test('a running take ends on either page as on any other page', async () => {
  const leave = async (go) => {
    const page = await openPage({ signedIn: true });
    await page.goTo('#home');
    await walk(page.el['mic-root']).find((one) => one.getAttribute('data-mic') === 'talk').fire('click');
    await flush();
    assert.deepEqual(page.take.calls, { start: 1, stop: 0, upload: 0 }, 'the take did not start');
    await go(page);
    return { calls: page.take.calls, card: page.el['mic-root'].children.length, session: !page.el['nav-signout'].hidden };
  };
  const other = await leave((page) => page.openRow('nav-download'));
  assert.deepEqual(other, { calls: { start: 1, stop: 1, upload: 0 }, card: 0, session: true });
  for (const one of PAGES) {
    assert.deepEqual(await leave(async (page) => { await page.openRow(one.row); stands(page, one, 'after a take'); }), other, one.row);
  }
});

test('a warning keeps its line on either page and is not written again', async () => {
  const page = await openPage({ signedIn: true, loginBody: { reset_at: 'not a date' } });
  const line = page.el['site-banner'];
  const { text } = line;
  assert.notEqual(text, '', 'the warning does not show after the sign-in');
  const written = line.writes.length;
  for (const one of PAGES) {
    await page.openRow(one.row);
    stands(page, one, 'with a warning');
    assert.deepEqual([line.text, line.hidden, line.writes.length], [text, false, written], 'the warning changed on ' + one.name);
  }
});

test('either page reads the same signed in and signed out', async () => {
  for (const one of PAGES) {
    const texts = [];
    for (const [, signedIn] of FACES) {
      const page = await openPage({ signedIn });
      await page.openRow(one.row);
      stands(page, one, 'after the tap');
      texts.push(allText(page.el[one.name + '-root']));
    }
    assert.equal(texts[0], texts[1]);
  }
});
