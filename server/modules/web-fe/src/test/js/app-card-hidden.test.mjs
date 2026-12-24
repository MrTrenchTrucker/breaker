import test from 'node:test';
import assert from 'node:assert/strict';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { BOX_PUB, KEK, VERIFIER, poisoned } from './signin-fixtures.mjs';
import { fakeDocument } from './site-dom-fixtures.mjs';

const IDS = [
  'view-home', 'view-reset', 'view-history', 'view-devices', 'view-settings', 'view-download',
  'nav-history', 'nav-devices', 'nav-settings', 'nav-download', 'nav-signout', 'site-banner', 'site-who',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card', 'view-setup',
  'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root', 'mic-root',
  'admin-wrapper', 'admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root', 'admin-service-root', 'admin-git-tag-root', 'admin-updates-root',
];
const ORIGIN = 'http://breaker.lan:8080';
const MANIFEST = '/v1/updates/latest.json';
const GOOD_BODY = { version: '1.2.3', notes: 'Notes for this release.', sha256: 'a'.repeat(64), apk_url: '/releases/breaker.apk' };

function reply(status, body) {
  return { status, json: async () => body };
}

// Lets every load-time call settle before the test looks at the elements.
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

test('Get the App stays in the menu whatever the manifest answers', async () => {
  for (const mode of ['ok', 'none', 'error', 'throw', 'timeout', 'bad']) {
    const { el } = mountPage({ mode });
    await settle();
    assert.equal(el['nav-download'].hidden, false, 'Get the App is hidden for the manifest answer ' + mode);
  }
});

test('the page asks for no manifest and signs nobody in at load', async () => {
  const { rec } = mountPage({ mode: 'ok' });
  await settle();
  assert.deepEqual(rec.calls.map((call) => call.url), ['/v1/auth/setup']);
});
