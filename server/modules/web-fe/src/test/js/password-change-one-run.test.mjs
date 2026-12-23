// One account has one password change at a time on a page, and only the password that the server holds is ever called
// changed. The settings view is left and opened again while a change runs, a second tab sends its own change, the
// page is loaded again, and another person signs in. The page, the form and the flow are the real modules, on a
// server that keeps the verifier of the last change and refuses a change that does not name the password it holds. The line
// that stays on the home view after the form is gone tells how the change ended.
import test from 'node:test';
import assert from 'node:assert/strict';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { mountPasswordChangeSection } from '../../main/resources/web/js/password-change-mount.js';
import { changedText } from '../../main/resources/web/js/site-text.js';
import { mountSettingsSections } from '../../main/resources/web/js/settings-sections.js';
import { MESSAGES as WORDS, lossQuestion } from '../../main/resources/web/js/password-change-words.js';
import { encodeBase64Padded } from '../../main/resources/web/js/signin-link.js';
import { BOX_PUB, KEK, loginAnswer, poisoned, saltAnswer } from './signin-fixtures.mjs';
import { fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';
import { NEW_TEXT, OLD_TEXT, OLD_VERSION, TOKEN, USER, createServer, crypto } from './password-change-waiting-fixtures.mjs';
import { otherKey } from './password-change-waiting-form.mjs';

const IDS = [
  'view-home', 'view-reset', 'view-history', 'view-devices', 'view-settings', 'view-download',
  'nav-history', 'nav-devices', 'nav-settings', 'nav-signout', 'site-banner', 'site-who', 'site-kept',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card', 'login-keep', 'view-setup',
  'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root', 'mic-root',
  'admin-wrapper', 'admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root', 'admin-service-root', 'admin-git-tag-root', 'admin-updates-root',
];
const ORIGIN = 'http://breaker.lan:8080';
const CHANGE = '/v1/auth/change-password';
const RUNNING = 'Another password change is still running. Wait a moment, then try again.';
const DONE = 'Your password was changed. Sign in with the new password.';
const NOT_DONE = 'Your session ended, so the password was not changed. Sign in again.';
const ROWS_LEFT = ' Some transcriptions are finished when you sign in.';
const START = 'the first password';
const FIRST = 'password typed first';
const SECOND = 'password typed second';

// A verifier that differs for each password, so the server can tell one password from another.
function verifierOf(text) {
  const out = new Uint8Array(32);
  out.set(new TextEncoder().encode(text).subarray(0, 32));
  return out;
}

function reply(status, body) {
  return { status, json: async () => body ?? null, text: async () => (body === undefined ? '' : JSON.stringify(body)) };
}

const settle = () => new Promise((resolve) => { setTimeout(resolve, 0); });

// The server: one password for each username. hold() makes the next change request wait before the server reads it, and
// hold({ done: true }) makes only its answer wait, after the server made the change. answer() lets it go on, and
// drop() loses the connection.
function createAccounts() {
  const server = { passwords: new Map(), versions: new Map(), tokens: new Map(), changes: [], logins: 0, listStatus: 200 };
  let gate = null;
  const sent = (text) => encodeBase64Padded(verifierOf(text));
  server.add = (username) => { server.passwords.set(username, sent(START)); server.versions.set(username, 1); };
  server.holds = (username, text) => server.passwords.get(username) === sent(text);
  server.hold = ({ done = false } = {}) => {
    let open;
    gate = { done, opened: new Promise((resolve) => { open = resolve; }) };
    return { answer: () => open('go'), drop: () => open('drop') };
  };
  server.fetch = async (url, init = {}) => {
    const { pathname } = new URL(url, ORIGIN);
    if (pathname === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (pathname === '/v1/auth/login') {
      const { username } = JSON.parse(init.body);
      server.logins += 1;
      const token = 'session-' + server.logins;
      server.tokens.set(token, username);
      return reply(200, loginAnswer({ token, key_version: server.versions.get(username) }).body);
    }
    if (pathname === '/v1/transcriptions') {
      return server.changes.length === 0 || server.listStatus === 200
        ? reply(200, { items: [], more: false, next: null }) : reply(server.listStatus);
    }
    if (pathname === '/v1/sync/pending-sealed') return reply(200, []);
    const token = (init.headers?.Authorization ?? '').slice('Bearer '.length);
    if (pathname === '/v1/auth/logout') { server.tokens.delete(token); return reply(204); }
    if (pathname !== CHANGE) return reply(204);
    const body = JSON.parse(init.body);
    server.changes.push(body);
    const waiting = gate;
    gate = null;
    const wait = async () => { if (await waiting.opened === 'drop') throw new Error('no connection'); };
    if (waiting !== null && !waiting.done) await wait();
    const answer = change(token, body);
    if (waiting !== null && waiting.done) await wait();
    return answer;
  };
  function change(token, body) {
    const username = server.tokens.get(token);
    if (username === undefined) return reply(401, { message: 'A session is required' });
    if (body.old_auth_verifier !== server.passwords.get(username)) return reply(401, { message: 'Invalid old verifier' });
    if (body.new_key_version !== server.versions.get(username) + 1) return reply(409, { message: 'wrong key version' });
    server.passwords.set(username, body.new_auth_verifier);
    server.versions.set(username, body.new_key_version);
    return reply(200, { key_version: body.new_key_version });
  }
  return server;
}

// One browser store, shared by the pages of one browser.
function createStore() {
  let record = null;
  return {
    available: () => true,
    persist: async (next) => { record = { ...next, dek: Uint8Array.from(next.dek) }; return true; },
    restore: async () => (record === null ? null : { ...record, dek: Uint8Array.from(record.dek) }),
    wipe: async () => { record = null; return true; },
  };
}

// One tab. shown keeps every sentence that the form or the page has written.
async function openPage(server, store = createStore()) {
  const doc = fakeDocument(IDS);
  globalThis.document = doc;
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  doc.elements['login-keep'].checked = false;
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  const win = { isSecureContext: true, listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const fire = (type, event = {}) => { for (const l of win.listeners) if (l.type === type) l.fn(event); };
  const location = { hash: '#home', origin: ORIGIN, host: 'breaker.lan:8080' };
  const empty = (root) => { root.appendChild(doc.createElement('div')); return { load: async () => {}, refreshStatus: async () => {} }; };
  const { session } = initSitePage({
    document: doc,
    window: win,
    location,
    history: { replaceState(state, unused, url) { location.hash = url; } },
    fetch: server.fetch,
    crypto: {
      available: true,
      derive: async (bytes) => ({ kek: Uint8Array.from(KEK), verifier: verifierOf(new TextDecoder().decode(bytes)) }),
      boxPublicKey: async () => Uint8Array.from(BOX_PUB),
    },
    clipboard: { writeText: async () => {} },
    mounts: {
      register: empty, reset: empty, devices: empty, settings: empty, download: empty, mic: empty, transcriptions: empty,
      admin: () => ({ refreshStatus() {} }),
      settingsSections: mountSettingsSections,
    },
    store,
    channelFactory: null,
  });
  await settle();
  const page = { session, home: doc.elements['login-status'], fire };
  page.go = async (hash) => { location.hash = hash; fire('hashchange'); await settle(); };
  page.signIn = async (username = 'person one') => {
    doc.elements['login-keep'].checked = true;
    doc.elements['login-username'].value = username;
    doc.elements['login-password'].value = START;
    await doc.elements['login-form'].fire('submit');
    await settle();
    assert.equal(session.signedIn(), true, 'the sign-in did not sign in');
  };
  page.signOut = async () => { await doc.elements['nav-signout'].fire('click'); await settle(); };
  // Opens the settings view and answers its form.
  page.openForm = async () => {
    globalThis.document = doc;
    await page.go('#settings');
    const nodes = walk(doc.elements['settings-root']);
    const form = nodes.find((node) => node.tag === 'form');
    assert.ok(form, 'the password change form is not on the settings view');
    const boxes = walk(form).filter((node) => node.tag === 'input');
    const status = nodes.find((node) => node.getAttribute('role') === 'status');
    const send = async (next, current = START) => {
      [boxes[0].value, boxes[1].value, boxes[2].value] = [current, next, next];
      form.fire('submit');
      await settle();
    };
    return { form, boxes, status, send };
  };
  return page;
}

async function signedInPage() {
  const server = createAccounts();
  server.add('person one');
  server.add('person two');
  const page = await openPage(server);
  await page.signIn();
  return { server, page };
}

for (const [name, done] of [['the request is on its way', false], ['the answer is on its way', true]]) {
  test('the view left and opened again while ' + name + ': a second change is refused with its sentence and sends nothing', async () => {
    const { server, page } = await signedInPage();
    const held = server.hold({ done });
    await (await page.openForm()).send(FIRST);
    assert.equal(server.changes.length, 1, 'the first change did not reach the server');
    await page.go('#history');
    const again = await page.openForm();
    await again.send(SECOND);
    assert.equal(again.status.text, RUNNING);
    assert.deepEqual(again.boxes.map((box) => box.value), ['', '', ''], 'the typed passwords stayed in the form');
    assert.equal(server.changes.length, 1, 'a second change request went out');
    held.answer();
    await settle();
    assert.deepEqual(again.status.writes, [RUNNING], 'the answer of the first change reached the second form');
    assert.equal(server.holds('person one', FIRST), true, 'the server does not hold the first password');
    assert.equal(page.session.signedIn(), false, 'the session with the replaced key goes on');
    assert.equal(page.home.text, DONE);
  });
}

test('the home line after a change tells of the change', async () => {
  const { server, page } = await signedInPage();
  await (await page.openForm()).send(FIRST);
  assert.equal(server.holds('person one', FIRST), true, 'the server does not hold the new password');
  assert.equal(page.session.signedIn(), false);
  assert.equal(page.home.text, DONE);
});

test('the home line after a change that left older rows says that the next sign-in finishes them', async () => {
  const { server, page } = await signedInPage();
  server.listStatus = 500;
  const form = await page.openForm();
  await form.send(FIRST);
  assert.equal(form.status.text, WORDS.changed_rows_pending);
  assert.equal(server.holds('person one', FIRST), true, 'the server does not hold the new password');
  assert.equal(page.home.text, DONE + ROWS_LEFT);
});

test('the home line after a change that a dead session stopped says that nothing changed', async () => {
  const { server, page } = await signedInPage();
  server.tokens.clear();
  await (await page.openForm()).send(FIRST);
  assert.equal(server.changes.length, 1, 'the change did not reach the server');
  assert.equal(server.holds('person one', START), true, 'the server took the new password');
  assert.equal(page.session.signedIn(), false);
  assert.equal(page.home.text, NOT_DONE);
});

test('the changed line names the lost results and the rows that are left, in that order', () => {
  const lost = ' 2 agent results could not be saved and were lost.';
  assert.equal(changedText(0, false), DONE);
  assert.equal(changedText(2, false), DONE + lost);
  assert.equal(changedText(0, true), DONE + ROWS_LEFT);
  assert.equal(changedText(2, true), DONE + lost + ROWS_LEFT);
});

test('a change that fails with the view left behind says nothing on the new form, and the next change goes through', async () => {
  const { server, page } = await signedInPage();
  const held = server.hold();
  await (await page.openForm()).send(FIRST);
  await page.go('#history');
  const again = await page.openForm();
  held.drop();
  await settle();
  assert.deepEqual(again.status.writes, [], 'the failure of the first change reached the second form');
  await again.send(SECOND);
  assert.equal(again.status.text, WORDS.changed);
  assert.equal(server.holds('person one', SECOND), true, 'the server does not hold the second password');
});

test('another person who signs in on the same page can change a password while the first change runs', async () => {
  const { server, page } = await signedInPage();
  const held = server.hold();
  await (await page.openForm()).send(FIRST);
  await page.signOut();
  await page.signIn('person two');
  const form = await page.openForm();
  await form.send(SECOND);
  assert.equal(form.status.text, WORDS.changed);
  assert.equal(server.holds('person two', SECOND), true, 'the change of the second person did not go through');
  held.answer();
  await settle();
  assert.equal(server.holds('person two', SECOND), true, 'the first change touched the second person');
});

for (const [name, done, winner] of [['the later one first', false, SECOND], ['the earlier one first', true, FIRST]]) {
  test('two tabs, the server takes ' + name + ': only the tab whose password it holds says changed', async () => {
    const server = createAccounts();
    server.add('person one');
    const store = createStore();
    const tabOne = await openPage(server, store);
    await tabOne.signIn();
    const tabTwo = await openPage(server, store);
    assert.equal(tabTwo.session.signedIn(), true, 'the second tab did not take over the kept sign-in');
    const held = server.hold({ done });
    const formOne = await tabOne.openForm();
    await formOne.send(FIRST);
    const formTwo = await tabTwo.openForm();
    await formTwo.send(SECOND);
    held.answer();
    await settle();
    assert.equal(server.changes.length, 2, 'a change request is missing');
    assert.equal(server.holds('person one', winner), true, 'the server holds another password');
    assert.equal(formOne.status.writes.includes(WORDS.changed), winner === FIRST);
    assert.equal(formTwo.status.writes.includes(WORDS.changed), winner === SECOND);
  });
}

test('a reload while a change runs: a change typed on the new page is refused and is not called changed', async () => {
  const server = createAccounts();
  server.add('person one');
  const store = createStore();
  const before = await openPage(server, store);
  await before.signIn();
  // The server makes the change, and the page is gone before the answer comes.
  server.hold({ done: true });
  await (await before.openForm()).send(FIRST);
  before.fire('pagehide');
  const again = await openPage(server, store);
  assert.equal(again.session.signedIn(), true, 'the kept sign-in did not come back');
  const form = await again.openForm();
  await form.send(SECOND);
  assert.deepEqual(form.status.writes, [WORDS.wrong_password]);
  assert.equal(server.holds('person one', FIRST), true, 'the server does not hold the first password');
});

test('a page brought back from the page cache: the running change refuses a second one', async () => {
  const { server, page } = await signedInPage();
  const held = server.hold();
  await (await page.openForm()).send(FIRST);
  page.fire('pagehide');
  page.fire('pageshow', { persisted: true });
  await settle();
  assert.equal(page.session.signedIn(), true, 'the kept sign-in did not come back');
  const again = await page.openForm();
  await again.send(SECOND);
  assert.equal(again.status.text, RUNNING);
  held.answer();
  await settle();
  assert.equal(server.changes.length, 1, 'a second change request went out');
  assert.equal(server.holds('person one', FIRST), true, 'the server does not hold the first password');
});

test('a question that stands on a form left behind holds up no later change', async () => {
  const server = await createServer();
  otherKey(server);
  const live = Uint8Array.from(server.dek);
  const session = { getToken: () => TOKEN, username: () => USER, dek: () => live, keyVersion: () => OLD_VERSION };
  const seen = [];
  for (let turn = 0; turn < 2; turn += 1) {
    globalThis.document = fakeDocument();
    const root = fakeElement('div');
    mountPasswordChangeSection(root, { session, fetchFn: server.fetch, crypto, onSignedOut() {}, document: globalThis.document });
    const nodes = walk(root);
    const boxes = nodes.filter((node) => node.tag === 'input');
    [boxes[0].value, boxes[1].value, boxes[2].value] = [OLD_TEXT, NEW_TEXT, NEW_TEXT];
    await nodes.find((node) => node.tag === 'form').fire('submit');
    seen.push(nodes.find((node) => node.getAttribute('role') === 'status').text);
  }
  assert.deepEqual(seen, [lossQuestion(1), lossQuestion(1)]);
  assert.equal(server.changes.length, 0, 'a change request went out before the answer');
});

test('the typed passwords are locked while a change runs and free again after a refusal', async () => {
  const { server, page } = await signedInPage();
  const held = server.hold();
  const form = await page.openForm();
  await form.send(FIRST, 'not the password');
  assert.deepEqual(form.boxes.map((box) => box.disabled), [true, true, true], 'a password can be typed over while a change runs');
  held.answer();
  await settle();
  assert.equal(form.status.text, WORDS.wrong_password);
  assert.deepEqual(form.boxes.map((box) => box.disabled), [false, false, false], 'the form stayed locked after the refusal');
});
