// The closing-a-tab sentence of the devices view: it shows only while this browser keeps the sign-in. The page mounts the
// real devices view on the devices route, so the sentence is read from the devices root the person sees. Each negative
// case first checks that the devices view did mount, so an empty root cannot pass as a missing sentence.
import test from 'node:test';
import assert from 'node:assert/strict';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { mountDevices } from '../../main/resources/web/js/devices-view.js';
import { MESSAGES } from '../../main/resources/web/js/devices.js';
import { BOX_PUB, KEK, VERIFIER, loginAnswer, poisoned, saltAnswer } from './signin-fixtures.mjs';
import { allText, fakeDocument } from './site-dom-fixtures.mjs';

const IDS = [
  'view-home', 'view-reset', 'view-history', 'view-devices', 'view-settings', 'view-download',
  'nav-history', 'nav-devices', 'nav-settings', 'nav-login', 'nav-logout', 'nav-signout', 'site-banner', 'site-who', 'site-kept',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card', 'login-keep', 'view-setup',
  'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root', 'mic-root',
  'admin-wrapper', 'admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root', 'admin-service-root', 'admin-git-tag-root', 'admin-updates-root',
];
const ORIGIN = 'http://breaker.lan:8080';
const SENTENCE = "Closing a tab keeps you signed in. Use Sign out to end this browser's session.";

function reply(status, body) {
  return { status, json: async () => body };
}

// A map-backed stand-in for the browser session store.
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

// Lets the sign-in, the restore and the view load run to the end.
function settle() {
  return new Promise((resolve) => setTimeout(resolve, 0));
}

// One page on fakes. The devices view is the real one; the other views are recording stubs that draw nothing.
async function mountSite({ store = null, box = true } = {}) {
  const doc = fakeDocument(IDS);
  globalThis.document = doc;
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  doc.elements['login-keep'].checked = box;
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  const win = { isSecureContext: true, listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash: '#home', origin: ORIGIN, host: 'breaker.lan:8080' };
  const history = { replaceState(state, unused, url) { location.hash = url; } };
  const fetch = async (url) => {
    if (url === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (url === '/v1/auth/login') return reply(200, loginAnswer({}).body);
    if (url === '/v1/auth/devices') return reply(200, { devices: [] });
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
    register: fakeView, reset: fakeView, transcriptions: fakeView, download: fakeView, mic: fakeView,
    settings: fakeView, settingsSections: fakeView, admin: () => ({ refreshStatus() {} }),
    devices: mountDevices,
  };
  const page = initSitePage({
    document: doc, window: win, location, history, fetch, crypto, clipboard: { writeText: async () => {} },
    mounts, store, channelFactory: null,
  });
  await settle();
  const el = doc.elements;
  async function signIn() {
    el['login-username'].value = 'account sample';
    el['login-password'].value = 'typed sample text';
    await el['login-form'].fire('submit');
    await settle();
  }
  // Moves to the devices route, as a hash change does, and lets the view load.
  async function openDevices() {
    location.hash = '#devices';
    for (const l of win.listeners) if (l.type === 'hashchange') l.fn();
    await settle();
  }
  return { page, el, signIn, openDevices };
}

test('a kept sign-in shows the closing-a-tab sentence in the devices view', async () => {
  const site = await mountSite({ store: mapStore(), box: true });
  await site.signIn();
  await site.openDevices();
  assert.equal(site.el['site-kept'].hidden, false, 'the kept line is hidden for a kept sign-in');
  const text = allText(site.el['devices-root']);
  assert.ok(text.includes(MESSAGES.empty), 'the devices view did not mount');
  assert.ok(text.includes(SENTENCE), 'the devices view does not show the sentence for a kept sign-in');
});

test('an unticked sign-in shows no closing-a-tab sentence in the devices view', async () => {
  const site = await mountSite({ store: mapStore(), box: false });
  await site.signIn();
  await site.openDevices();
  assert.equal(site.el['site-kept'].hidden, true, 'the kept line is shown for an unticked sign-in');
  const text = allText(site.el['devices-root']);
  assert.ok(text.includes(MESSAGES.empty), 'the devices view did not mount');
  assert.equal(text.includes(SENTENCE), false, 'the devices view shows the sentence for an unticked sign-in');
});

test('with no store the closing-a-tab sentence is absent from the devices view', async () => {
  const site = await mountSite({ store: null, box: true });
  await site.signIn();
  await site.openDevices();
  assert.equal(site.el['site-kept'].hidden, true, 'the kept line is shown with no store');
  const text = allText(site.el['devices-root']);
  assert.ok(text.includes(MESSAGES.empty), 'the devices view did not mount');
  assert.equal(text.includes(SENTENCE), false, 'the devices view shows the sentence with no store');
});
