import test from 'node:test';
import assert from 'node:assert/strict';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { mountRegister } from '../../main/resources/web/js/register-view.js';
import { BOX_PUB, KEK, KEYLESS_LOGIN, VERIFIER, loginAnswer, poisoned } from './signin-fixtures.mjs';
import { fakeDocument } from './site-dom-fixtures.mjs';

const IDS = [
  'view-home', 'view-reset', 'view-history', 'view-devices', 'view-settings', 'view-download',
  'nav-history', 'nav-devices', 'nav-settings', 'nav-login', 'nav-logout', 'nav-signout', 'site-banner', 'site-who', 'site-kept',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card', 'login-keep', 'view-setup',
  'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root',
  'admin-wrapper', 'admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root', 'admin-service-root', 'admin-git-tag-root', 'admin-updates-root',
];
const ORIGIN = 'http://breaker.lan:8080';
const USERNAME = 'account.one';
const TYPED = 'a long sample phrase';

function reply(status, body) {
  return { status, json: async () => body };
}

// A map-backed stand-in for the browser session store: persist keeps the record it is given, restore hands it
// back, and wipe empties the slot. The slot is the stored row the tests read. A write answers after a macrotask,
// the way an asynchronous browser store does.
function mapStore() {
  const slot = new Map();
  return {
    slot,
    available: () => true,
    persist: async (record) => { await settle(); slot.set('record', record); return true; },
    restore: async () => (slot.has('record') ? slot.get('record') : null),
    wipe: async () => { slot.delete('record'); return true; },
  };
}

// Lets the keep write and the render it triggers run to the end.
function settle() {
  return new Promise((resolve) => setTimeout(resolve, 0));
}

// A page whose setup screen is the real register view and whose register flow is the real one, with a session
// store and the keep box in the given state. The network answers the register routes; the history view is a fake.
function mountRegistration({ store, box }) {
  const doc = fakeDocument(IDS);
  globalThis.document = doc;
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  // The markup starts the banner and the keep line hidden, and the fake elements start visible.
  doc.elements['site-banner'].hidden = true;
  doc.elements['site-kept'].hidden = true;
  doc.elements['login-keep'].checked = box;
  const rec = { calls: [], view: null, history: [] };
  const win = { listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash: '', origin: ORIGIN };
  const history = { replaceState(state, unused, url) { location.hash = url; } };
  const fetch = async (url, init) => {
    rec.calls.push({ url, init });
    if (url === '/v1/auth/register') return reply(201, { username: USERNAME, role: 'admin' });
    if (url === '/v1/auth/login') return reply(200, loginAnswer({ ...KEYLESS_LOGIN }).body);
    if (url === '/v1/auth/keys') return reply(200, { key_version: 1 });
    return reply(204, null);
  };
  const crypto = {
    available: true,
    derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }),
    boxPublicKey: async () => new Uint8Array(BOX_PUB),
  };
  const mounts = {
    register: (root, deps) => { rec.view = mountRegister(root, deps); return rec.view; },
    transcriptions: (root) => { rec.history.push(root); },
    // Home mounts the microphone card; this fixture records its root and mounts nothing into it.
    mic: (root) => { rec.home = root; },
  };
  const clipboard = { writeText: async () => {} };
  const page = initSitePage({ document: doc, window: win, location, history, fetch, crypto, clipboard, mounts, store });
  async function navigate(next) {
    location.hash = next;
    for (const l of win.listeners) if (l.type === 'hashchange') l.fn();
  }
  return { page, rec, location, el: doc.elements, navigate };
}

async function registerNewAccount(rec) {
  rec.view.username.value = USERNAME;
  rec.view.password.value = TYPED;
  await rec.view.form.fire('submit');
}

test('a registration with the keep box ticked shows the signed in on this browser line once the keep write settles', async () => {
  const store = mapStore();
  const { page, rec, el, navigate } = mountRegistration({ store, box: true });
  await navigate('#setup');
  await registerNewAccount(rec);
  await settle();
  assert.equal(page.session.signedIn(), true, 'site-page: a registration with keys signs the account in');
  assert.equal(store.slot.has('record'), true, 'site-page: a kept registration is written to the store');
  assert.equal(el['site-kept'].hidden, false, 'site-page: the signed in on this browser line shows for a kept registration');
});
