import test from 'node:test';
import assert from 'node:assert/strict';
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
const ORIGIN = 'http://site.example.test';

function reply(status, body) {
  return { status, json: async () => body };
}

// A map-backed store: persist keeps the record, restore hands it back, wipe empties the slot.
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

// A map-backed store whose restore waits on a gate while gate.held is set; the gate opens on demand.
function gatedStore() {
  const inner = mapStore();
  const gate = { held: false, open: null };
  gate.wait = new Promise((resolve) => { gate.open = resolve; });
  return { ...inner, gate, restore: async () => { if (gate.held) await gate.wait; return inner.restore(); } };
}

// Lets the sign-in answer and the restore run to the end.
function settle() {
  return new Promise((resolve) => setTimeout(resolve, 0));
}

// One page on fakes, with the keep box ticked and recording view fakes. The page is mounted at the home fragment.
async function mountSite({ store, keep = true }) {
  const doc = fakeDocument(IDS);
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  doc.elements['login-keep'].checked = keep;
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  const mounted = [];
  const win = { isSecureContext: true, listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash: '#home', origin: ORIGIN, host: 'site.example.test' };
  const history = { replaceState(state, unused, url) { location.hash = url; } };
  const fetch = async (url) => {
    if (url === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (url === '/v1/auth/login') return reply(200, loginAnswer({}).body);
    if (url === '/v1/sync/pending-sealed') return reply(200, []);
    if (url === '/v1/auth/devices') return reply(200, []);
    return reply(204, null);
  };
  const crypto = {
    available: true,
    derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }),
    boxPublicKey: async () => new Uint8Array(BOX_PUB),
  };
  const fakeView = (name) => (root) => {
    mounted.push(name);
    root.appendChild(doc.createElement('div'));
    return { load: async () => {}, refreshStatus: async () => {} };
  };
  const mounts = {
    register: fakeView('register'), reset: fakeView('reset'), transcriptions: fakeView('history'), devices: fakeView('devices'),
    settings: fakeView('settings'), download: fakeView('download'), mic: fakeView('mic'), settingsSections: fakeView('settingsSections'),
    admin: () => ({ refreshStatus() {} }),
  };
  const clipboard = { writeText: async () => {} };
  initSitePage({ document: doc, window: win, location, history, fetch, crypto, clipboard, mounts, store, channelFactory: null });
  await settle();
  const el = doc.elements;
  function fire(type, event) {
    for (const l of win.listeners) if (l.type === type) l.fn(event);
  }
  return {
    el,
    location,
    mounted,
    async signIn() {
      el['login-username'].value = 'account one';
      el['login-password'].value = 'typed sample text';
      await el['login-form'].fire('submit');
    },
    navigate(next) {
      location.hash = next;
      fire('hashchange');
    },
    leave() { fire('pagehide'); },
    back() { fire('pageshow', { persisted: true }); },
  };
}

test('a back-forward-cache return restores the kept sign-in on the view it had open', async () => {
  const page = await mountSite({ store: mapStore() });
  await page.signIn();
  page.navigate('#history');
  page.leave();
  page.back();
  await settle();
  assert.equal(page.location.hash, '#history', 'the restored page keeps the history fragment');
  assert.equal(page.el['nav-logout'].hidden, false, 'the kept sign-in is back');
  assert.equal(page.el['view-history'].hidden, false, 'the history view is shown');
  assert.equal(page.el['view-home'].hidden, true, 'the home view is not shown');
});

test('a back-forward-cache return with nothing stored shows the signed-out home view', async () => {
  const page = await mountSite({ store: mapStore() });
  page.navigate('#history');
  page.leave();
  page.back();
  await settle();
  assert.equal(page.location.hash, '#home', 'the signed-out visitor is sent to home');
  assert.equal(page.el['login-card'].hidden, false, 'the sign-in card is shown');
  assert.equal(page.el['nav-logout'].hidden, true, 'no sign-out link is shown');
});

test('a back-forward-cache return empties the history view until the restore answers', async () => {
  const store = gatedStore();
  const page = await mountSite({ store });
  await page.signIn();
  page.navigate('#history');
  assert.equal(page.el['history-root'].children.length, 1, 'the history rows are shown before the page is left');
  page.leave();
  store.gate.held = true;
  page.back();
  assert.equal(page.location.hash, '#history', 'the fragment is kept while the restore is held');
  assert.equal(page.el['view-history'].hidden, true, 'the history view is hidden at once');
  assert.equal(page.el['history-root'].children.length, 0, 'the history rows are emptied at once');
  store.gate.open();
  await settle();
  assert.equal(page.location.hash, '#history', 'the restored page keeps the history fragment');
  assert.equal(page.el['view-history'].hidden, false, 'the history view shows again once the restore answers');
  assert.equal(page.el['history-root'].children.length, 1, 'the history rows are mounted again');
});

test('an unkept sign-in shows the signed-out chrome at once while a back-forward-cache restore is held', async () => {
  const store = gatedStore();
  const page = await mountSite({ store, keep: false });
  await page.signIn();
  page.navigate('#history');
  page.leave();
  store.gate.held = true;
  page.back();
  assert.equal(page.location.hash, '#history', 'the fragment is kept while the restore is held');
  assert.equal(page.el['login-card'].hidden, false, 'the sign-in card is shown at once');
  assert.equal(page.el['nav-logout'].hidden, true, 'the sign-out link is hidden at once');
  assert.equal(page.el['site-who'].textContent, '', 'the username is empty at once');
});

test('a kept sign-in shows the signed-out chrome during a back-forward-cache hold and the signed-in chrome after it', async () => {
  const store = gatedStore();
  const page = await mountSite({ store });
  await page.signIn();
  page.navigate('#history');
  page.leave();
  store.gate.held = true;
  page.back();
  assert.equal(page.location.hash, '#history', 'the fragment is kept while the restore is held');
  assert.equal(page.el['login-card'].hidden, false, 'the sign-in card is shown at once');
  assert.equal(page.el['nav-logout'].hidden, true, 'the sign-out link is hidden at once');
  assert.equal(page.el['site-who'].textContent, '', 'the username is empty at once');
  store.gate.open();
  await settle();
  assert.equal(page.location.hash, '#history', 'the restored page keeps the history fragment');
  assert.equal(page.el['login-card'].hidden, true, 'the sign-in card is hidden once the kept sign-in is back');
  assert.equal(page.el['nav-logout'].hidden, false, 'the sign-out link is back');
  assert.equal(page.el['view-history'].hidden, false, 'the history view shows again once the restore answers');
});
