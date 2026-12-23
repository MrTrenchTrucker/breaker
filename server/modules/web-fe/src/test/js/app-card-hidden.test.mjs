import test from 'node:test';
import assert from 'node:assert/strict';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { hideWithoutRelease } from '../../main/resources/web/js/download.js';
import { BOX_PUB, KEK, VERIFIER, poisoned } from './signin-fixtures.mjs';
import { fakeDocument } from './site-dom-fixtures.mjs';

const IDS = [
  'view-home', 'view-reset', 'view-history', 'view-devices', 'view-settings', 'view-download',
  'nav-history', 'nav-devices', 'nav-settings', 'nav-download', 'nav-login', 'nav-logout', 'nav-signout', 'site-banner', 'site-who',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card', 'view-setup', 'download-card',
  'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root', 'mic-root',
  'admin-wrapper', 'admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root', 'admin-service-root', 'admin-git-tag-root', 'admin-updates-root',
];
const ORIGIN = 'http://breaker.lan:8080';
const MANIFEST = '/v1/updates/latest.json';
const GOOD_BODY = { version: '1.2.3', notes: 'Notes for this release.', sha256: 'a'.repeat(64), apk_url: '/releases/breaker.apk' };

function reply(status, body) {
  return { status, json: async () => body };
}

// Lets the page's one load-time call settle before the test looks at the elements.
const settle = () => new Promise((resolve) => setImmediate(resolve));

// A page on fakes. The manifest answer is chosen by mode: ok, none, error, throw, timeout or bad. Browser storage is
// poisoned, so any touch of it fails the test.
function mountPage({ mode = 'ok' } = {}) {
  const doc = fakeDocument(IDS);
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  globalThis.document = doc;
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  const rec = { calls: [], mounted: [] };
  const win = { listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash: '', origin: ORIGIN };
  const history = { replaceState(state, unused, url) { location.hash = url; } };
  const fetch = async (url, init) => {
    rec.calls.push({ url, init });
    if (url !== MANIFEST) return reply(204, null);
    if (mode === 'none') return reply(404, null);
    if (mode === 'error') return reply(500, null);
    if (mode === 'throw') throw new Error('network down');
    if (mode === 'timeout') {
      if (init.signal.aborted) throw init.signal.reason;
      return new Promise(() => {});
    }
    if (mode === 'bad') return reply(200, { ...GOOD_BODY, sha256: 'not-a-hash' });
    return reply(200, GOOD_BODY);
  };
  const crypto = {
    available: true,
    derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }),
    boxPublicKey: async () => new Uint8Array(BOX_PUB),
  };
  const record = (name) => (root) => {
    rec.mounted.push({ name, root });
    return { load: async () => {} };
  };
  const mounts = {
    register: record('register'), reset: record('reset'), transcriptions: record('history'), devices: record('devices'), settings: record('settings'), download: record('download'), mic: record('mic'),
    settingsSections: record('settingsSections'),
    admin: () => ({ refreshStatus: async () => {} }),
  };
  initSitePage({ document: doc, window: win, location, history, fetch, crypto, clipboard: { writeText: async () => {} }, mounts });
  return { el: doc.elements, rec };
}

test('a good manifest answer leaves Get the App shown', async () => {
  const { el } = mountPage({ mode: 'ok' });
  await settle();
  assert.equal(el['nav-download'].hidden, false);
  assert.equal(el['download-card'].hidden, false);
});

test('a 404 from the manifest hides the nav link and the home card', async () => {
  const { el } = mountPage({ mode: 'none' });
  await settle();
  assert.equal(el['nav-download'].hidden, true);
  assert.equal(el['download-card'].hidden, true);
});

test('a 500 from the manifest hides Get the App', async () => {
  const { el } = mountPage({ mode: 'error' });
  await settle();
  assert.equal(el['nav-download'].hidden, true);
  assert.equal(el['download-card'].hidden, true);
});

test('a thrown fetch hides Get the App', async () => {
  const { el } = mountPage({ mode: 'throw' });
  await settle();
  assert.equal(el['nav-download'].hidden, true);
  assert.equal(el['download-card'].hidden, true);
});

test('a call that the timeout ends hides Get the App', async () => {
  const realTimeout = AbortSignal.timeout;
  AbortSignal.timeout = () => {
    const controller = new AbortController();
    controller.abort(new Error('timeout'));
    return controller.signal;
  };
  try {
    const { el, rec } = mountPage({ mode: 'timeout' });
    await settle();
    assert.equal(rec.calls[0].init.signal.aborted, true);
    assert.equal(el['nav-download'].hidden, true);
    assert.equal(el['download-card'].hidden, true);
  } finally {
    AbortSignal.timeout = realTimeout;
  }
});

test('a 200 body that does not read as a release hides Get the App', async () => {
  const { el } = mountPage({ mode: 'bad' });
  await settle();
  assert.equal(el['nav-download'].hidden, true);
  assert.equal(el['download-card'].hidden, true);
});

test('the page makes one manifest GET at load with no Authorization header and no sign-in call', async () => {
  const { rec } = mountPage({ mode: 'ok' });
  await settle();
  assert.deepEqual(rec.calls.map((call) => call.url), [MANIFEST]);
  assert.equal(rec.calls[0].init.method, 'GET');
  assert.equal(rec.calls[0].init.headers, undefined);
  assert.equal(rec.calls.some((call) => call.url.startsWith('/v1/auth/')), false);
});

// The exported check on its own, with a fake fetch that answers each call with the given answer.
function directFetch(answer) {
  const calls = [];
  const fetchFn = async (url, init) => {
    calls.push({ url, init });
    return answer();
  };
  return { fetchFn, calls };
}

test('hideWithoutRelease keeps the elements shown for a good release, with one GET and no headers', async () => {
  const { fetchFn, calls } = directFetch(() => reply(200, GOOD_BODY));
  const element = { hidden: false };
  await hideWithoutRelease(fetchFn, ORIGIN, [element]);
  assert.equal(element.hidden, false);
  assert.equal(calls.length, 1);
  assert.equal(calls[0].url, MANIFEST);
  assert.equal(calls[0].init.method, 'GET');
  assert.equal(calls[0].init.credentials, 'omit');
  assert.equal(calls[0].init.headers, undefined);
});

test('hideWithoutRelease hides the elements for a 404, a 500, a throw and a bad body, and skips a null entry', async () => {
  const answers = [
    () => reply(404, null),
    () => reply(500, null),
    () => { throw new Error('network down'); },
    () => reply(200, { ...GOOD_BODY, sha256: 'not-a-hash' }),
  ];
  for (const answer of answers) {
    const { fetchFn } = directFetch(answer);
    const element = { hidden: false };
    await hideWithoutRelease(fetchFn, ORIGIN, [element, null]);
    assert.equal(element.hidden, true);
  }
});
