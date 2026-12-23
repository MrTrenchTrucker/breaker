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
const ORIGIN = 'http://breaker.lan:8080';

function reply(status, body) {
  return { status, json: async () => body };
}

// A map-backed stand-in for the browser session store: persist keeps the record it is given, restore hands it
// back, and wipe empties the slot. The slot is the stored row the tests read.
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

// Lets the sign-in answer, the restore and the sign-out run to the end.
function settle() {
  return new Promise((resolve) => setTimeout(resolve, 0));
}

// One page on fakes, with the keep box set as the test asks. The views are recording fakes.
async function mountSite({ store, box = false, hash = '#home' } = {}) {
  const doc = fakeDocument(IDS);
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  doc.elements['login-keep'].checked = box;
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  const mounted = [];
  const win = { isSecureContext: true, listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash, origin: ORIGIN, host: 'breaker.lan:8080' };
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
  initSitePage({ document: doc, window: win, location, history, fetch, crypto, clipboard, mounts, store });
  await settle();
  const el = doc.elements;
  async function signIn() {
    el['login-username'].value = 'account one';
    el['login-password'].value = 'typed sample text';
    await el['login-form'].fire('submit');
  }
  async function signOut() {
    await el['nav-logout'].fire('click');
    await settle();
  }
  return { el, mounted, signIn, signOut };
}

test('the keep box is unticked after a sign out', async () => {
  const store = mapStore();
  const page = await mountSite({ store, box: true });
  await page.signIn();
  assert.equal(page.el['login-keep'].checked, true, 'the box stays ticked while the sign in lasts');
  await page.signOut();
  assert.equal(page.el['login-keep'].checked, false, 'the sign out left the keep box unticked');
});

test('a sign in after a sign out is not kept when the keep box is not ticked again', async () => {
  const store = mapStore();
  const page = await mountSite({ store, box: true });
  await page.signIn();
  await page.signOut();
  assert.equal(store.slot.has('record'), false, 'the sign out emptied the store');
  await page.signIn();
  assert.equal(store.slot.has('record'), false, 'the next sign in, with the box untouched, left no record in the store');
});

test('ticking the keep box again before the next sign in keeps that sign in', async () => {
  const store = mapStore();
  const page = await mountSite({ store, box: true });
  await page.signIn();
  await page.signOut();
  page.el['login-keep'].checked = true;
  await page.signIn();
  assert.equal(store.slot.has('record'), true, 'the ticked box kept the next sign in');
});
