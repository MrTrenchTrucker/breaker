// The page's end of a committed password change when the logout call rejects, for example while the browser is
// offline. The server keeps the presenting session on a change, so the page sends one logout for the token the change
// used. A rejected logout is not retried: the store is emptied anyway and the page shows the signed-out view. The page,
// the history view and the password change are the real modules, on fakes for the browser and the server.
import test from 'node:test';
import assert from 'node:assert/strict';
import { PAGE_MESSAGES, initSitePage } from '../../main/resources/web/js/site-page.js';
import { mountTranscriptions } from '../../main/resources/web/js/transcriptions-view.js';
import { mountPasswordChangeSection } from '../../main/resources/web/js/password-change-mount.js';
import { BOX_PUB, KEK, VERIFIER, loginAnswer, poisoned, saltAnswer } from './signin-fixtures.mjs';
import { CLIENT_A, rowOf } from './transcriptions-fixtures.mjs';
import { fakeDocument, walk } from './site-dom-fixtures.mjs';

const IDS = [
  'view-home', 'view-reset', 'view-history', 'view-devices', 'view-settings', 'view-download',
  'nav-history', 'nav-devices', 'nav-settings', 'nav-signout', 'site-banner', 'site-who', 'site-kept',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card', 'login-keep', 'view-setup',
  'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root', 'mic-root',
  'admin-wrapper', 'admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root', 'admin-service-root', 'admin-git-tag-root', 'admin-updates-root',
];
const ORIGIN = 'http://site.example:8080';
const TYPED = 'typed sample text';
const NEW_TEXT = 'new sample phrase';

function reply(status, body) {
  return { status, json: async () => body ?? null, text: async () => (body === undefined ? '' : JSON.stringify(body)) };
}

// The server on fakes. Each call is kept with its path, its method and the bearer it carried. The password change
// answers a committed change, and the logout call rejects when logoutRejects is set, as an offline browser does.
function serverFor({ logoutRejects = false } = {}) {
  const server = { calls: [] };
  server.fetch = async (url, init) => {
    const { pathname } = new URL(url, ORIGIN);
    const headers = (init && init.headers) || {};
    server.calls.push({ path: pathname, method: (init && init.method) || 'GET', bearer: headers.Authorization ?? null });
    if (pathname === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (pathname === '/v1/auth/login') return reply(200, loginAnswer({}).body);
    if (pathname === '/v1/auth/devices') return reply(200, { devices: [] });
    if (pathname === '/v1/transcriptions') {
      return reply(200, { items: [rowOf({ clientId: CLIENT_A, keyVersion: 1, text: 'first row' })], more: false, next: null });
    }
    if (pathname === '/v1/auth/change-password') return reply(200, { key_version: 2 });
    if (pathname === '/v1/auth/logout' && logoutRejects) throw new TypeError('the network is offline');
    if (pathname === '/v1/sync/pending-sealed') return reply(200, []);
    return reply(204, null);
  };
  return server;
}

// A browser store on a map: persist keeps the record, restore hands it back, and wipe empties the slot.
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

// Lets the sign-in, the view loads and the change run to the end.
function settle() {
  return new Promise((resolve) => setTimeout(resolve, 0));
}

// Zero-delay timers run as usual. A timer with a delay is recorded and never run, so a retry with any delay is seen.
function recordTimers() {
  const real = globalThis.setTimeout;
  const scheduled = [];
  globalThis.setTimeout = (fn, ms = 0, ...args) => {
    scheduled.push(Number(ms));
    return Number(ms) === 0 ? real(fn, 0, ...args) : 0;
  };
  return { scheduled, restore: () => { globalThis.setTimeout = real; } };
}

// A page on fakes. The settings section is the real password change section, so a committed change reaches the
// page's own handler.
async function mountPage({ store, server = serverFor() } = {}) {
  const doc = fakeDocument(IDS);
  globalThis.document = doc;
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  doc.elements['login-keep'].checked = true;
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  const win = { isSecureContext: true, listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash: '#home', origin: ORIGIN, host: 'site.example:8080' };
  const history = { replaceState(state, unused, url) { location.hash = url; } };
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
    register: fakeView, reset: fakeView, devices: fakeView, settings: fakeView, download: fakeView, mic: fakeView,
    admin: () => ({ refreshStatus() {} }),
    transcriptions: mountTranscriptions,
    settingsSections: (root, deps) => mountPasswordChangeSection(root, deps),
  };
  const page = initSitePage({
    document: doc, window: win, location, history, fetch: server.fetch, crypto,
    clipboard: { writeText: async () => {} }, mounts, store, channelFactory: null,
  });
  await settle();
  return { page, el: doc.elements, server, store, win, location };
}

async function signIn(p) {
  p.el['login-username'].value = 'account sample';
  p.el['login-password'].value = TYPED;
  await p.el['login-form'].fire('submit');
  await settle();
}

// Moves the page to the settings view, as a hash change does.
async function openSettings(p) {
  p.location.hash = '#settings';
  for (const l of p.win.listeners) if (l.type === 'hashchange') l.fn();
  await settle();
}

// Fills and submits the password change form on the settings view.
async function submitChange(p) {
  const nodes = walk(p.el['settings-root']);
  const byId = (id) => nodes.find((node) => node.getAttribute('id') === id);
  const form = nodes.find((node) => node.tag === 'form');
  assert.ok(form, 'the password change form is not on the settings view');
  byId('password-change-current').value = TYPED;
  byId('password-change-new').value = NEW_TEXT;
  byId('password-change-repeat').value = NEW_TEXT;
  await form.fire('submit');
  await settle();
}

test('a committed password change whose logout is rejected sends one logout, never retries it, empties the store and shows signed out', async (t) => {
  const store = mapStore();
  const timers = recordTimers();
  t.after(timers.restore);
  const page = await mountPage({ store, server: serverFor({ logoutRejects: true }) });
  await signIn(page);
  await openSettings(page);
  const mark = timers.scheduled.length;
  await submitChange(page);
  const change = page.server.calls.find((call) => call.path === '/v1/auth/change-password');
  assert.ok(change, 'the password change did not reach the server');
  assert.match(change.bearer ?? '', /^Bearer .+/, 'the change carried no session token');
  // Extra turns of the event loop, so a retry scheduled after the rejection would have reached the server.
  await settle();
  await settle();
  await settle();
  assert.deepEqual(timers.scheduled.slice(mark).filter((ms) => ms > 0), [], 'the password change or its logout scheduled a timer with a delay');
  const logouts = page.server.calls.filter((call) => call.path === '/v1/auth/logout');
  assert.equal(logouts.length, 1, 'the logout call count after a rejected logout is not exactly one');
  assert.equal(logouts[0].method, 'POST', 'the logout is not a POST');
  assert.equal(logouts[0].bearer, change.bearer, 'the logout carried another token than the change');
  assert.equal(page.page.session.signedIn(), false, 'the session remains signed in after the change');
  assert.equal(store.slot.has('record'), false, 'the store keeps the kept sign-in after a rejected logout');
  assert.equal(page.el['login-card'].hidden, false, 'the page does not show the signed-out view');
  assert.equal(page.el['nav-signout'].hidden, true, 'the sign-out control is visible');
  assert.equal(page.el['login-status'].textContent, 'Your password was changed. Sign in with the new password.');
  assert.ok(!page.el['login-status'].textContent.includes(PAGE_MESSAGES.session_ended), 'the line reads as a fault');
});
