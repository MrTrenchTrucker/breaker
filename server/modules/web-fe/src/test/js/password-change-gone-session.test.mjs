// A sign-out in the middle of a password change. When it comes before the change request, no change is sent. When it
// comes later, no row goes out with the token of another person, and the home view tells of the change.
// The page, the form and the flow are the real modules.
import test from 'node:test';
import assert from 'node:assert/strict';
import { PAGE_MESSAGES, initSitePage } from '../../main/resources/web/js/site-page.js';
import { mountPasswordChangeSection } from '../../main/resources/web/js/password-change-mount.js';
import { fakeDocument, walk } from './site-dom-fixtures.mjs';
import { BASE, NEW_TEXT, OLD_TEXT, USER, createServer, crypto } from './password-change-waiting-fixtures.mjs';

const IDS = [
  'view-home', 'view-reset', 'view-history', 'view-devices', 'view-settings', 'view-download', 'view-setup',
  'nav-history', 'nav-devices', 'nav-settings', 'nav-signout', 'site-banner', 'site-who', 'site-kept',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card', 'login-keep',
  'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root', 'mic-root',
  'admin-wrapper', 'admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root',
  'admin-service-root', 'admin-git-tag-root', 'admin-updates-root',
];
const NEXT = 'token of the next person';
const FIRST_LINE = 'Your password was changed. Sign in with the new password. Some transcriptions are finished when you sign in.';

const settle = () => new Promise((resolve) => { setTimeout(resolve, 0); });

// A signed-in page with two agent results waiting. duringUpload(phase) is called at the first upload before the change
// request and at the first one after it, before the server answers. A logout call is lost, as with a slow connection.
async function changeWith(duringUpload) {
  const server = await createServer();
  const doc = fakeDocument(IDS);
  globalThis.document = doc;
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  const win = { isSecureContext: true, listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash: '#home', origin: BASE, host: 'breaker.example' };
  const view = () => ({ load: async () => {}, refreshStatus: async () => {} });
  let hear = null;
  const { session } = initSitePage({
    document: doc,
    window: win,
    location,
    history: { replaceState(state, unused, url) { location.hash = url; } },
    fetch: async (url, init) => {
      if (url.endsWith('/v1/auth/logout')) throw new Error('no connection');
      return server.fetch(url, init);
    },
    crypto,
    clipboard: { writeText: async () => {} },
    channelFactory: () => ({ addEventListener: (type, fn) => { hear = fn; }, postMessage() {}, close() {} }),
    mounts: {
      register: view, reset: view, devices: view, settings: view, download: view, mic: view, transcriptions: view,
      admin: () => ({ refreshStatus() {} }),
      settingsSections: (root, deps) => mountPasswordChangeSection(root, deps),
    },
  });
  const el = doc.elements;
  el['login-username'].value = USER;
  el['login-password'].value = OLD_TEXT;
  await el['login-form'].fire('submit');
  assert.equal(session.signedIn(), true);
  server.addCopy(1);
  server.addCopy(2);
  const page = {
    server,
    session,
    home: el['login-status'],
    signOutElsewhere: () => hear({ data: { type: 'signed-out' } }),
    nextPerson: () => session.adopt({
      token: NEXT, dek: new Uint8Array(32).fill(5), keyVersion: 4, role: 'user', username: 'next.person',
    }),
  };
  const seen = new Set();
  server.onUpload = () => {
    const phase = server.changes.length === 0 ? 'before' : 'after';
    if (seen.has(phase)) return;
    seen.add(phase);
    duringUpload(phase, page);
  };
  location.hash = '#settings';
  for (const listener of win.listeners) if (listener.type === 'hashchange') listener.fn();
  const nodes = walk(el['settings-root']);
  const boxes = nodes.filter((node) => node.tag === 'input');
  [boxes[0].value, boxes[1].value, boxes[2].value] = [OLD_TEXT, NEW_TEXT, NEW_TEXT];
  await nodes.find((node) => node.tag === 'form').fire('submit');
  await settle();
  return page;
}

test('a sign-out before the change request: the password is not changed', async () => {
  const page = await changeWith((phase, p) => { if (phase === 'before') p.signOutElsewhere(); });
  assert.equal(page.server.changes.length, 0, 'the change request went out after the sign-out');
  assert.equal(page.home.text, PAGE_MESSAGES.signed_out);
});

test('a sign-out after the change request: the home view tells of the change', async () => {
  const page = await changeWith((phase, p) => { if (phase === 'after') p.signOutElsewhere(); });
  assert.equal(page.server.changes.length, 1);
  assert.equal(page.session.signedIn(), false);
  assert.equal(page.home.text, FIRST_LINE);
});

test('another person signs in while the rows go up: no row carries the token of that person, and the session stays', async () => {
  const page = await changeWith((phase, p) => {
    if (phase !== 'after') return;
    p.signOutElsewhere();
    p.nextPerson();
  });
  assert.equal(page.server.changes.length, 1);
  assert.deepEqual(page.server.events.filter((event) => event === 'upload ' + NEXT), []);
  assert.equal(page.session.username(), 'next.person');
  assert.ok(!page.home.writes.includes(FIRST_LINE), 'the next person reads the line of the first one');
});
