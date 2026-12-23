// The keep box of the login card starts unticked as the served markup has it. A page loaded from that markup signs in
// unkept: the sign-in is ended at pagehide and nothing is left in the browser store.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { BOX_PUB, KEK, VERIFIER, loginAnswer, poisoned, saltAnswer } from './signin-fixtures.mjs';
import { fakeDocument } from './site-dom-fixtures.mjs';

const IDS = [
  'view-home', 'view-reset', 'view-history', 'view-devices', 'view-settings', 'view-download',
  'nav-history', 'nav-devices', 'nav-settings', 'nav-login', 'nav-logout', 'nav-signout', 'site-banner', 'site-who', 'site-kept',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card', 'login-keep', 'view-setup',
  'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root', 'mic-root',
  'admin-wrapper', 'admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root', 'admin-service-root', 'admin-git-tag-root', 'admin-updates-root',
];
const ORIGIN = 'http://breaker.lan:8080';
const PAGE_HTML = readFileSync(new URL('../../main/resources/web/index.html', import.meta.url), 'utf8');
const KEEP_TAG = (PAGE_HTML.match(/<input id="login-keep"[^>]*>/) || [''])[0];
const TICKED = /\schecked[\s>]/;

function reply(status, body) {
  return { status, json: async () => body };
}

// A map-backed stand-in for the browser session store: persist keeps the record it is given, restore hands it back.
function mapStore() {
  const slot = new Map();
  return {
    slot,
    available: () => true,
    persist: async (record) => { slot.set('record', record); return true; },
    restore: async () => (slot.has('record') ? slot.get('record') : null),
    wipe: async () => { slot.delete('record'); return true; },
  };
}

// Lets the sign-in answer and the view loads run to the end.
function settle() {
  return new Promise((resolve) => setTimeout(resolve, 0));
}

// One page on fakes. The keep box starts ticked only when the served tag carries the checked attribute.
async function mountPage({ store }) {
  const doc = fakeDocument(IDS);
  globalThis.document = doc;
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  doc.elements['login-keep'].checked = TICKED.test(KEEP_TAG);
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  const calls = [];
  const win = { isSecureContext: true, listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash: '#home', origin: ORIGIN, host: 'breaker.lan:8080' };
  const history = { replaceState(state, unused, url) { location.hash = url; } };
  const fetch = async (url) => {
    calls.push(url);
    if (url === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (url === '/v1/auth/login') return reply(200, loginAnswer({}).body);
    if (url === '/v1/auth/devices') return reply(200, []);
    if (url === '/v1/sync/pending-sealed') return reply(200, []);
    return reply(204, null);
  };
  const crypto = {
    available: true,
    derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }),
    boxPublicKey: async () => new Uint8Array(BOX_PUB),
  };
  const fakeView = (root) => {
    root.appendChild(doc.createElement('div'));
    return { load: async () => {}, refreshStatus: async () => {} };
  };
  const mounts = {
    register: fakeView, reset: fakeView, transcriptions: fakeView, devices: fakeView,
    settings: fakeView, settingsSections: fakeView, download: fakeView, mic: fakeView,
    admin: () => ({ refreshStatus() {} }),
  };
  initSitePage({
    document: doc, window: win, location, history, fetch, crypto, clipboard: { writeText: async () => {} },
    mounts, store, channelFactory: null,
  });
  await settle();
  return { el: doc.elements, calls, win };
}

test('index.html: the keep box tag has no checked attribute, so the served default is unticked', () => {
  assert.ok(KEEP_TAG !== '', 'index.html: the login card has no login-keep input tag');
  assert.equal(TICKED.test(KEEP_TAG), false, 'index.html: the keep box tag carries the checked attribute: ' + KEEP_TAG);
});

test('a page loaded from the served markup signs in unkept: the sign-in is ended at pagehide and the store stays empty', async () => {
  const store = mapStore();
  const page = await mountPage({ store });
  assert.equal(page.el['login-keep'].checked, false, 'the keep box is ticked when the page loads from the served markup');
  page.el['login-username'].value = 'account sample';
  page.el['login-password'].value = 'typed sample text';
  await page.el['login-form'].fire('submit');
  await settle();
  assert.equal(store.slot.has('record'), false, 'the sign-in from the served markup put a record in the browser store');
  for (const l of page.win.listeners) if (l.type === 'pagehide') l.fn();
  await settle();
  assert.equal(page.calls.includes('/v1/auth/logout'), true, 'the sign-in from the served markup sent no logout at pagehide');
  assert.equal(store.slot.has('record'), false, 'the sign-in from the served markup left a record in the store');
});
