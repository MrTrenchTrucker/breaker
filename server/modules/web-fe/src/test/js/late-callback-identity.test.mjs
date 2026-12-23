// The page's callbacks for a view's 401 and for a committed password change act only on the session that the view
// is mounted in. A reply that comes back after that session has ended, and after another session has signed in,
// leaves the session that is signed in at that time alone. The page, the history view and the password change are
// the real modules, on fakes for the browser and the server.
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
  'nav-history', 'nav-devices', 'nav-settings', 'nav-login', 'nav-logout', 'nav-signout', 'site-banner', 'site-who', 'site-kept',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card', 'login-keep', 'view-setup',
  'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root', 'mic-root',
  'admin-wrapper', 'admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root', 'admin-service-root', 'admin-git-tag-root', 'admin-updates-root',
];
const ORIGIN = 'http://breaker.lan:8080';
const TYPED = 'typed sample text';
const NEW_TEXT = 'new sample phrase';
const FIRST_TOKEN = 'first-session-token';
const SECOND_TOKEN = 'second-session-token';

function reply(status, body) {
  return { status, json: async () => body ?? null, text: async () => (body === undefined ? '' : JSON.stringify(body)) };
}

// The server on fakes. Each sign-in is given the next token of the two. Each call is kept with its path, its method and
// the bearer it carried. The history list answers the given status, and the password change answers a committed change.
function serverFor({ listStatus = 200 } = {}) {
  const server = { calls: [] };
  const tokens = [FIRST_TOKEN, SECOND_TOKEN];
  let logins = 0;
  server.fetch = async (url, init) => {
    const { pathname } = new URL(url, ORIGIN);
    const headers = (init && init.headers) || {};
    server.calls.push({ path: pathname, method: (init && init.method) || 'GET', bearer: headers.Authorization ?? null });
    if (pathname === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (pathname === '/v1/auth/login') {
      const token = tokens[Math.min(logins, tokens.length - 1)];
      logins += 1;
      return reply(200, loginAnswer({ token }).body);
    }
    if (pathname === '/v1/auth/devices') return reply(200, { devices: [] });
    if (pathname === '/v1/transcriptions') {
      if (listStatus !== 200) return reply(listStatus, null);
      return reply(200, { items: [rowOf({ clientId: CLIENT_A, keyVersion: 1, text: 'first row' })], more: false, next: null });
    }
    if (pathname === '/v1/auth/change-password') return reply(200, { key_version: 2 });
    if (pathname === '/v1/sync/pending-sealed') return reply(200, []);
    return reply(204, null);
  };
  return server;
}

// Makes the first call to one path wait. The call is recorded when it is made, and it answers the reply given to
// hold.release(). Every other call goes to the server as it is.
function holdFirst(server, path) {
  const inner = server.fetch;
  const hold = {};
  const answer = new Promise((resolve) => { hold.release = resolve; });
  let held = false;
  server.fetch = async (url, init) => {
    const { pathname } = new URL(url, ORIGIN);
    if (pathname !== path || held) return inner(url, init);
    held = true;
    await inner(url, init);
    return answer;
  };
  return hold;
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

// A page on fakes. The history view is the real one and the settings section is the real password change section, so a
// committed change and a 401 reach the page's own handlers.
async function mountPage({ store, server = serverFor() } = {}) {
  const doc = fakeDocument(IDS);
  globalThis.document = doc;
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  doc.elements['login-keep'].checked = false;
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  const win = { isSecureContext: true, listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash: '#home', origin: ORIGIN, host: 'breaker.lan:8080' };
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
  // The person ticks the keep box before signing in; the page starts with the box unticked, as the markup does.
  p.el['login-keep'].checked = true;
  p.el['login-username'].value = 'account sample';
  p.el['login-password'].value = TYPED;
  await p.el['login-form'].fire('submit');
  await settle();
}

async function signOut(p) {
  await p.el['nav-logout'].fire('click');
  await settle();
}

// Moves the page to the settings view, as a hash change does.
async function openSettings(p) {
  p.location.hash = '#settings';
  for (const l of p.win.listeners) if (l.type === 'hashchange') l.fn();
  await settle();
}

// Moves the page to the history view, as openSettings does for settings, so the list request is made.
async function openHistory(p) {
  p.location.hash = '#history';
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
  // The change waits on the held answer, so the submit is not awaited here: the test releases the answer itself.
  form.fire('submit');
  await settle();
}

test('a 401 that comes back for an earlier session leaves the session that signed in after it signed in', async () => {
  const store = mapStore();
  const server = serverFor();
  const hold = holdFirst(server, '/v1/transcriptions');
  const page = await mountPage({ store, server });
  await signIn(page);
  // The sign-in lands on home, so the history view is opened to make its list request.
  await openHistory(page);
  assert.equal(server.calls.filter((call) => call.path === '/v1/transcriptions').length, 1, 'the history list request is missing');
  await signOut(page);
  await signIn(page);
  assert.equal(page.page.session.signedIn(), true, 'the second sign-in did not sign in');
  hold.release(reply(401, null));
  await settle();
  assert.equal(page.page.session.signedIn(), true, 'a 401 for the earlier session signed out the session that is signed in');
  assert.equal(store.slot.has('record'), true, 'a 401 for the earlier session emptied the kept copy of the session that is signed in');
});

test('a password change that completes for an earlier session sends no logout for the session that signed in after it', async () => {
  const store = mapStore();
  const server = serverFor();
  const hold = holdFirst(server, '/v1/auth/change-password');
  const page = await mountPage({ store, server });
  await signIn(page);
  await openSettings(page);
  await submitChange(page);
  assert.equal(server.calls.some((call) => call.path === '/v1/auth/change-password'), true, 'the password change did not reach the server');
  await signOut(page);
  await signIn(page);
  assert.equal(page.page.session.signedIn(), true, 'the second sign-in did not sign in');
  hold.release(reply(200, { key_version: 2 }));
  await settle();
  const logouts = server.calls.filter((call) => call.path === '/v1/auth/logout');
  assert.equal(logouts.some((call) => call.bearer === `Bearer ${SECOND_TOKEN}`), false, 'the change for the earlier session logged out the token of the session that is signed in');
  assert.equal(page.page.session.signedIn(), true, 'a change for the earlier session signed out the session that is signed in');
  assert.equal(store.slot.has('record'), true, 'a change for the earlier session emptied the kept copy of the session that is signed in');
});

test('a 401 while the session is the current one drops it and empties the kept copy', async () => {
  const store = mapStore();
  const server = serverFor();
  const hold = holdFirst(server, '/v1/transcriptions');
  const page = await mountPage({ store, server });
  await signIn(page);
  // The sign-in lands on home, so the history view is opened to make its list request.
  await openHistory(page);
  assert.equal(page.page.session.signedIn(), true, 'the sign-in did not sign in');
  hold.release(reply(401, null));
  await settle();
  assert.equal(page.page.session.signedIn(), false, 'a 401 for the current session did not drop it');
  assert.equal(store.slot.has('record'), false, 'a 401 for the current session left the kept copy');
  assert.equal(page.el['login-status'].textContent, PAGE_MESSAGES.session_ended);
});
