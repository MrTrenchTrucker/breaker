// Home for the keyboard and the screen reader: the headings, the order of focus, the names of the controls, the pressed
// state and the live lines of the microphone, and the focus after a menu row. The page of index.html is built as a tree
// of fakes with one focused element, and it runs with its real menu, router, Home cards and microphone. A control in a
// hidden part, or in the closed menu, is out of reach, as in a browser; a control that leaves reach loses the focus.

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { mountMic } from '../../main/resources/web/js/mic-view.js';
import { BOX_PUB, KEK, VERIFIER, loginAnswer, poisoned, saltAnswer } from './signin-fixtures.mjs';
import { fakeElement, walk } from './site-dom-fixtures.mjs';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');
const HTML = read('index.html');
const OPEN = 'site-nav-open';
const VOID = new Set(['img', 'input', 'br', 'hr']);

// -- the page as a tree with one focused element --

function node(doc, tag) {
  const element = fakeElement(tag);
  const classes = () => element.className.split(' ').filter((name) => name !== '');
  element.classList = {
    add: (name) => { if (!classes().includes(name)) element.className = [...classes(), name].join(' '); },
    remove: (name) => { element.className = classes().filter((one) => one !== name).join(' '); },
    contains: (name) => classes().includes(name),
  };
  const matches = (part) => part === element.tag || part === '#' + element.id;
  element.closest = (selector) => (selector.split(',').some((part) => matches(part.trim())) ? element : element.parent?.closest?.(selector) ?? null);
  element.contains = (other) => walk(element).includes(other);
  element.querySelector = (selector) => {
    assert.equal(selector, 'a:not([hidden]), button:not([hidden])', 'the page asks for a part this test does not know');
    return walk(element).slice(1).find((one) => ['a', 'button'].includes(one.tag) && !one.hidden) ?? null;
  };
  element.focus = () => { if (reachable(element)) doc.focused = element; };
  return element;
}

// Every element from the root of the tree down to this one, or null when it is no part of the page.
function pathOf(element) {
  const path = [element];
  while (path[0].tag !== 'body') {
    const { parent } = path[0];
    if (!parent || !parent.children.includes(path[0])) return null;
    path.unshift(parent);
  }
  return path;
}
const shown = (element) => pathOf(element)?.every((one) => !one.hidden && (one.id !== 'site-nav' || one.classList.contains(OPEN))) ?? false;
const isControl = (element) => ['button', 'input', 'select', 'textarea'].includes(element.tag)
  || (element.tag === 'a' && element.getAttribute('href') !== null) || element.getAttribute('tabindex') !== null;
const reachable = (element) => isControl(element) && shown(element) && !element.disabled;

function buildPage() {
  const doc = { title: '', focused: null, listeners: [], addEventListener: (type, fn) => doc.listeners.push({ type, fn }) };
  doc.createElement = (tag) => node(doc, tag);
  doc.createElementNS = (ns, tag) => node(doc, tag);
  doc.documentElement = { setAttribute() {}, getAttribute: () => null, removeAttribute() {} };
  doc.body = node(doc, 'body');
  let at = doc.body;
  const body = HTML.slice(HTML.indexOf('<body>') + 6, HTML.indexOf('</body>'));
  for (const [, close, tag, head, end, text] of body.matchAll(/<(\/?)([a-z][a-z0-9]*)([^>]*?)(\/?)>|([^<]+)/g)) {
    if (text !== undefined) { if (text.trim() !== '') at.text += text.trim(); continue; }
    if (close !== '') { assert.equal(at.tag, tag, 'index.html: a tag is not closed in order'); at = at.parent; continue; }
    const child = node(doc, tag);
    for (const [, name, value] of head.matchAll(/([a-zA-Z-]+)(?:="([^"]*)")?/g)) child.setAttribute(name, value ?? '');
    child.id = child.getAttribute('id');
    child.hidden = child.getAttribute('hidden') !== null;
    at.appendChild(child);
    if (end === '' && !VOID.has(tag)) at = child;
  }
  assert.equal(at, doc.body, 'index.html: a tag is left open');
  doc.getElementById = (id) => walk(doc.body).find((one) => one.id === id) ?? null;
  return doc;
}

// The name a screen reader says for a control: its own label, the label that points at it, or the words inside it.
function nameOf(doc, element) {
  const own = element.getAttribute('aria-label');
  if (own !== null) return own.trim();
  const label = element.tag === 'input' ? walk(doc.body).find((one) => one.tag === 'label' && one.getAttribute('for') === element.id) : undefined;
  const parts = walk(label ?? element).filter((one) => one.getAttribute('aria-hidden') !== 'true');
  return [...new Set(parts.map((one) => (one.tag === 'img' ? one.getAttribute('alt') ?? '' : one.text).trim()))].filter((one) => one !== '').join(' ');
}

// -- the page at work --

const flush = async () => { for (let i = 0; i < 12; i += 1) await new Promise((resolve) => setImmediate(resolve)); };
const reply = (status, body) => ({ status, headers: { get: () => null }, json: async () => body, text: async () => '' });

async function openPage({ signedIn = false, words = 'hello there' } = {}) {
  const doc = buildPage();
  globalThis.document = doc;
  globalThis.getComputedStyle = () => ({ getPropertyValue: () => '6' });
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  const $ = doc.getElementById;
  const send = (owner, type, event) => { for (const one of [...owner.listeners]) if (one.type === type) one.fn(event); };
  const win = { isSecureContext: true, listeners: [], addEventListener: (type, fn) => win.listeners.push({ type, fn }) };
  const location = { hash: '', origin: 'http://page.test:8080', host: 'page.test:8080' };
  const history = { replaceState(state, unused, url) { location.hash = url; } };
  const fetch = async (url) => {
    if (url === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (url === '/v1/auth/login') return reply(200, loginAnswer().body);
    return url === '/v1/sync/pending-sealed' ? reply(200, []) : reply(204, null);
  };
  const crypto = {
    available: true,
    derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }),
    boxPublicKey: async () => new Uint8Array(BOX_PUB),
  };
  // The upload waits until the test lets it go, so the page can be looked at while a take is sent.
  let release = () => {};
  const held = () => new Promise((resolve) => { release = resolve; });
  const micParts = {
    capture: { start: async () => null, stop: () => Int16Array.of(100, -100, 300), level: () => 0 },
    net: { upload: async () => { await held(); return { outcome: 'QUEUED', jobId: 'job' }; }, pollJob: async () => ({ outcome: 'DONE', result: { text: words, segments: [] } }) },
    setTimeout: () => 1, clearTimeout: () => {}, wait: async () => {}, requestAnimationFrame: () => 1, cancelAnimationFrame: () => {},
  };
  const fill = () => ({ load: async () => {} });
  const mounts = {
    register: fill, reset: fill, transcriptions: fill, devices: fill, download: fill, settings: fill, settingsSections: fill,
    admin: () => ({ refreshStatus: async () => {} }), mic: (root, deps) => mountMic(root, { ...deps, ...micParts }),
  };
  initSitePage({ document: doc, window: win, location, history, fetch, crypto, clipboard: { writeText: async () => {} }, mounts });
  const goTo = async (hash) => { if (location.hash !== hash) { location.hash = hash; send(win, 'hashchange', {}); } await flush(); };
  if (signedIn) {
    $('login-username').value = 'account one';
    $('login-password').value = 'typed sample text';
    await $('login-form').fire('submit');
  }
  await flush();
  const controls = () => walk(doc.body).filter(reachable);
  const mic = (part) => walk($('mic-root')).find((one) => one.getAttribute('data-mic') === part);
  return {
    doc, $, goTo, controls, mic,
    order: () => controls().map((one) => nameOf(doc, one)),
    focused: () => (doc.focused !== null && reachable(doc.focused) ? nameOf(doc, doc.focused) : null),
    release: async () => { release(); await flush(); },
    // Enter on a control: the click climbs from the control to the document, and then a link sets the address.
    async press(element) {
      assert.ok(reachable(element), 'the control is out of reach');
      element.focus();
      const event = { target: element, preventDefault() {} };
      for (const one of pathOf(element).reverse()) send(one, 'click', event);
      send(doc, 'click', event);
      if (element.tag === 'a') await goTo(element.getAttribute('href'));
      await flush();
    },
  };
}

// -- the headings --

const VIEWS = ['home', 'history', 'settings', 'devices', 'download', 'reset', 'setup'];
const headings = (page) => walk(page.doc.body).filter((one) => one.tag === 'h1' && shown(one)).map((one) => one.text);

test('signed in, every page shows one first heading', async () => {
  const page = await openPage({ signedIn: true });
  for (const name of VIEWS) {
    await page.goTo('#' + name);
    assert.equal(shown(page.$('view-' + name)), true, 'the page ' + name + ' did not open');
    assert.equal(headings(page).length, 1, 'the count of first headings on ' + name + ' is not 1');
  }
});

test('signed out, every page beside Home shows one first heading', async () => {
  const page = await openPage();
  for (const name of ['download', 'reset', 'setup']) {
    await page.goTo('#' + name);
    assert.equal(shown(page.$('view-' + name)), true, 'the page ' + name + ' did not open');
    assert.equal(headings(page).length, 1, 'the count of first headings on ' + name + ' is not 1');
  }
});

test('signed out, Home shows one first heading', async () => {
  const page = await openPage();
  assert.equal(shown(page.$('login-card')), true, 'the sign-in card is not on Home');
  assert.equal(headings(page).length, 1, 'the count of first headings on Home with the sign-in card is not 1');
});

// -- the order of focus and the names --

const HEAD = ['Menu', 'Breaker'];

test('signed out, the focus goes from the header through the sign-in form to its two links', async () => {
  const page = await openPage();
  assert.deepEqual(page.order(), [...HEAD, 'Username', 'Password', 'Keep me signed in', 'Log In',
    'Have a reset code?', 'First time on this server? Set up the admin account']);
});

test('signed in, the focus goes from the header to the microphone, and to Copy once there are words', async () => {
  const page = await openPage({ signedIn: true });
  assert.deepEqual(page.order(), [...HEAD, 'Tap to talk'], 'Copy is in reach with nothing to copy, or the microphone is not');
  await page.press(page.mic('talk'));
  assert.deepEqual(page.order(), [...HEAD, 'Tap to talk', 'Cancel', 'Done'], 'the order while a take is recorded');
  await page.press(page.mic('send'));
  assert.deepEqual(page.order(), [...HEAD, 'Cancel'], 'the order while a take is sent');
  await page.release();
  assert.equal(page.$('last-transcript').text, 'hello there', 'the take did not finish');
  assert.deepEqual(page.order(), [...HEAD, 'Tap to talk', 'Copy'], 'the order with words on the page');
});

test('the open menu puts its rows between the header and the page, in the order they are shown', async () => {
  for (const [signedIn, rows] of [
    [true, ['Home', 'History', 'Settings', 'How it works', 'About', 'Sign out', 'Devices', 'Get the App']],
    [false, ['Home', 'How it works', 'About', 'Get the App']],
  ]) {
    const page = await openPage({ signedIn });
    await page.press(page.$('nav-menu'));
    assert.deepEqual(page.order().slice(0, HEAD.length + rows.length), [...HEAD, ...rows]);
  }
});

test('every control of the page has a name, the hidden ones included', async () => {
  const page = await openPage({ signedIn: true });
  const all = walk(page.doc.body).filter(isControl);
  for (const part of ['talk', 'cancel', 'send']) assert.ok(all.includes(page.mic(part)), 'the microphone has no control ' + part);
  const nameless = all.filter((one) => nameOf(page.doc, one) === '').map((one) => one.tag + '#' + one.id);
  assert.deepEqual(nameless, [], 'a control has no name');
});

test('nothing sets its own place in the order of focus', async () => {
  const page = await openPage({ signedIn: true });
  assert.deepEqual(walk(page.doc.body).filter((one) => one.getAttribute('tabindex') !== null).map((one) => one.tag + '#' + one.id), []);
  for (const path of ['css/site.css', 'css/controls.css', 'css/chrome-look.css', 'css/home-shell-look.css', 'css/mic-look.css', 'css/screen-scale.css']) {
    assert.doesNotMatch(read(path).replace(/\/\*[\s\S]*?\*\//g, ''), /(?:^|[;{\s])order\s*:|(?:row|column)-reverse/, path + ': the shown order differs from the order of focus');
  }
});

// -- the hidden parts --

test('no control stands in a part that is hidden from a screen reader', async () => {
  const page = await openPage({ signedIn: true });
  const inside = walk(page.doc.body).filter((one) => isControl(one) && pathOf(one).some((up) => up.getAttribute('aria-hidden') === 'true'));
  assert.deepEqual(inside.map((one) => one.tag + '#' + one.id), []);
  const art = walk(page.$('mic-root')).filter((one) => one.tag === 'svg');
  assert.equal(art.length, 3, 'the microphone, the cross and the check do not have one picture each');
  for (const one of art) assert.deepEqual([one.getAttribute('aria-hidden'), one.getAttribute('focusable')], ['true', 'false'], 'a picture is read out or takes the focus');
});

test('the sheets take a hidden part and the closed menu out of reach', () => {
  const css = read('css/site.css').replace(/\/\*[\s\S]*?\*\//g, '');
  assert.match(css, /(?:^|\})\s*\[hidden\]\s*\{\s*display:\s*none\s*!important;?\s*\}/, 'css/site.css: a hidden part can be shown by another rule');
  assert.match(css, /\.site-nav\s*\{[^}]*display:\s*none/, 'css/site.css: the closed menu stays in reach');
  assert.match(css, /\.site-nav\.site-nav-open\s*\{[^}]*display:\s*block/, 'css/site.css: the open menu is not shown');
});

// -- the microphone --

test('the microphone says whether it is pressed, and its live line names each step', async () => {
  const page = await openPage({ signedIn: true });
  const line = page.mic('status');
  const state = () => [page.mic('talk').getAttribute('aria-pressed'), line.text];
  assert.equal(line.getAttribute('aria-live'), 'polite', 'the line of the microphone is not read out');
  assert.equal(shown(line), true, 'the line of the microphone is hidden from a screen reader');
  assert.deepEqual(state(), ['false', 'Tap to talk']);
  await page.press(page.mic('talk'));
  assert.deepEqual(state(), ['true', 'Recording']);
  await page.press(page.mic('send'));
  assert.deepEqual(state(), ['false', 'Sending']);
  await page.release();
  assert.deepEqual(state(), ['false', 'Tap to talk']);
});

test('a sentence of the microphone lands in the live line of Home', async () => {
  const page = await openPage({ signedIn: true, words: '' });
  const notice = page.$('home-notice');
  assert.deepEqual([notice.getAttribute('role'), notice.getAttribute('aria-live')], ['status', 'polite'], 'the notice line is not read out');
  await page.press(page.mic('talk'));
  await page.press(page.mic('send'));
  await page.release();
  assert.deepEqual([notice.text, shown(notice)], ['Nothing was heard.', true], 'the sentence is not in the live line');
});

// -- the focus after a menu row --

test('a menu row closes the menu and gives the focus back to the menu button', async () => {
  for (const id of ['nav-home', 'nav-history', 'nav-settings', 'nav-how', 'nav-about', 'nav-signout', 'nav-devices', 'nav-download']) {
    const page = await openPage({ signedIn: true });
    await page.press(page.$('nav-menu'));
    assert.equal(page.focused(), 'Home', 'opening the menu does not put the focus on its first row');
    assert.equal(page.$('nav-menu').getAttribute('aria-expanded'), 'true');
    await page.press(page.$(id));
    assert.equal(page.$('nav-menu').getAttribute('aria-expanded'), 'false', id + ' left the menu open');
    assert.equal(page.focused(), 'Menu', 'the focus is lost after ' + id);
  }
});
