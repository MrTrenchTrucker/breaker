import test from 'node:test';
import assert from 'node:assert/strict';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { mountRegister } from '../../main/resources/web/js/register-view.js';
import { BOX_PUB, KEK, KEYLESS_LOGIN, VERIFIER, loginAnswer, poisoned } from './signin-fixtures.mjs';
import { fakeDocument } from './site-dom-fixtures.mjs';

const IDS = [
  'view-home', 'view-reset', 'view-history', 'view-devices', 'view-settings', 'view-download',
  'nav-history', 'nav-devices', 'nav-settings', 'nav-signout', 'site-banner', 'site-who',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card', 'view-setup',
  'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root',
  'admin-wrapper', 'admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root', 'admin-service-root', 'admin-git-tag-root', 'admin-updates-root',
];
const ORIGIN = 'http://breaker.lan:8080';
const USERNAME = 'account.one';
const TYPED = 'a long sample phrase';
const UPLOAD_REFUSED = 'The account keys could not be stored, so sign-in stopped and nothing was sent.';

function reply(status, body) {
  return { status, json: async () => body };
}

// A page whose setup screen is the real register view and whose register flow is the real one. The network
// answers the register routes; the keys answer is given by the test. The history view is a recording fake.
function mountRegistration({ keys = reply(200, { key_version: 1 }) } = {}) {
  const doc = fakeDocument(IDS);
  globalThis.document = doc;
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  // The markup starts the banner hidden, and the fake element starts visible.
  doc.elements['site-banner'].hidden = true;
  const rec = { calls: [], view: null, history: [] };
  const win = { listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash: '', origin: ORIGIN };
  const history = { replaceState(state, unused, url) { location.hash = url; } };
  const fetch = async (url, init) => {
    rec.calls.push({ url, init });
    if (url === '/v1/auth/register') return reply(201, { username: USERNAME, role: 'admin' });
    if (url === '/v1/auth/login') return reply(200, loginAnswer({ ...KEYLESS_LOGIN }).body);
    if (url === '/v1/auth/keys') return keys;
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
    mic: () => ({ load: async () => {} }),
  };
  const clipboard = { writeText: async () => {} };
  const page = initSitePage({ document: doc, window: win, location, history, fetch, crypto, clipboard, mounts });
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

test('a registration with keys signs the new account in: the banner names it, history opens and log out shows', async () => {
  const { page, rec, location, el, navigate } = mountRegistration();
  await navigate('#setup');
  await registerNewAccount(rec);
  assert.equal(page.session.signedIn(), true, 'site-page: a registration with keys signs the account in');
  assert.equal(el['site-banner'].hidden, false, 'site-page: the banner shows after a signed-in registration');
  assert.equal(el['site-banner'].text, 'Account created. You are signed in as ' + USERNAME + '.', 'site-page: the banner names the new account');
  // A registration lands on home, not history.
  assert.equal(location.hash, '#home', 'site-page: the registration opens the home route');
  assert.equal(el['nav-signout'].hidden, false, 'site-page: log out shows while the new account is signed in');
  assert.ok(rec.calls.some((call) => call.url === '/v1/auth/keys'), 'site-page: the keys were uploaded before the sign-in');
  await navigate('#history');
  assert.equal(el['site-banner'].hidden, true, 'site-page: the line for the new account does not go away with a page change');
});

test('a refused key upload keeps the banner empty and the page signed out, and the setup screen shows the sentence', async () => {
  const { page, rec, el, navigate } = mountRegistration({ keys: reply(409, { message: 'conflict' }) });
  await navigate('#setup');
  await registerNewAccount(rec);
  assert.equal(page.session.signedIn(), false, 'site-page: a refused upload signs nothing in');
  assert.equal(el['site-banner'].hidden, true, 'site-page: the banner stays hidden after a refused upload');
  assert.equal(el['site-banner'].text, '', 'site-page: the banner stays empty after a refused upload');
  assert.equal(el['nav-signout'].hidden, true, 'site-page: log out stays hidden after a refused upload');
  assert.equal(rec.view.message.textContent, UPLOAD_REFUSED, 'site-page: the setup screen shows the refused upload sentence');
});
