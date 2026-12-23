import test from 'node:test';
import assert from 'node:assert/strict';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { BOX_PUB, KEK, VERIFIER, loginAnswer, saltAnswer } from './signin-fixtures.mjs';
import { fakeDocument } from './site-dom-fixtures.mjs';

const IDS = [
  'view-home', 'view-reset', 'view-history', 'view-devices', 'view-settings', 'view-download', 'view-setup',
  'nav-history', 'nav-devices', 'nav-settings', 'nav-login', 'nav-logout', 'nav-signout', 'site-banner', 'site-who',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card',
  'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root', 'mic-root',
  'admin-wrapper', 'admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root', 'admin-service-root', 'admin-git-tag-root', 'admin-updates-root',
];
const VIEWS = ['home', 'setup', 'history', 'devices', 'settings', 'download', 'reset'];
const ORIGIN = 'http://example.test';

function reply(status, body) {
  return { status, json: async () => body };
}

function visible(el) {
  return VIEWS.filter((name) => el['view-' + name].hidden === false);
}

// A page on fakes, signed out. The network answers the sign-in routes; every view is a stub that
// only fills its own root, so the test sees which view is shown and nothing else.
function mountSite() {
  const doc = fakeDocument(IDS);
  const attributes = {};
  doc.documentElement = {
    setAttribute(name, value) { attributes[name] = value; },
    getAttribute(name) { return Object.hasOwn(attributes, name) ? attributes[name] : null; },
    removeAttribute(name) { delete attributes[name]; },
  };
  globalThis.document = doc;
  const win = { isSecureContext: true, listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash: '#home', origin: ORIGIN, host: 'example.test' };
  const history = { replaceState(state, unused, url) { location.hash = url; } };
  const fetch = async (url) => {
    if (url === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (url === '/v1/auth/login') return reply(200, loginAnswer({}).body);
    if (url === '/v1/sync/pending-sealed') return reply(200, []);
    return reply(204, null);
  };
  const crypto = {
    available: true,
    derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }),
    boxPublicKey: async () => new Uint8Array(BOX_PUB),
  };
  const stub = (root) => { root.appendChild(globalThis.document.createElement('div')); return { load: async () => {}, dispose() {} }; };
  const mounts = {
    register: stub, reset: stub, transcriptions: stub, devices: stub, download: stub, settings: stub,
    settingsSections: stub, mic: stub, admin: () => ({ refreshStatus() {} }),
  };
  initSitePage({ document: doc, window: win, location, history, fetch, crypto, clipboard: null, mounts });
  const el = doc.elements;
  return { el, location, win };
}

async function signedInSite() {
  const site = mountSite();
  const { el } = site;
  el['login-username'].value = 'account one';
  el['login-password'].value = 'typed sample text';
  await el['login-form'].fire('submit');
  return site;
}

test('signing in opens the home view, not history', async () => {
  const { el, location } = await signedInSite();
  assert.deepEqual(visible(el), ['home'], 'site-page: a sign-in shows the home view');
  assert.equal(location.hash, '#home', 'site-page: a sign-in writes the home fragment');
  assert.equal(el['view-history'].hidden, true, 'site-page: the history view stays hidden after a sign-in');
});

test('after a sign-in, the history view opens by its own link', async () => {
  const { el, location, win } = await signedInSite();
  location.hash = '#history';
  for (const l of win.listeners) if (l.type === 'hashchange') l.fn();
  assert.deepEqual(visible(el), ['history'], 'site-page: #history opens the history view by link');
});
