// The website page driven through its real login form, with the record upload answering 429. The pending list
// answers a pending row that the page's real unseal and encrypt accept, so only the answer to POST /v1/sync changes
// between the cases. The observable is the sign-in banner, which carries the conversion counts.
import test from 'node:test';
import assert from 'node:assert/strict';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { encodeBase64Padded } from '../../main/resources/web/js/signin-link.js';
import { seal } from '../../main/resources/web/js/signin-seal.js';
import { x25519 } from '../../main/resources/web/js/vendor/noble-curves/ed25519.js';
import { CLIENT_ID as PENDING_ID } from './conversion-fixtures.mjs';
import {
  BOX_KEY, BOX_PUB, KEK, VERIFIER, loginAnswer, poisoned, saltAnswer,
} from './signin-fixtures.mjs';
import { fakeDocument } from './site-dom-fixtures.mjs';

const IDS = [
  'view-home', 'view-reset', 'view-history', 'view-devices', 'view-settings', 'view-download',
  'nav-history', 'nav-devices', 'nav-settings', 'nav-login', 'nav-logout', 'nav-signout', 'site-banner', 'site-who',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card', 'view-setup',
  'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root', 'mic-root',
  'admin-wrapper', 'admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root', 'admin-service-root', 'admin-git-tag-root', 'admin-updates-root',
];
const ORIGIN = 'https://example.test';
const CONVERTED_BANNER = 'Pending transcriptions: 1 converted, 0 skipped, 0 failed.';
const NOT_CONFIRMED_BANNER = 'Pending transcriptions: 0 converted, 0 skipped, 1 failed.';
const PENDING_ROUTE = '/v1/sync/pending-sealed';
const UPLOAD_ROUTE = '/v1/sync';

const PENDING_BODY = new TextEncoder().encode(JSON.stringify({
  v: 1,
  text: 'a pending transcription',
  source: 'server',
  model: 'whisper',
  duration_ms: 12,
  created_at: '2026-01-02T03:04:05.000Z',
}));

// A pending row sealed to the public key of the stored box key the page unwraps.
function pendingRows() {
  const recipientPublic = x25519.getPublicKey(new Uint8Array(BOX_KEY));
  const sealedBox = seal(PENDING_BODY, recipientPublic, new Uint8Array(BOX_KEY));
  return [{ id: PENDING_ID, sealed_box: encodeBase64Padded(sealedBox), created_at: '2026-01-02T03:04:05.000Z' }];
}

// A fake response: a status, the Retry-After header text or null, and a json and text answer.
function reply(status, body = null, retryAfter = null) {
  return {
    status,
    headers: { get: (name) => (name === 'Retry-After' ? retryAfter : null) },
    json: async () => body,
    text: async () => '',
  };
}

// A page on fakes. The sign-in routes answer from the stored keys, the pending list answers the row, and the
// upload answers what the test passes. Browser storage is poisoned, so any touch of it fails the test.
function mountPage(uploadAnswer) {
  const doc = fakeDocument(IDS);
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  const calls = [];
  const win = { listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash: '', origin: ORIGIN };
  const history = { replaceState(state, unused, url) { location.hash = url; } };
  const fetch = async (url, init) => {
    calls.push({ url, body: init.body === undefined ? null : JSON.parse(init.body) });
    if (url === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (url === '/v1/auth/login') return reply(200, loginAnswer().body);
    if (url === PENDING_ROUTE) return reply(200, pendingRows());
    if (url === UPLOAD_ROUTE) return uploadAnswer();
    return reply(204);
  };
  const crypto = {
    available: true,
    derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }),
    boxPublicKey: async () => new Uint8Array(BOX_PUB),
  };
  const drawn = (root) => {
    root.appendChild(doc.createElement('div'));
    return { load: async () => {} };
  };
  const mounts = {
    register: drawn,
    reset: drawn,
    transcriptions: drawn,
    devices: drawn,
    download: drawn,
    settings: drawn,
    mic: drawn,
    passwordChange: drawn,
    admin: () => ({ refreshStatus: async () => {} }),
  };
  const clipboard = { writeText: async () => {} };
  const page = initSitePage({ document: doc, window: win, location, history, fetch, crypto, clipboard, mounts });
  return { page, el: doc.elements, calls };
}

async function signIn(m) {
  m.el['login-username'].value = 'account one';
  m.el['login-password'].value = 'typed sample text';
  return m.el['login-form'].fire('submit');
}

const uploadCalls = (m) => m.calls.filter((call) => call.url === UPLOAD_ROUTE);
const visible = (el) => ['home', 'history', 'devices', 'settings', 'download'].filter((n) => el['view-' + n].hidden === false);

test('control: a 204 on the upload confirms the pending row and the banner counts it as converted', async () => {
  const m = mountPage(async () => reply(204));
  await signIn(m);
  assert.equal(uploadCalls(m).length, 1);
  assert.equal(uploadCalls(m)[0].body.client_id, PENDING_ID);
  assert.equal(m.el['site-banner'].hidden, false);
  assert.equal(m.el['site-banner'].text, CONVERTED_BANNER);
  assert.equal(m.page.session.signedIn(), true);
});

test('a 429 with Retry-After 7 leaves the pending row unconfirmed and the sign-in still ends normally', async () => {
  const m = mountPage(async () => reply(429, null, '7'));
  await signIn(m);
  assert.equal(uploadCalls(m).length, 1);
  assert.equal(m.el['site-banner'].hidden, false);
  assert.equal(m.el['site-banner'].text, NOT_CONFIRMED_BANNER);
  assert.equal(m.page.session.signedIn(), true);
  // A sign-in lands on the home view.
  assert.deepEqual(visible(m.el), ['home']);
  assert.equal(m.el['login-status'].text, '');
});

test('a 429 with no Retry-After leaves the pending row unconfirmed and the sign-in still ends normally', async () => {
  const m = mountPage(async () => reply(429));
  await signIn(m);
  assert.equal(uploadCalls(m).length, 1);
  assert.equal(m.el['site-banner'].hidden, false);
  assert.equal(m.el['site-banner'].text, NOT_CONFIRMED_BANNER);
  assert.equal(m.page.session.signedIn(), true);
  // A sign-in lands on the home view.
  assert.deepEqual(visible(m.el), ['home']);
  assert.equal(m.el['login-status'].text, '');
});
