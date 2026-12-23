import test from 'node:test';
import assert from 'node:assert/strict';
import { PAGE_MESSAGES, initSitePage } from '../../main/resources/web/js/site-page.js';
import { MESSAGES as SESSION_MESSAGES } from '../../main/resources/web/js/web-session.js';
import { BOX_PUB, DEK, KEK, VERIFIER, isZero, loginAnswer, poisoned, saltAnswer, sessionText } from './signin-fixtures.mjs';
import { fakeDocument } from './site-dom-fixtures.mjs';

const IDS = [
  'view-home', 'view-reset', 'view-history', 'view-devices', 'view-settings', 'view-download',
  'nav-history', 'nav-devices', 'nav-settings', 'nav-login', 'nav-logout', 'nav-signout', 'site-banner', 'site-who',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card', 'view-setup',
  'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root', 'mic-root',
  'admin-wrapper', 'admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root', 'admin-service-root', 'admin-git-tag-root', 'admin-updates-root',
];
const ORIGIN = 'http://breaker.lan:8080';

function reply(status, body) {
  return { status, json: async () => body };
}

// A page on fakes. The network answers the sign-in routes; the four views are recording fakes, so a test sees what
// each was mounted with. Browser storage is poisoned, so any touch of it fails the test.
function mountPage({ loginBody = {}, loginStatus = 200, available = true, hash = '', clipboardFails = false, theme = null } = {}) {
  const doc = fakeDocument(IDS);
  const attributes = theme === null ? {} : { 'data-theme': theme };
  doc.documentElement = { setAttribute(name, value) { attributes[name] = value; }, getAttribute(name) { return Object.hasOwn(attributes, name) ? attributes[name] : null; }, removeAttribute(name) { delete attributes[name]; } };
  globalThis.document = doc;
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  const rec = { calls: [], mounted: [], replaced: [], copied: [], derived: [], attributes };
  const win = { listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash, origin: ORIGIN };
  const history = {
    replaceState(state, unused, url) { rec.replaced.push(url); location.hash = url; },
  };
  const fetch = async (url, init) => {
    rec.calls.push({ url, init });
    if (url === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (url === '/v1/auth/login') return reply(loginStatus, loginStatus === 200 ? loginAnswer(loginBody).body : null);
    if (url === '/v1/sync/pending-sealed') return reply(200, []);
    return reply(204, null);
  };
  const crypto = {
    available,
    derive: async (typed, salt) => {
      rec.derived.push(new Uint8Array(salt));
      return { kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) };
    },
    boxPublicKey: async () => new Uint8Array(BOX_PUB),
  };
  const record = (name) => (root, deps) => {
    rec.mounted.push({ name, root, deps, dek: deps.dek ? new Uint8Array(deps.dek) : null, token: deps.getToken ? deps.getToken() : null });
    root.appendChild(globalThis.document.createElement('div'));
    return { load: async () => {} };
  };
  const mounts = {
    register: record('register'), reset: record('reset'), transcriptions: record('history'), devices: record('devices'), settings: record('settings'), download: record('download'),
    settingsSections: record('settingsSections'), mic: record('mic'),
    admin: (roots, deps) => {
      rec.mounted.push({ name: 'admin', root: roots, deps, token: deps.getToken() });
      for (const root of Object.values(roots)) root.appendChild(globalThis.document.createElement('div'));
      return { refreshStatus: async () => { rec.refreshed = (rec.refreshed || 0) + 1; } };
    },
  };
  const clipboard = {
    writeText: async (text) => { if (clipboardFails) throw new Error('denied'); rec.copied.push(text); },
  };
  const page = initSitePage({ document: doc, window: win, location, history, fetch, crypto, clipboard, mounts });
  const el = doc.elements;
  async function signIn(typed = 'typed sample text') {
    el['login-username'].value = 'account one';
    el['login-password'].value = typed;
    return el['login-form'].fire('submit');
  }
  async function navigate(next) {
    location.hash = next;
    for (const l of win.listeners) if (l.type === 'hashchange') l.fn();
  }
  return { page, el, rec, win, location, doc, signIn, navigate };
}

const visible = (el) => ['home', 'history', 'devices', 'settings', 'download'].filter((n) => el['view-' + n].hidden === false);
const mountedNames = (rec) => rec.mounted.map((m) => m.name);

test('an admin sees the admin link, and #admin mounts the panel into its roots including updates-root', async () => {
  const page = mountPage({ loginBody: { role: 'admin' } });
  await page.signIn();
  assert.equal(page.el['nav-settings'].hidden, false, 'the admin sections are reached through settings');
  await page.navigate('#admin');
  assert.deepEqual(visible(page.el), ['settings']);
  const mount = page.rec.mounted.find((m) => m.name === 'admin');
  assert.equal(mount.token, sessionText);
  assert.deepEqual(Object.keys(mount.root).sort(), ['gitTag', 'service', 'settings', 'status', 'store', 'tokens', 'updates', 'users']);
  assert.equal(mount.root.updates, page.el['admin-updates-root']);
  assert.equal(page.rec.refreshed, 1);
});

test('leaving the admin view empties all admin roots including updates-root', async () => {
  const page = mountPage({ loginBody: { role: 'admin' } });
  await page.signIn();
  await page.navigate('#admin');
  await page.navigate('#devices');
  for (const id of ['admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root', 'admin-service-root', 'admin-git-tag-root', 'admin-updates-root']) {
    assert.equal(page.el[id].children.length, 0, id);
  }
});
