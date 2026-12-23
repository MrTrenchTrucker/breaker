import test from 'node:test';
import assert from 'node:assert/strict';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { BOX_PUB, KEK, VERIFIER, loginAnswer, poisoned, saltAnswer } from './signin-fixtures.mjs';
import { copyDocument, clipboardFake } from './site-copy-fixtures.mjs';

// The page these tests mount. The sign-in routes answer from the shared sign-in
// fixtures; the views are recording fakes, so a test reads the copy helper the page
// hands to the history view. Browser storage is poisoned, so any touch of it fails
// the test. The three switches a copy run reads are the secure mark on the window,
// the clipboard object and the copy command on the document.
const IDS = [
  'view-home', 'view-reset', 'view-history', 'view-devices', 'view-settings', 'view-download',
  'nav-history', 'nav-devices', 'nav-settings', 'nav-login', 'nav-logout', 'nav-signout', 'site-banner', 'site-who',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card', 'view-setup',
  'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root', 'mic-root',
  'admin-wrapper', 'admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root', 'admin-service-root', 'admin-git-tag-root', 'admin-updates-root',
];

function reply(status, body) {
  return { status, json: async () => body };
}

// A page on fakes. The secure mark is given by the caller: true for a secure page,
// false for a plain http page, and left out for a page without the mark. The
// document can be replaced by the caller, so a test can own the copy command itself.
function mountCopyPage({ secure, clipboard = clipboardFake(), document = null } = {}) {
  const doc = document ?? copyDocument();
  globalThis.document = doc;
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  for (const id of IDS) {
    if (doc.getElementById(id) === null) doc.elements[id] = doc.createElement('div');
  }
  const rec = { mounted: [] };
  const win = { isSecureContext: secure, listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash: '', origin: 'http://breaker.lan:8080' };
  const hist = { replaceState(state, unused, url) { location.hash = url; } };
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
  const record = (name) => (root, deps) => {
    rec.mounted.push({ name, root, deps });
    root.appendChild(doc.createElement('div'));
    return { load: async () => {} };
  };
  const mounts = {
    register: record('register'), reset: record('reset'), transcriptions: record('history'),
    devices: record('devices'), settings: record('settings'), download: record('download'),
    settingsSections: record('settingsSections'), mic: record('mic'),
    admin: (roots) => { rec.mounted.push({ name: 'admin', root: roots }); return { refreshStatus: async () => {} }; },
  };
  const page = initSitePage({ document: doc, window: win, location, history: hist, fetch, crypto, clipboard, mounts });
  async function signIn() {
    doc.getElementById('login-username').value = 'account one';
    doc.getElementById('login-password').value = 'typed sample text';
    await doc.getElementById('login-form').fire('submit');
  }
  return { page, document: doc, win, rec, signIn, location };
}

// The copy helper the page hands to the history view, once a sign-in lands there.
async function copyOf(options) {
  const mounted = mountCopyPage(options);
  await mounted.signIn();
  // A sign-in lands on home; the history view is opened by its link first.
  mounted.location.hash = '#history';
  for (const l of mounted.win.listeners) if (l.type === 'hashchange') l.fn();
  const entry = mounted.rec.mounted.find((item) => item.name === 'history');
  assert.ok(entry, 'the history view is mounted after the sign-in');
  return { ...mounted, copy: entry.deps.copy };
}

test('a secure page copies through the clipboard and builds no temporary field', async () => {
  const clipboard = clipboardFake();
  const { copy, document } = await copyOf({ secure: true, clipboard });
  assert.equal(await copy('hello there'), 'COPIED');
  assert.deepEqual(clipboard.written, ['hello there']);
  assert.deepEqual(document.commands, [], 'the secure path never calls the copy command');
  assert.equal(document.body.children.length, 0, 'the secure path builds no temporary field');
});

test('a secure page whose clipboard refuses answers FAILED and never calls the copy command', async () => {
  const { copy, document } = await copyOf({ secure: true, clipboard: clipboardFake({ fails: true }) });
  assert.equal(await copy('hello there'), 'FAILED');
  assert.deepEqual(document.commands, [], 'a refused clipboard does not fall through to the command');
  assert.equal(document.body.children.length, 0);
});

test('a plain http page copies through the temporary field and the copy command', async () => {
  const clipboard = clipboardFake();
  const document = copyDocument({ commandAnswers: { copy: true } });
  const { copy } = await copyOf({ secure: false, clipboard, document });
  assert.equal(await copy('hello there'), 'COPIED');
  assert.deepEqual(clipboard.written, [], 'the http path never touches the clipboard');
  assert.deepEqual(document.commands, ['copy']);
  assert.equal(document.body.children.length, 0, 'the temporary field is removed after the copy');
});

test('the temporary field of the http path carries the text and is readonly', async () => {
  const document = copyDocument({ commandAnswers: { copy: true } });
  const seen = [];
  const realExec = document.execCommand;
  document.execCommand = (name) => {
    seen.push({ name, fields: document.body.children.slice() });
    return realExec(name);
  };
  const { copy } = await copyOf({ secure: false, clipboard: null, document });
  assert.equal(await copy('hello there'), 'COPIED');
  assert.equal(seen.length, 1);
  assert.equal(seen[0].name, 'copy');
  assert.equal(seen[0].fields.length, 1, 'the field is on the page while the command runs');
  const field = seen[0].fields[0];
  assert.equal(field.tag, 'textarea');
  assert.equal(field.value, 'hello there');
  assert.equal(field.readOnly, true, 'the temporary field is readonly');
  assert.equal(document.body.children.length, 0, 'the temporary field is removed after the copy');
});

test('a page without a secure mark copies through the temporary field even with a clipboard object', async () => {
  const clipboard = clipboardFake();
  const document = copyDocument({ commandAnswers: { copy: true } });
  const { copy } = await copyOf({ clipboard, document });
  assert.equal(await copy('hello there'), 'COPIED');
  assert.deepEqual(clipboard.written, [], 'the http path never touches the clipboard');
  assert.deepEqual(document.commands, ['copy']);
  assert.equal(document.body.children.length, 0, 'the temporary field is removed after the copy');
});

test('a page with no clipboard and no copy command answers FAILED and throws nothing', async () => {
  const document = copyDocument({ withCommand: false });
  const { copy } = await copyOf({ secure: false, clipboard: null, document });
  assert.equal(await copy('hello there'), 'FAILED');
  assert.equal(document.body.children.length, 0, 'no temporary field is left behind');
});

test('a secure page with no clipboard copies through the temporary field', async () => {
  const document = copyDocument({ commandAnswers: { copy: true } });
  const { copy } = await copyOf({ secure: true, clipboard: null, document });
  assert.equal(await copy('hello there'), 'COPIED');
  assert.deepEqual(document.commands, ['copy']);
  assert.equal(document.body.children.length, 0, 'the temporary field is removed after the copy');
});

test('a copy command that refuses answers FAILED and the temporary field is removed', async () => {
  const document = copyDocument({ commandAnswers: { copy: false } });
  const { copy } = await copyOf({ secure: false, clipboard: null, document });
  assert.equal(await copy('hello there'), 'FAILED');
  assert.deepEqual(document.commands, ['copy']);
  assert.equal(document.body.children.length, 0, 'the temporary field is removed after a refused copy');
});

test('a copy command that throws answers FAILED and the temporary field is removed', async () => {
  const document = copyDocument({});
  document.execCommand = () => { throw new Error('the command is gone'); };
  const { copy } = await copyOf({ secure: false, clipboard: null, document });
  assert.equal(await copy('hello there'), 'FAILED');
  assert.equal(document.body.children.length, 0, 'the temporary field is removed after a thrown command');
});
