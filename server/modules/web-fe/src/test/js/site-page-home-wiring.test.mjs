// The Home wiring tests. The page module brings the microphone card into the home view for a
// signed-in session, the router empties the card root when the visitor leaves home, and the page
// and its import map carry the microphone modules. The page runs on fakes: the network answers the
// sign-in routes and the views are recording spies, so a test sees what each view mounts with.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { BOX_PUB, DEK, KEK, VERIFIER, loginAnswer, poisoned, saltAnswer } from './signin-fixtures.mjs';
import { fakeDocument } from './site-dom-fixtures.mjs';

const IDS = [
  'view-home', 'view-reset', 'view-setup', 'view-history', 'view-devices', 'view-settings', 'view-download',
  'nav-history', 'nav-devices', 'nav-settings', 'nav-login', 'nav-logout', 'site-banner', 'site-who',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card', 'register-card',
  'mic-root', 'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root',
  'admin-wrapper', 'admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root', 'admin-service-root', 'admin-git-tag-root', 'admin-updates-root',
];
const ORIGIN = 'http://breaker.lan:8080';

function reply(status, body) {
  return { status, json: async () => body };
}

// A page on fakes with the microphone card among the recording spies and the mic root in the id list.
function mountPage({ hash = '' } = {}) {
  const doc = fakeDocument(IDS);
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  globalThis.document = doc;
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  const rec = { calls: [], mounted: [] };
  const win = { isSecureContext: true, listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash, origin: ORIGIN };
  const history = { replaceState(state, unused, url) { location.hash = url; } };
  const fetch = async (url, init) => {
    rec.calls.push({ url, init });
    if (url === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (url === '/v1/auth/login') return reply(200, loginAnswer().body);
    if (url === '/v1/sync/pending-sealed') return reply(200, []);
    return reply(204, null);
  };
  const crypto = {
    available: true,
    derive: async (typed, salt) => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }),
    boxPublicKey: async () => new Uint8Array(BOX_PUB),
  };
  const record = (name) => (root, deps) => {
    rec.mounted.push({ name, root, deps, token: deps.getToken ? deps.getToken() : null });
    root.appendChild(globalThis.document.createElement('div'));
    return { load: async () => {} };
  };
  const mounts = {
    register: record('register'), reset: record('reset'), transcriptions: record('history'), devices: record('devices'), settings: record('settings'), download: record('download'),
    settingsSections: record('settingsSections'), mic: record('mic'),
    admin: (roots, deps) => {
      rec.mounted.push({ name: 'admin', root: roots, deps, token: deps.getToken() });
      for (const root of Object.values(roots)) root.appendChild(globalThis.document.createElement('div'));
      return { refreshStatus: async () => {} };
    },
  };
  const clipboard = { writeText: async () => {} };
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

// -- the microphone card on home --

test('the mic card mounts on home for a signed-in session', async () => {
  const page = mountPage();
  await page.signIn();
  await page.navigate('#home');
  const mount = page.rec.mounted.find((m) => m.name === 'mic');
  assert.ok(mount, 'the mic card is not mounted on home');
  assert.equal(mount.root, page.el['mic-root']);
  assert.equal(typeof mount.deps.getToken, 'function');
  assert.equal(mount.deps.baseUrl, '');
});

test('the mic card is not mounted on home while signed out', () => {
  const page = mountPage();
  assert.equal(page.rec.mounted.some((m) => m.name === 'mic'), false);
});

test('leaving home empties the mic root', async () => {
  const page = mountPage();
  await page.signIn();
  await page.navigate('#home');
  assert.ok(page.el['mic-root'].children.length > 0, 'the mic card is not on the home root');
  await page.navigate('#devices');
  assert.equal(page.el['mic-root'].children.length, 0, 'the mic root kept its card after leaving home');
});

// -- the page and the import map carry the microphone modules --

const PAGE_HTML = readFileSync(new URL('../../main/resources/web/index.html', import.meta.url), 'utf8');
const PAGE_JS = readFileSync(new URL('../../main/resources/web/js/site-page.js', import.meta.url), 'utf8');

test('the import map carries the microphone modules', () => {
  assert.ok(PAGE_HTML.includes('"/js/mic-flow.js"'), 'the import map has no microphone flow entry');
  assert.ok(PAGE_HTML.includes('"/js/mic-view.js"'), 'the import map has no microphone view entry');
});

test('the page module brings in the microphone view', () => {
  assert.ok(PAGE_JS.includes("import { mountMic } from './mic-view.js'"), 'the page module does not bring in the microphone view');
  assert.ok(PAGE_JS.includes('mic: mountMic'), 'the page module does not wire the microphone view into its mounts');
  assert.ok(PAGE_JS.includes("home: $('mic-root')"), 'the page module does not carry the microphone root on home');
});
