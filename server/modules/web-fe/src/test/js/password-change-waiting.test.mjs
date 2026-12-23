// The waiting step inside the password change flow, with injected faults: the zero-filled secrets, the broken
// opener, the refusals of the second sign-in, and the line the site shows for lost results. The server, the keys
// and the sealed boxes are those of the mounted-form test.
import test, { mock } from 'node:test';
import assert from 'node:assert/strict';
import { createPasswordChange } from '../../main/resources/web/js/password-change.js';
import { createPasswordChangeNet } from '../../main/resources/web/js/password-change-net.js';
import { wrapPrevious } from '../../main/resources/web/js/password-change-wrap.js';
import { createWaitingStep } from '../../main/resources/web/js/password-change-waiting.js';
import { createPendingSealedNet } from '../../main/resources/web/js/pending-sealed-net.js';
import { createConversion } from '../../main/resources/web/js/session-deps.js';
import { createRecordUpload } from '../../main/resources/web/js/conversion-upload.js';
import { createNet } from '../../main/resources/web/js/signin-net.js';
import { createBootstrapCrypto } from '../../main/resources/web/js/bootstrap-crypto.js';
import { checkPassword } from '../../main/resources/web/js/register-policy.js';
import { unseal } from '../../main/resources/web/js/unseal.js';
import { seal } from '../../main/resources/web/js/signin-seal.js';
import { unwrapKeys } from '../../main/resources/web/js/login-steps.js';
import { wipeBytes } from '../../main/resources/web/js/signin-link.js';
import { PAGE_MESSAGES, changedText } from '../../main/resources/web/js/site-text.js';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { mountPasswordChangeSection } from '../../main/resources/web/js/password-change-mount.js';
import { fakeDocument, walk } from './site-dom-fixtures.mjs';
import {
  BASE, NEW_TEXT, OLD_TEXT, OLD_VERSION, TOKEN, USER, createServer, crypto,
} from './password-change-waiting-fixtures.mjs';

const NEW_SALT = Uint8Array.from({ length: 16 }, (_, i) => 0x60 + i);

// The flow with a real waiting step. Every secret the run is handed or makes is kept in secrets.
function flowWith(server, overrides = {}) {
  const secrets = [];
  const keep = (...all) => secrets.push(...all);
  const net = createNet(server.fetch);
  const waiting = createWaitingStep({
    fetchList: createPendingSealedNet({ baseUrl: BASE, fetchFn: server.fetch }).fetchPendingSealed,
    login: net.login,
    logout: net.logout,
    unwrapKeys: (...args) => {
      const keys = unwrapKeys(...args);
      if (keys !== null) keep(keys.dek, keys.boxKey);
      return keys;
    },
    unseal,
    seal,
    boxPublicKey: crypto.boxPublicKey,
    createConversion,
    createUpload: (token) => createRecordUpload({ baseUrl: BASE, fetchFn: server.fetch, getToken: () => token }),
    wipe: wipeBytes,
    ...overrides,
  });
  const flow = createPasswordChange({
    net: createPasswordChangeNet({ baseUrl: BASE, fetchFn: server.fetch }),
    rows: { preflight: async () => ({ status: 'ok' }), run: async () => ({ failed: 0 }) },
    derive: async (...args) => {
      const keys = await crypto.derive(...args);
      keep(keys.kek, keys.verifier);
      return keys;
    },
    bootstrap: createBootstrapCrypto().bootstrap,
    randomBytes: () => Uint8Array.from(NEW_SALT),
    checkPassword,
    wrapPrevious,
    wipe: wipeBytes,
    waiting,
  });
  const run = (accepted) => flow.run({
    token: TOKEN, username: USER, oldDek: Uint8Array.from(server.dek), oldVersion: OLD_VERSION,
    oldText: OLD_TEXT, newText: NEW_TEXT, accepted,
  });
  return { flow, run, secrets };
}

// The real conversion, without random bytes from the moment a copy is open: the seal step after the opener fails.
function conversionThatCannotSeal(deps) {
  let random = null;
  const conversion = createConversion({
    ...deps,
    unseal: async (...args) => {
      const opened = await deps.unseal(...args);
      random = mock.method(globalThis.crypto, 'getRandomValues', () => { throw new Error('no random bytes'); });
      return opened;
    },
  });
  return {
    run: async (...args) => {
      try {
        return await conversion.run(...args);
      } finally {
        random?.mock.restore();
      }
    },
  };
}

function assertZeroed(secrets) {
  assert.ok(secrets.length > 0, 'no secret seen');
  for (const bytes of secrets) assert.ok(bytes.every((byte) => byte === 0), 'a secret is not zero-filled');
}

for (const [name, outcome, set, overrides] of [
  ['a committed change', 'changed', () => {}],
  ['a list that fails', 'waiting_unsaved', (s) => { s.listStatus = 503; }],
  ['a session the list refuses', 'signed_out', (s) => { s.listStatus = 401; }],
  ['a session the list forbids', 'signed_out', (s) => { s.listStatus = 403; }],
  ['a locked account', 'locked', (s) => { s.loginStatus = 423; }],
  ['a refused upload', 'waiting_unsaved', (s) => { s.refuseUpload.add(s.addCopy(2)); }],
  ['a key version that moved', 'refused', (s) => { s.keyVersion = OLD_VERSION + 1; }],
  ['a sign-in request that throws', 'waiting_unsaved', () => {}, { login: async () => { throw new Error('no connection'); } }],
  ['keys that do not unwrap', 'waiting_unsaved', (s) => { s.wrappedDek = new Uint8Array(60); }],
  ['an opener that answers null for every box', 'waiting_unsaved', () => {}, { unseal: () => null }],
  ['an opener that throws', 'waiting_unsaved', () => {}, { unseal: () => { throw new Error('broken'); } }],
  ['a copy that opens and cannot be sealed again', 'waiting_unsaved', () => {}, { createConversion: conversionThatCannotSeal }],
  ['a sealer that answers null', 'waiting_unsaved',
    (s) => { s.addCopy(2, { publicKey: crypto.boxPublicKey(new Uint8Array(32).fill(9)) }); }, { seal: () => null }],
]) {
  test(name + ' answers ' + outcome + ' and leaves every secret zero-filled', async () => {
    const server = await createServer();
    server.addCopy(1);
    set(server);
    const { run, secrets } = flowWith(server, overrides);
    assert.equal(await run(), outcome);
    assert.equal(server.changes.length, outcome === 'changed' ? 1 : 0);
    assertZeroed(secrets);
  });
}

test('the lost number is that of the last run that asked or committed, and zero after a run that did neither', async () => {
  const server = await createServer();
  server.addCopy(1, { publicKey: crypto.boxPublicKey(new Uint8Array(32).fill(9)) });
  const { flow, run, secrets } = flowWith(server);
  assert.equal(await run(), 'ask_lost');
  assert.equal(flow.lostResults(), 1);
  assert.equal(server.changes.length, 0);
  assertZeroed(secrets);
  assert.equal(await run(1), 'changed');
  assert.equal(flow.lostResults(), 1);
  server.listStatus = 503;
  assert.equal(await run(), 'waiting_unsaved');
  assert.equal(flow.lostResults(), 0);
});

test('the line for lost results adds the number to the changed sentence', () => {
  const done = 'Your password was changed. Sign in with the new password.';
  assert.equal(changedText(0), done);
  assert.equal(changedText(undefined), done);
  assert.equal(changedText(1), done + ' 1 agent result could not be saved and was lost.');
  assert.equal(changedText(3), done + ' 3 agent results could not be saved and were lost.');
  for (const lost of [0, undefined, 1, 3]) assert.ok(!changedText(lost).includes(PAGE_MESSAGES.session_ended));
});

const IDS = [
  'view-home', 'view-reset', 'view-history', 'view-devices', 'view-settings', 'view-download',
  'nav-history', 'nav-devices', 'nav-settings', 'nav-signout', 'site-banner', 'site-who', 'site-kept',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card', 'login-keep', 'view-setup',
  'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root', 'mic-root',
  'admin-wrapper', 'admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root',
  'admin-service-root', 'admin-git-tag-root', 'admin-updates-root',
];

// Waits for one macrotask turn, so that the page's pending promise chains run.
const turn = () => new Promise((resolve) => { setImmediate(resolve); });

test('on the site page the home view line tells of the lost agent result', async () => {
  const server = await createServer();
  const doc = fakeDocument(IDS);
  globalThis.document = doc;
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  doc.elements['login-keep'].checked = false;
  const win = { isSecureContext: true, listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash: '#home', origin: BASE, host: 'breaker.example' };
  const view = () => ({ load: async () => {}, refreshStatus: async () => {} });
  const page = initSitePage({
    document: doc, window: win, location, history: { replaceState(state, unused, url) { location.hash = url; } },
    fetch: server.fetch, crypto, clipboard: { writeText: async () => {} }, channelFactory: null,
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
  await turn();
  assert.equal(page.session.signedIn(), true);
  server.addCopy(1, { publicKey: crypto.boxPublicKey(new Uint8Array(32).fill(9)) });
  location.hash = '#settings';
  for (const l of win.listeners) if (l.type === 'hashchange') l.fn();
  await turn();
  const nodes = walk(el['settings-root']);
  const byId = (id) => nodes.find((node) => node.getAttribute('id') === id);
  byId('password-change-current').value = OLD_TEXT;
  byId('password-change-new').value = NEW_TEXT;
  byId('password-change-repeat').value = NEW_TEXT;
  await nodes.find((node) => node.tag === 'form').fire('submit');
  await turn();
  await walk(el['settings-root']).find((node) => node.text === 'Change the password anyway').click();
  await turn();
  assert.equal(el['login-status'].textContent, 'Your password was changed. Sign in with the new password. 1 agent result '
    + 'could not be saved and was lost.');
  assert.ok(!el['login-status'].textContent.includes(PAGE_MESSAGES.session_ended), 'the line reads as a fault');
});
