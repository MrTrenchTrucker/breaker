import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { PAGE_MESSAGES, bannerText, formatStamp, initSitePage } from '../../main/resources/web/js/site-page.js';
import { MESSAGES as SESSION_MESSAGES } from '../../main/resources/web/js/web-session.js';
import { BOX_PUB, DEK, KEK, VERIFIER, isZero, loginAnswer, poisoned, saltAnswer, sessionText } from './signin-fixtures.mjs';
import { fakeDocument } from './site-dom-fixtures.mjs';

const IDS = [
  'view-home', 'view-reset', 'view-history', 'view-devices', 'view-settings', 'view-download',
  'nav-history', 'nav-devices', 'nav-settings', 'nav-login', 'nav-logout', 'nav-signout', 'site-banner', 'site-who',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card', 'view-setup',
  'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root', 'mic-root',
  'admin-wrapper', 'admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root', 'admin-service-root', 'admin-git-tag-root', 'admin-updates-root',
];
const ORIGIN = 'http://breaker.lan:8080';

function reply(status, body) {
  return { status, json: async () => body };
}

// A page on fakes. The network answers the sign-in routes; the four views are recording fakes, so a test sees what
// each was mounted with. Browser storage is poisoned, so any touch of it fails the test.
function mountPage({ loginBody = {}, loginStatus = 200, available = true, hash = '', clipboardFails = false, theme = null } = {}) {
  const doc = fakeDocument(IDS);
  const attributes = theme === null ? {} : { 'data-theme': theme };
  doc.documentElement = { setAttribute(name, value) { attributes[name] = value; }, getAttribute(name) { return Object.hasOwn(attributes, name) ? attributes[name] : null; }, removeAttribute(name) { delete attributes[name]; } };
  globalThis.document = doc;
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  const rec = { calls: [], mounted: [], replaced: [], copied: [], derived: [], attributes };
  const win = { isSecureContext: true, listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash, origin: ORIGIN };
  const history = {
    replaceState(state, unused, url) { rec.replaced.push(url); location.hash = url; },
  };
  const fetch = async (url, init) => {
    rec.calls.push({ url, init });
    if (url === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (url === '/v1/auth/login') return reply(loginStatus, loginStatus === 200 ? loginAnswer(loginBody).body : null);
    if (url === '/v1/sync/pending-sealed') return reply(200, []);
    return reply(204, null);
  };
  const crypto = {
    available,
    derive: async (typed, salt) => {
      rec.derived.push(new Uint8Array(salt));
      return { kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) };
    },
    boxPublicKey: async () => new Uint8Array(BOX_PUB),
  };
  const record = (name) => (root, deps) => {
    rec.mounted.push({ name, root, deps, dek: deps.dek ? new Uint8Array(deps.dek) : null, token: deps.getToken ? deps.getToken() : null });
    root.appendChild(globalThis.document.createElement('div'));
    return { load: async () => {} };
  };
  const mounts = {
    register: record('register'), reset: record('reset'), transcriptions: record('history'), devices: record('devices'), settings: record('settings'), download: record('download'), mic: record('mic'),
    settingsSections: record('settingsSections'),
    admin: (roots, deps) => {
      rec.mounted.push({ name: 'admin', root: roots, deps, token: deps.getToken() });
      for (const root of Object.values(roots)) root.appendChild(globalThis.document.createElement('div'));
      return { refreshStatus: async () => { rec.refreshed = (rec.refreshed || 0) + 1; } };
    },
  };
  const clipboard = {
    writeText: async (text) => { if (clipboardFails) throw new Error('denied'); rec.copied.push(text); },
  };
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

const visible = (el) => ['home', 'setup', 'history', 'devices', 'settings', 'download'].filter((n) => el['view-' + n].hidden === false);
const mountedNames = (rec) => rec.mounted.map((m) => m.name);

test('signed out, the page shows home with the login card only and hides the signed-in links', () => {
  const { el, rec, location } = mountPage();
  assert.deepEqual(visible(el), ['home']);
  assert.equal(location.hash, '#home');
  assert.equal(el['nav-history'].hidden, true);
  assert.equal(el['nav-devices'].hidden, true);
  assert.equal(el['nav-settings'].hidden, true);
  assert.equal(el['nav-logout'].hidden, true);
  assert.equal(el['nav-login'].hidden, false);
  assert.equal(el['login-card'].hidden, false);
  assert.deepEqual(mountedNames(rec), []);
});

test('the sign out row in the drawer follows the session', async () => {
  const signedOut = mountPage();
  assert.equal(signedOut.el['nav-signout'].hidden, true, 'the sign out row is hidden while signed out');
  const signedIn = mountPage();
  await signedIn.signIn();
  assert.equal(signedIn.el['nav-signout'].hidden, false, 'the sign out row is shown while signed in');
});

test('signed out, a history or devices link lands on home and mounts nothing', async () => {
  for (const hash of ['#history', '#devices']) {
    const { el, rec } = mountPage({ hash });
    assert.deepEqual(visible(el), ['home']);
    assert.deepEqual(mountedNames(rec), []);
  }
});

test('the mic card mounts on home when signed in and not when signed out', async () => {
  const signedIn = mountPage();
  await signedIn.signIn();
  await signedIn.navigate('#home');
  const mount = signedIn.rec.mounted.find((m) => m.name === 'mic');
  assert.ok(mount, 'the mic card is not mounted on home for a signed-in session');
  assert.equal(mount.root, signedIn.el['mic-root']);
  assert.equal(mount.token, sessionText);
  assert.equal(typeof mount.deps.getToken, 'function');
  assert.equal(typeof mount.deps.getUserMedia, 'function');
  const signedOut = mountPage({ hash: '#home' });
  assert.equal(mountedNames(signedOut.rec).includes('mic'), false);
});

test('signed out, the download view opens and mounts the download view with this site as origin', () => {
  const { el, rec } = mountPage({ hash: '#download' });
  assert.deepEqual(visible(el), ['download']);
  const mount = rec.mounted.find((m) => m.name === 'download');
  assert.equal(mount.deps.origin, ORIGIN);
  assert.equal(mount.root, el['download-root']);
});

// A sign-in lands on the home view; history is opened by its link for the checks on the token and the key below.
test('signing in lands on home, and history gets the token and the data key when it opens, and shows the signed-in links', async () => {
  const { el, rec, signIn, navigate } = mountPage();
  await signIn();
  assert.deepEqual(visible(el), ['home']);
  await navigate('#history');
  assert.deepEqual(visible(el), ['history']);
  const mount = rec.mounted.find((m) => m.name === 'history');
  assert.equal(mount.token, sessionText);
  assert.deepEqual(mount.dek, DEK);
  assert.equal(mount.root, el['history-root']);
  assert.equal(el['nav-history'].hidden, false);
  assert.equal(el['nav-devices'].hidden, false);
  assert.equal(el['nav-settings'].hidden, false);
  assert.equal(el['nav-logout'].hidden, false);
  assert.equal(el['nav-login'].hidden, true);
  assert.equal(el['login-card'].hidden, true);
  assert.equal(el['site-who'].text, 'account one');
  assert.equal(el['login-password'].value, '');
});

test('the password field is emptied as soon as the sign-in starts', async () => {
  const page = mountPage();
  page.el['login-username'].value = 'account one';
  page.el['login-password'].value = 'typed sample text';
  const running = page.el['login-form'].fire('submit');
  assert.equal(page.el['login-password'].value, '');
  assert.equal(page.el['login-status'].text, PAGE_MESSAGES.signing_in);
  await running;
});

test('the devices view mounts with the token once signed in', async () => {
  const page = mountPage();
  await page.signIn();
  await page.navigate('#devices');
  assert.deepEqual(visible(page.el), ['devices']);
  const mount = page.rec.mounted.find((m) => m.name === 'devices');
  assert.equal(mount.token, sessionText);
  assert.equal(mount.root, page.el['devices-root']);
});

test('the settings view mounts with the page document and a setTheme that writes the data-theme attribute', async () => {
  const page = mountPage();
  await page.signIn();
  await page.navigate('#settings');
  assert.deepEqual(visible(page.el), ['settings']);
  const mount = page.rec.mounted.find((m) => m.name === 'settings');
  assert.equal(mount.root, page.el['settings-root']);
  assert.equal(mount.deps.document, globalThis.document);
  mount.deps.setTheme('dark');
  assert.equal(page.rec.attributes['data-theme'], 'dark');
  mount.deps.setTheme('light');
  assert.equal(page.rec.attributes['data-theme'], 'light');
  mount.deps.setTheme(null);
  assert.equal(Object.hasOwn(page.rec.attributes, 'data-theme'), false);
});

test('the settings view is mounted with the theme the page already shows', async () => {
  for (const [shown, expected] of [[null, null], ['dark', 'dark'], ['light', 'light'], ['sepia', null]]) {
    const page = mountPage({ theme: shown });
    await page.signIn();
    await page.navigate('#settings');
    const mount = page.rec.mounted.find((m) => m.name === 'settings');
    assert.equal(mount.deps.initial, expected, 'shown theme ' + shown);
  }
});

test('the settings view mounts the settings sections into the settings root', async () => {
  const page = mountPage();
  await page.signIn();
  await page.navigate('#settings');
  const mount = page.rec.mounted.find((m) => m.name === 'settingsSections');
  assert.ok(mount, 'the settings sections were not mounted');
  assert.equal(mount.root, page.el['settings-root']);
  assert.equal(mount.deps.session, page.page.session);
});

test('signed out, the settings link lands on home and mounts nothing', async () => {
  const page = mountPage({ hash: '#settings' });
  assert.deepEqual(visible(page.el), ['home']);
  assert.equal(page.rec.mounted.some((m) => m.name === 'settings'), false);
});

test('a wrong password shows the session sentence, stays on home and lets the form be used again', async () => {
  const page = mountPage({ loginStatus: 401 });
  await page.signIn();
  assert.equal(page.el['login-status'].text, SESSION_MESSAGES.bad_credentials);
  assert.deepEqual(visible(page.el), ['home']);
  assert.equal(page.el['login-submit'].disabled, false);
  assert.equal(page.page.session.signedIn(), false);
});

test('stored keys that do not open show the keys sentence', async () => {
  const page = mountPage({ loginBody: { wrapped_dek: 'AAAA' } });
  await page.signIn();
  assert.equal(page.el['login-status'].text, SESSION_MESSAGES.keys_refused);
  assert.equal(mountedNames(page.rec).includes('history'), false);
});

test('an unfinished re-key shows its own sentence and no history', async () => {
  const page = mountPage({ loginBody: { prev_wrapped_dek: 'x' } });
  await page.signIn();
  assert.equal(page.el['login-status'].text, SESSION_MESSAGES.rekey_pending);
  assert.equal(mountedNames(page.rec).includes('history'), false);
});

test('log out ends the session, zero-fills the data key, calls logout and returns home', async () => {
  const page = mountPage();
  await page.signIn();
  const kept = page.page.session.dek();
  await page.el['nav-logout'].fire('click');
  assert.ok(isZero(kept));
  assert.ok(page.rec.calls.some((c) => c.url === '/v1/auth/logout'));
  assert.deepEqual(visible(page.el), ['home']);
  assert.equal(page.el['login-status'].text, PAGE_MESSAGES.signed_out);
  assert.equal(page.el['nav-history'].hidden, true);
  assert.equal(page.el['history-root'].children.length, 0);
});

test('pagehide ends the session and empties the password field', async () => {
  const page = mountPage();
  await page.signIn();
  page.el['login-password'].value = 'left over';
  for (const l of page.win.listeners) if (l.type === 'pagehide') l.fn();
  assert.equal(page.page.session.signedIn(), false);
  assert.equal(page.el['login-password'].value, '');
});

test('a view that reports signed out drops the session with no logout call and shows the ended sentence', async () => {
  const page = mountPage();
  await page.signIn();
  // A sign-in lands on the home view; history is opened by its link before its mount is read.
  await page.navigate('#history');
  const mount = page.rec.mounted.find((m) => m.name === 'history');
  const before = page.rec.calls.filter((c) => c.url === '/v1/auth/logout').length;
  mount.deps.onSignedOut();
  assert.equal(page.page.session.signedIn(), false);
  assert.equal(page.rec.calls.filter((c) => c.url === '/v1/auth/logout').length, before);
  assert.equal(page.el['login-status'].text, PAGE_MESSAGES.session_ended);
  assert.deepEqual(visible(page.el), ['home']);
});

test('copy goes through the clipboard and answers COPIED, or FAILED when it throws', async () => {
  const page = mountPage();
  await page.signIn();
  // A sign-in lands on the home view; history is opened by its link before its copy helper is read.
  await page.navigate('#history');
  const { copy } = page.rec.mounted.find((m) => m.name === 'history').deps;
  assert.equal(await copy('hello'), 'COPIED');
  assert.deepEqual(page.rec.copied, ['hello']);
  const broken = mountPage({ clipboardFails: true });
  await broken.signIn();
  await broken.navigate('#history');
  assert.equal(await broken.rec.mounted.find((m) => m.name === 'history').deps.copy('hello'), 'FAILED');
});

test('without the crypto facade the form is disabled with one sentence and no sign-in runs', async () => {
  const page = mountPage({ available: false });
  assert.equal(page.el['login-submit'].disabled, true);
  assert.equal(page.el['login-status'].text, PAGE_MESSAGES.not_available);
  await page.signIn();
  // The only call at load is the public release check; no sign-in call runs.
  assert.deepEqual(page.rec.calls.map((call) => call.url), ['/v1/updates/latest.json']);
  assert.equal(page.rec.calls[0].init.method, 'GET');
  assert.equal(page.rec.calls[0].init.headers, undefined);
  assert.equal(page.rec.calls.some((call) => call.url.startsWith('/v1/auth/')), false);
});

test('a finished reset returns to home and asks to sign in with the new password', () => {
  const { el, rec, location } = mountPage({ hash: '#reset' });
  const mount = rec.mounted.find((m) => m.name === 'reset');
  assert.equal(mount.root, el['reset-root']);
  assert.equal(typeof mount.deps.reset, 'function');
  mount.deps.onReset({ ok: true });
  assert.equal(location.hash, '#home');
  assert.equal(el['login-status'].text, PAGE_MESSAGES.reset_done);
  assert.equal(el['login-username'].focused, true);
});

test('the setup screen mounts the register form into its root and a finished registration asks to sign in', () => {
  const page = mountPage();
  page.navigate('#setup');
  const mount = page.rec.mounted.find((m) => m.name === 'register');
  assert.equal(mount.root, page.el['register-root']);
  assert.equal(typeof mount.deps.register.run, 'function');
  mount.deps.onRegistered({ ok: true });
  assert.equal(page.el['login-status'].text, PAGE_MESSAGES.registered);
  assert.equal(page.el['login-username'].focused, true);
});

// The register flow is the real one the page builds, with no random of the test's own: a run must draw a salt from
// the page's own source and send it, never stop at the random refusal.
test('a register run through the page wiring draws a fresh salt and sends it', async () => {
  const page = mountPage();
  page.navigate('#setup');
  const flow = page.rec.mounted.find((m) => m.name === 'register').deps.register;
  const answer = await flow.run({ username: 'account.one', typedText: 'a long sample phrase', installCode: '' });
  assert.notEqual(answer.code, 'random_refused');
  assert.equal(page.rec.derived.length, 1);
  assert.equal(page.rec.derived[0].length, 16);
  const sent = page.rec.calls.find((c) => c.url === '/v1/auth/register');
  assert.ok(sent, 'no register call was sent');
  assert.equal(JSON.parse(sent.init.body).salt, Buffer.from(page.rec.derived[0]).toString('base64'));
});

test('the banner shows the reset date and the conversion counts after a sign-in', async () => {
  const page = mountPage({ loginBody: { reset_at: 'not a date' } });
  await page.signIn();
  assert.equal(page.el['site-banner'].hidden, false);
  assert.match(page.el['site-banner'].text, /This account was reset on not a date\./);
});

test('bannerText is empty for a plain sign-in and names each signal on its own', () => {
  const none = { resetAt: null, rekeyedAt: null, conversion: { converted: 0, skipped: 0, failed: 0 } };
  assert.equal(bannerText(none), '');
  assert.equal(bannerText({ ...none, rekeyedAt: 'K' }, (x) => x), PAGE_MESSAGES.rekeyed + 'K.');
  assert.equal(bannerText({ ...none, resetAt: 'R' }, (x) => x), PAGE_MESSAGES.reset + 'R.');
  assert.match(bannerText({ ...none, conversion: { converted: 1, skipped: 0, failed: 0 } }), /1 converted/);
});

test('formatStamp shows a bad stamp as it came and an empty one as nothing', () => {
  assert.equal(formatStamp('nope'), 'nope');
  assert.equal(formatStamp(''), '');
  assert.equal(formatStamp(null), '');
  assert.notEqual(formatStamp('2026-12-06T10:00:00Z'), '2026-12-06T10:00:00Z');
  assert.equal(formatStamp('2026-12-06T10:00:00Z'), new Date(Date.parse('2026-12-06T10:00:00Z')).toLocaleString());
});

test('the sign-in uses only same-site routes, with no cookies', async () => {
  const page = mountPage();
  await page.signIn();
  assert.ok(page.rec.calls.length > 0, 'the sign-in made no request at all');
  assert.ok(page.rec.calls.some((call) => call.url === '/v1/auth/login'), 'the sign-in never called the login route');
  for (const call of page.rec.calls) {
    assert.ok(call.url.startsWith('/v1/'), call.url);
    assert.equal(call.init.credentials, 'omit', call.url);
  }
});

test('a user signed in sees no admin link and #admin lands on home', async () => {
  const page = mountPage();
  await page.signIn();
  assert.equal(page.el['nav-admin'], undefined, 'no admin link in the page');
  await page.navigate('#admin');
  // A signed-in visitor with no view named lands on home.
  assert.deepEqual(visible(page.el), ['home']);
  assert.equal(mountedNames(page.rec).includes('admin'), false);
});

test('signed out, #admin lands on home', () => {
  const page = mountPage({ hash: '#admin' });
  assert.deepEqual(visible(page.el), ['home']);
});

test('an admin sees the admin link, and #admin mounts the panel into its roots and reads the status', async () => {
  const page = mountPage({ loginBody: { role: 'admin' } });
  await page.signIn();
  assert.equal(page.el['nav-settings'].hidden, false, 'the admin sections are reached through settings');
  await page.navigate('#admin');
  assert.deepEqual(visible(page.el), ['settings']);
  const mount = page.rec.mounted.find((m) => m.name === 'admin');
  assert.equal(mount.token, sessionText);
  assert.deepEqual(Object.keys(mount.root).sort(), ['gitTag', 'service', 'settings', 'status', 'store', 'tokens', 'updates', 'users']);
  assert.equal(mount.root.users, page.el['admin-users-root']);
  assert.equal(mount.root.status, page.el['admin-status']);
  assert.equal(page.rec.refreshed, 1);
});

test('leaving the admin view empties all five admin roots', async () => {
  const page = mountPage({ loginBody: { role: 'admin' } });
  await page.signIn();
  await page.navigate('#admin');
  const adminIds = ['admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root', 'admin-service-root', 'admin-git-tag-root', 'admin-updates-root'];
  for (const id of adminIds) assert.ok(page.el[id].children.length > 0, 'nothing was mounted into ' + id);
  await page.navigate('#devices');
  for (const id of adminIds) assert.equal(page.el[id].children.length, 0, id);
});

test('the status memory is handed back to the next admin mount and forgotten at sign-out', async () => {
  const page = mountPage({ loginBody: { role: 'admin' } });
  await page.signIn();
  await page.navigate('#admin');
  const memory = new Map([['whisper-server', 5]]);
  page.rec.mounted.find((m) => m.name === 'admin').deps.onMemory(memory);
  await page.navigate('#devices');
  await page.navigate('#admin');
  const second = page.rec.mounted.filter((m) => m.name === 'admin')[1];
  assert.equal(second.deps.memory, memory);
  await page.el['nav-logout'].fire('click');
  await page.signIn();
  await page.navigate('#admin');
  const third = page.rec.mounted.filter((m) => m.name === 'admin')[2];
  assert.equal(third.deps.memory, null);
});

test('a dead session reported by a view also forgets the status memory', async () => {
  const page = mountPage({ loginBody: { role: 'admin' } });
  await page.signIn();
  await page.navigate('#admin');
  const first = page.rec.mounted.find((m) => m.name === 'admin');
  first.deps.onMemory(new Map([['sync-api', 1]]));
  first.deps.onSignedOut();
  await page.signIn();
  await page.navigate('#admin');
  assert.equal(page.rec.mounted.filter((m) => m.name === 'admin')[1].deps.memory, null);
});

test('a late status answer after sign-out does not refill the status memory', async () => {
  const page = mountPage({ loginBody: { role: 'admin' } });
  await page.signIn();
  await page.navigate('#admin');
  const first = page.rec.mounted.find((m) => m.name === 'admin');
  // Sign out first, then let a status answer that was already in flight land late.
  first.deps.onSignedOut();
  first.deps.onMemory(new Map([['sync-api', 1]]));
  await page.signIn();
  await page.navigate('#admin');
  assert.equal(page.rec.mounted.filter((m) => m.name === 'admin')[1].deps.memory, null);
});

test('a late status answer from the previous session does not refill the status memory', async () => {
  const page = mountPage({ loginBody: { role: 'admin' } });
  await page.signIn();
  await page.navigate('#admin');
  const first = page.rec.mounted.find((m) => m.name === 'admin');
  // Sign out, sign in again, then let the first mount's answer land late.
  await page.el['nav-logout'].fire('click');
  await page.signIn();
  first.deps.onMemory(new Map([['sync-api', 1]]));
  await page.navigate('#admin');
  assert.equal(page.rec.mounted.filter((m) => m.name === 'admin')[1].deps.memory, null);
});

test('a back-forward-cache restore re-reads the session and shows no stale signed-in view', async () => {
  const page = mountPage({ loginBody: { role: 'admin' } });
  await page.signIn();
  await page.navigate('#admin');
  // The page went away and ended its session; the browser hands it back as it was.
  for (const l of page.win.listeners) if (l.type === 'pagehide') l.fn();
  for (const l of page.win.listeners) if (l.type === 'pageshow') l.fn();
  assert.deepEqual(visible(page.el), ['home']);
  assert.equal(page.el['admin-wrapper'].hidden, true, 'the admin sections are hidden after the restore');
  assert.equal(page.el['nav-history'].hidden, true);
  assert.equal(page.el['admin-status'].children.length, 0);
  assert.equal(page.el['login-card'].hidden, false);
});

const ADMIN_ROOT_IDS = ['admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root', 'admin-service-root', 'admin-git-tag-root', 'admin-updates-root'];
const PAGE_HTML = readFileSync(new URL('../../main/resources/web/index.html', import.meta.url), 'utf8');

test('a signed-out visitor sees the admin wrapper hidden and no admin panel is mounted', () => {
  const { el, rec } = mountPage();
  assert.equal(el['admin-wrapper'].hidden, true);
  assert.equal(mountedNames(rec).includes('admin'), false);
});

test('a signed-in non-admin sees the admin wrapper hidden and no admin panel is mounted on settings', async () => {
  const page = mountPage();
  await page.signIn();
  await page.navigate('#settings');
  assert.deepEqual(visible(page.el), ['settings']);
  assert.equal(page.el['admin-wrapper'].hidden, true);
  assert.equal(mountedNames(page.rec).includes('admin'), false);
});

test('an admin sees every admin root inside the settings view', async () => {
  const page = mountPage({ loginBody: { role: 'admin' } });
  await page.signIn();
  await page.navigate('#settings');
  assert.deepEqual(visible(page.el), ['settings']);
  assert.equal(page.el['admin-wrapper'].hidden, false);
  for (const id of ADMIN_ROOT_IDS) assert.ok(page.el[id].children.length > 0, 'no content mounted into ' + id);
});

test('an admin settings visit loads the admin status once', async () => {
  const page = mountPage({ loginBody: { role: 'admin' } });
  await page.signIn();
  await page.navigate('#settings');
  assert.equal(page.rec.refreshed, 1);
  assert.equal(mountedNames(page.rec).filter((n) => n === 'admin').length, 1);
});

test('the status memory from a settings visit is handed to the next admin mount', async () => {
  const page = mountPage({ loginBody: { role: 'admin' } });
  await page.signIn();
  await page.navigate('#settings');
  const memory = { stamp: 'kept' };
  page.rec.mounted.find((m) => m.name === 'admin').deps.onMemory(memory);
  await page.navigate('#devices');
  await page.navigate('#settings');
  const second = page.rec.mounted.filter((m) => m.name === 'admin')[1];
  assert.equal(second.deps.memory, memory);
});

test('the admin cards keep their headings inside the settings view', () => {
  const start = PAGE_HTML.indexOf('<section id="view-settings"');
  const end = PAGE_HTML.indexOf('<section id="view-download"');
  assert.ok(start >= 0 && end > start, 'the settings view is not where the page puts it');
  const settings = PAGE_HTML.slice(start, end);
  for (const heading of ['Services', 'Users', 'Agent tokens', 'Transcription store', 'Settings', 'Transcription service']) {
    assert.ok(settings.includes('<h2 class="admin-section-title">' + heading + '</h2>'), 'no heading ' + heading + ' in the settings view');
  }
  for (const id of ADMIN_ROOT_IDS.concat(['admin-wrapper'])) {
    assert.ok(settings.includes('id="' + id + '"'), id + ' is not inside the settings view');
  }
  assert.equal(PAGE_HTML.split('id="admin-').length - 1, settings.split('id="admin-').length - 1, 'an admin id sits outside the settings view');
});

test('the page holds no nav-admin link and no duplicate ids', () => {
  assert.equal(PAGE_HTML.includes('nav-admin'), false);
  assert.equal(PAGE_HTML.includes('view-admin'), false);
  const ids = [...PAGE_HTML.matchAll(/\sid="([^"]+)"/g)].map((m) => m[1]);
  assert.deepEqual(ids.filter((id, i) => ids.indexOf(id) !== i), []);
});

test('the page hands the admin panel the signed-in name', async () => {
  const page = mountPage({ loginBody: { role: 'admin' } });
  await page.signIn();
  await page.navigate('#admin');
  const mount = page.rec.mounted.find((m) => m.name === 'admin');
  assert.ok(mount, 'no admin panel mount found');
  assert.equal(typeof mount.deps.ownUsername, 'function', 'the page passes the own-name getter');
  assert.equal(mount.deps.ownUsername(), 'account one');
});

test('the setup fragment opens the setup screen and mounts the register form into its root', () => {
  const page = mountPage();
  page.navigate('#setup');
  assert.deepEqual(visible(page.el), ['setup']);
  assert.equal(page.location.hash, '#setup');
  const mount = page.rec.mounted.find((m) => m.name === 'register');
  assert.ok(mount, 'the setup screen did not mount the register form');
  assert.equal(mount.root, page.el['register-root']);
  assert.equal(page.doc.title, 'Set up the admin account');
  assert.equal(page.el['login-card'].hidden, false);
});

test('leaving the setup screen clears the register form', () => {
  const page = mountPage();
  page.navigate('#setup');
  assert.ok(page.el['register-root'].children.length > 0, 'the setup screen did not mount the register form');
  page.navigate('#home');
  assert.equal(page.el['register-root'].children.length, 0, 'the register form stays on the page after the screen closes');
  assert.deepEqual(visible(page.el), ['home']);
});
