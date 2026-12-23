import test from 'node:test';
import assert from 'node:assert/strict';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { fakeDocument, fakeElement } from './site-dom-fixtures.mjs';
import { mountRegister } from '../../main/resources/web/js/register-view.js';

const IDS = [
  'view-home', 'view-reset', 'view-history', 'view-devices', 'view-settings', 'view-download',
  'nav-history', 'nav-devices', 'nav-settings', 'nav-login', 'nav-logout', 'nav-signout', 'site-banner', 'site-who',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card', 'view-setup',
  'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root',
  'admin-wrapper', 'admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root', 'admin-service-root', 'admin-git-tag-root', 'admin-updates-root',
];

// The home page on fakes, with the setup screen opened and its mount supplied by the test.
function openSetup(mountRegister) {
  const document = fakeDocument(IDS);
  const location = { hash: '', origin: 'http://breaker.lan:8080' };
  const history = { replaceState(state, unused, url) { location.hash = url; } };
  const window = { listeners: [], addEventListener(type, fn) { window.listeners.push({ type, fn }); } };
  const fetch = async () => { throw new Error('no network in this test'); };
  const crypto = { available: true, derive: async () => null, boxPublicKey: async () => null };
  initSitePage({ document, window, location, history, fetch, crypto, mounts: { register: mountRegister } });
  location.hash = '#setup';
  for (const l of window.listeners) if (l.type === 'hashchange') l.fn();
}

test('the setup screen submit gets the button and button-primary classes', () => {
  let submit = null;
  openSetup((root) => {
    globalThis.document = fakeDocument(IDS);
    const view = mountRegister(root, { register: { run: async () => ({ ok: false, message: 'no account' }) }, onRegistered: () => {} });
    submit = view.submit;
  });
  assert.equal(submit.className, 'button button-primary');
});

test('a button in the setup screen that is not a submit keeps its own class', () => {
  let other = null;
  openSetup((root) => {
    other = fakeElement('button');
    other.type = 'button';
    root.appendChild(other);
  });
  assert.equal(other.className, '');
});
