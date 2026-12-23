import test from 'node:test';
import assert from 'node:assert/strict';
import { PAGE_MESSAGES, initSitePage } from '../../main/resources/web/js/site-page.js';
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

// Channels of one name in one process: a message reaches every other member, never the sender.
function channelBus() {
  const members = [];
  return {
    factory: (name) => {
      const member = {
        name,
        listeners: [],
        addEventListener(type, fn) { if (type === 'message') member.listeners.push(fn); },
        close() {},
        postMessage(data) {
          for (const other of members) {
            if (other !== member) queueMicrotask(() => { for (const fn of other.listeners) fn({ data }); });
          }
        },
      };
      members.push(member);
      return member;
    },
  };
}

// Lets the sign-in answer and the channel messages run to the end.
function settle() {
  return new Promise((resolve) => setTimeout(resolve, 0));
}

// One page on fakes. Its sign-in answers with the token given, and every logout request it sends is recorded with
// the Authorization header it carried.
async function mountTab({ channelFactory, token, hash = '#home' }) {
  const doc = fakeDocument(IDS);
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  const el = doc.elements;
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  const logouts = [];
  const win = { isSecureContext: true, listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash, origin: ORIGIN, host: 'breaker.lan:8080' };
  const history = { replaceState(state, unused, url) { location.hash = url; } };
  const fetch = async (url, init) => {
    if (url === '/v1/auth/logout') {
      logouts.push(init.headers.Authorization);
      return reply(204, null);
    }
    if (url === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (url === '/v1/auth/login') return reply(200, loginAnswer({ token }).body);
    if (url === '/v1/sync/pending-sealed') return reply(200, []);
    if (url === '/v1/auth/devices') return reply(200, []);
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
    settings: fakeView, download: fakeView, mic: fakeView, settingsSections: fakeView,
    admin: () => ({ refreshStatus() {} }),
  };
  const clipboard = { writeText: async () => {} };
  initSitePage({ document: doc, window: win, location, history, fetch, crypto, clipboard, mounts, store: null, channelFactory });
  await settle();
  async function signIn() {
    el['login-username'].value = 'account one';
    el['login-password'].value = 'typed sample text';
    await el['login-form'].fire('submit');
  }
  async function signOut() {
    await el['nav-logout'].fire('click');
    await settle();
  }
  return { el, logouts, signIn, signOut };
}

test('a tab signed in with its own token sends that token to logout once when another tab signs out', async () => {
  const bus = channelBus();
  const first = await mountTab({ channelFactory: bus.factory, token: 'token-first-tab' });
  const second = await mountTab({ channelFactory: bus.factory, token: 'token-second-tab' });
  await first.signIn();
  await second.signIn();
  assert.equal(second.el['nav-logout'].hidden, false, 'the second tab is signed in before the other tab signs out');
  await first.signOut();
  assert.deepEqual(second.logouts, ['Bearer token-second-tab'], 'the second tab logs out its own token exactly once');
  assert.equal(second.el['login-card'].hidden, false, 'the second tab shows the signed-out view');
  assert.equal(second.el['login-status'].textContent, PAGE_MESSAGES.signed_out);
});

test('a tab with no session sends no logout when another tab signs out', async () => {
  const bus = channelBus();
  const first = await mountTab({ channelFactory: bus.factory, token: 'token-first-tab' });
  const idle = await mountTab({ channelFactory: bus.factory, token: 'token-idle-tab' });
  await first.signIn();
  await first.signOut();
  assert.deepEqual(idle.logouts, [], 'the tab without a session sends no logout');
  assert.equal(idle.el['login-status'].textContent, PAGE_MESSAGES.signed_out);
});
