// The leave-home tests. A take that is running when the visitor leaves the home view, signs
// out or closes the page is stopped at once: the capture is released, the cap timer is cleared
// and nothing is uploaded. The page runs on the same fakes as the home wiring tests. The
// microphone card is the real view, built over a fake capture, a fake net and fake timers, so
// the take is started and left through the card's own controls.

import test from 'node:test';
import assert from 'node:assert/strict';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { mountMic } from '../../main/resources/web/js/mic-view.js';
import { BOX_PUB, KEK, VERIFIER, loginAnswer, poisoned, saltAnswer } from './signin-fixtures.mjs';
import { fakeDocument } from './site-dom-fixtures.mjs';

const TOKEN = 'tok-leave-home';
const ORIGIN = 'http://page.test:8080';
const HOST = 'page.test:8080';

const IDS = [
  'view-home', 'view-reset', 'view-setup', 'view-history', 'view-devices', 'view-settings', 'view-download',
  'nav-history', 'nav-devices', 'nav-settings', 'nav-login', 'nav-logout', 'nav-signout', 'site-banner', 'site-who',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card', 'register-card',
  'mic-root', 'mic-card', 'server-value', 'last-dictation-row', 'last-dictation-value', 'transcript-card', 'last-transcript',
  'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root',
  'admin-wrapper', 'admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root', 'admin-service-root', 'admin-git-tag-root', 'admin-updates-root',
];

const flush = () => new Promise((resolve) => setImmediate(resolve));

function reply(status, body) {
  return { status, json: async () => body };
}

// One take on fakes: a capture that counts its starts and stops, a net that counts its uploads,
// and timers the test fires by hand. Firing the timers runs every cap timer that has not been cleared.
function fakeTake() {
  const calls = { start: 0, stop: 0, upload: 0 };
  let timers = new Map();
  let nextHandle = 1;
  return {
    calls,
    capture: {
      async start() {
        calls.start += 1;
        return null;
      },
      stop() {
        calls.stop += 1;
        return Int16Array.of(100, -100, 300);
      },
    },
    net: {
      async upload() {
        calls.upload += 1;
        return Object.freeze({ outcome: 'FAILED' });
      },
      async pollJob() {
        return Object.freeze({ outcome: 'FAILED' });
      },
    },
    setTimeout(fn) {
      const handle = nextHandle;
      nextHandle += 1;
      timers.set(handle, fn);
      return handle;
    },
    clearTimeout(handle) {
      timers.delete(handle);
    },
    fireTimers() {
      const pending = [...timers.values()];
      timers = new Map();
      for (const fn of pending) fn();
    },
  };
}

// A signed-in page with the real microphone card. The take is shared, so a test reads its calls.
function mountPage() {
  const doc = fakeDocument(IDS);
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  globalThis.document = doc;
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  const take = fakeTake();
  const win = { isSecureContext: true, listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash: '', origin: ORIGIN, host: HOST };
  const history = { replaceState(state, unused, url) { location.hash = url; } };
  const fetch = async (url) => {
    if (url === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (url === '/v1/auth/login') return reply(200, loginAnswer().body);
    if (url === '/v1/sync/pending-sealed') return reply(200, []);
    return reply(204, null);
  };
  const crypto = {
    available: true,
    derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }),
    boxPublicKey: async () => new Uint8Array(BOX_PUB),
  };
  const record = (root) => {
    root.appendChild(globalThis.document.createElement('div'));
    return { load: async () => {} };
  };
  const mounts = {
    register: (root) => record(root),
    reset: (root) => record(root),
    transcriptions: (root) => record(root),
    devices: (root) => record(root),
    settings: (root) => record(root),
    download: (root) => record(root),
    settingsSections: (root) => record(root),
    mic: (root, deps) => mountMic(root, {
      ...deps,
      capture: take.capture,
      net: take.net,
      isSecureContext: () => true,
      setTimeout: (fn) => take.setTimeout(fn),
      clearTimeout: (handle) => take.clearTimeout(handle),
    }),
    admin: (roots) => {
      for (const root of Object.values(roots)) root.appendChild(globalThis.document.createElement('div'));
      return { refreshStatus: async () => {} };
    },
  };
  initSitePage({ document: doc, window: win, location, history, fetch, crypto, clipboard: { writeText: async () => {} }, mounts });
  const el = doc.elements;
  async function signIn() {
    el['login-username'].value = 'account one';
    el['login-password'].value = 'typed sample text';
    await el['login-form'].fire('submit');
  }
  async function navigate(next) {
    location.hash = next;
    for (const l of win.listeners) if (l.type === 'hashchange') l.fn();
    await flush();
  }
  return { el, take, win, signIn, navigate };
}

// Signs in, opens home and starts a take with the card's own button.
async function recordingOnHome() {
  const page = mountPage();
  await page.signIn();
  await page.navigate('#home');
  page.el['mic-root'].children[0].click();
  await flush();
  assert.equal(page.take.calls.start, 1, 'the take did not start on home');
  return page;
}

test('leaving home stops a running take once', async () => {
  const page = await recordingOnHome();
  await page.navigate('#history');
  assert.equal(page.take.calls.stop, 1, 'leaving home did not stop the capture');
});

test('leaving home sends nothing when the cap timer fires afterwards', async () => {
  const page = await recordingOnHome();
  await page.navigate('#history');
  page.take.fireTimers();
  await flush();
  assert.equal(page.take.calls.upload, 0, 'a take left on another view reached the upload');
});

test('signing out stops a running take', async () => {
  const page = await recordingOnHome();
  await page.el['nav-logout'].fire('click');
  assert.equal(page.take.calls.stop, 1, 'signing out did not stop the capture');
});

test('closing the page stops a running take', async () => {
  const page = await recordingOnHome();
  for (const l of page.win.listeners) if (l.type === 'pagehide') l.fn();
  await flush();
  assert.equal(page.take.calls.stop, 1, 'closing the page did not stop the capture');
});

test('the microphone mount has a dispose that stops a running take and sends nothing', async () => {
  const take = fakeTake();
  globalThis.document = fakeDocument([]);
  const root = globalThis.document.createElement('div');
  const mount = mountMic(root, {
    getToken: () => TOKEN,
    isSecureContext: () => true,
    capture: take.capture,
    net: take.net,
    setTimeout: (fn) => take.setTimeout(fn),
    clearTimeout: (handle) => take.clearTimeout(handle),
  });
  root.children[0].click();
  await flush();
  assert.equal(take.calls.start, 1, 'the take did not start');
  assert.equal(typeof mount.dispose, 'function', 'the microphone mount has no dispose');
  mount.dispose();
  await flush();
  assert.equal(take.calls.stop, 1, 'dispose did not stop the capture');
  take.fireTimers();
  await flush();
  assert.equal(take.calls.upload, 0, 'dispose left a take that reached the upload');
});
