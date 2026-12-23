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
const ORIGIN = 'http://breaker.lan:8080';
const TYPED = 'typed sample text';
const NEW_TEXT = 'new sample phrase';

function reply(status, body) {
  return { status, json: async () => body ?? null, text: async () => (body === undefined ? '' : JSON.stringify(body)) };
}

// The server on fakes. The sign-in, the probe and the logout answer as the site does; the history list and the
// password change answer the given statuses. Every path called is kept in order.
function serverFor({ listStatus = 200, probeStatus = 200 } = {}) {
  const server = { calls: [] };
  server.fetch = async (url) => {
    const { pathname } = new URL(url, ORIGIN);
    server.calls.push(pathname);
    if (pathname === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (pathname === '/v1/auth/login') return reply(200, loginAnswer({}).body);
    if (pathname === '/v1/auth/devices') return reply(probeStatus, []);
    if (pathname === '/v1/transcriptions') {
      if (listStatus !== 200) return reply(listStatus, null);
      return reply(200, { items: [rowOf({ clientId: CLIENT_A, keyVersion: 1, text: 'first row' })], more: false, next: null });
    }
    if (pathname === '/v1/auth/change-password') return reply(200, { key_version: 2 });
    if (pathname === '/v1/sync') return reply(204, null);
    if (pathname === '/v1/sync/pending-sealed') return reply(200, []);
    return reply(204, null);
  };
  return server;
}

// A store with the wipe-pending marker of session-store.js: a wipe that answers false keeps the record and sets the
// marker, and the next restore wipes first and hands out nothing. Each wipe answers the next of the given answers,
// and true once they run out. A true answer empties the slot.
function wipingStore(answers = []) {
  const slot = new Map();
  const queue = [...answers];
  let pending = false;
  function wipeOnce() {
    const answer = queue.length > 0 ? queue.shift() : true;
    if (answer) {
      slot.clear();
      pending = false;
    } else {
      pending = true;
    }
    return answer;
  }
  return {
    slot,
    available: () => true,
    persist: async (record) => { slot.set('record', record); return true; },
    restore: async () => {
      if (pending) {
        wipeOnce();
        return null;
      }
      return slot.has('record') ? slot.get('record') : null;
    },
    wipe: async () => wipeOnce(),
  };
}

// Lets the sign-in answer, the restore, the wipes and the view loads run to the end.
function settle() {
  return new Promise((resolve) => setTimeout(resolve, 0));
}

// A page on fakes. The history view is the real one, and the settings sections are the real password change
// section, so a 401 and a committed change reach the page's own onSignedOut.
async function mountPage({ store, hash = '#home', server = serverFor() } = {}) {
  const doc = fakeDocument(IDS);
  // The real history view reads the global document, as site-page.test.mjs does for its mounts.
  globalThis.document = doc;
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  doc.elements['login-keep'].checked = false;
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  const win = { isSecureContext: true, listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash, origin: ORIGIN, host: 'breaker.lan:8080' };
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

function pagehide(p) {
  for (const l of p.win.listeners) if (l.type === 'pagehide') l.fn();
}

test('a committed password change empties the store, and the next page shows signed out with no login request', async () => {
  const store = wipingStore();
  const first = await mountPage({ store });
  await signIn(first);
  assert.equal(store.slot.has('record'), true, 'the kept sign-in is not stored before the change');
  first.location.hash = '#settings';
  for (const l of first.win.listeners) if (l.type === 'hashchange') l.fn();
  await settle();
  const nodes = walk(first.el['settings-root']);
  const byId = (id) => nodes.find((node) => node.getAttribute('id') === id);
  const form = nodes.find((node) => node.tag === 'form');
  assert.ok(form, 'the password change form is not on the settings view');
  byId('password-change-current').value = TYPED;
  byId('password-change-new').value = NEW_TEXT;
  byId('password-change-repeat').value = NEW_TEXT;
  await form.fire('submit');
  await settle();
  assert.equal(first.page.session.signedIn(), false, 'the session remains signed in after the change');
  assert.equal(store.slot.has('record'), false, 'the store keeps the kept sign-in after the change');
  assert.equal(first.el['login-status'].textContent, 'Your password was changed. Sign in with the new password.');
  assert.ok(!first.el['login-status'].textContent.includes(PAGE_MESSAGES.session_ended), 'the line reads as a fault');
  const next = await mountPage({ store, hash: '#history', server: serverFor() });
  assert.equal(next.el['login-card'].hidden, false, 'the next page does not show the signed-out view');
  assert.equal(next.el['nav-signout'].hidden, true);
  assert.equal(next.server.calls.some((p) => p === '/v1/auth/login' || p === '/v1/auth/salt'), false, 'the next page asked for a login');
  assert.equal(next.server.calls.includes('/v1/auth/devices'), false, 'the next page probed a token the change ended');
});

test('a 401 from the history list empties the store, and the next page shows signed out', async () => {
  const store = wipingStore();
  const first = await mountPage({ store, server: serverFor({ listStatus: 401 }) });
  await signIn(first);
  // A sign-in lands on home; the history list is opened by its link after it.
  first.location.hash = '#history';
  for (const l of first.win.listeners) if (l.type === 'hashchange') l.fn();
  await settle();
  assert.equal(first.page.session.signedIn(), false, 'the 401 from the history list did not end the session');
  assert.equal(store.slot.has('record'), false, 'the 401 left the kept sign-in in the store');
  assert.equal(first.el['login-status'].textContent, PAGE_MESSAGES.session_ended);
  const next = await mountPage({ store, hash: '#history', server: serverFor() });
  assert.equal(next.el['login-card'].hidden, false, 'the next page does not show the signed-out view');
  assert.equal(next.server.calls.includes('/v1/auth/devices'), false, 'the next page probed a token the 401 ended');
});

test('a sign-out whose wipe answers false leaves the wipe owed, and the next page does not restore', async () => {
  // The owed state on the same session instance (a restore that wipes first) is covered by web-session-restore.test.mjs.
  const store = wipingStore([false, false]);
  const first = await mountPage({ store });
  await signIn(first);
  await first.el['nav-signout'].fire('click');
  await settle();
  assert.equal(first.page.session.wipeOwed(), true, 'the failed wipe is not owed');
  assert.equal(store.slot.has('record'), true, 'the failed wipe removed the record');
  const next = await mountPage({ store, hash: '#history', server: serverFor() });
  assert.equal(next.el['login-card'].hidden, false, 'the next page restored a sign-in the failed wipe left behind');
  assert.equal(next.el['nav-signout'].hidden, true);
  assert.equal(next.server.calls.includes('/v1/auth/devices'), false, 'the next page probed the token the failed wipe left behind');
});

// Wipe answers in call order: the sign-in takes true, Sign out takes false, the restore of the next page takes true.
test('a later wipe that answers true empties the store, and the pages after it do not restore', async () => {
  // The first wipe answer belongs to the sign-in that clears the slot before it stores; the second to Sign out.
  const store = wipingStore([true, false, true]);
  const first = await mountPage({ store });
  await signIn(first);
  await first.el['nav-signout'].fire('click');
  await settle();
  assert.equal(store.slot.has('record'), true, 'the failed wipe removed the record');
  const next = await mountPage({ store, hash: '#history', server: serverFor() });
  assert.equal(next.el['login-card'].hidden, false, 'the next page does not show the signed-out view');
  assert.equal(store.slot.has('record'), false, 'the later wipe did not empty the store');
  const third = await mountPage({ store, hash: '#history', server: serverFor() });
  assert.equal(third.el['login-card'].hidden, false, 'the page after the later wipe shows signed in');
  assert.equal(third.server.calls.includes('/v1/auth/devices'), false, 'the page after the later wipe probed a token');
});
