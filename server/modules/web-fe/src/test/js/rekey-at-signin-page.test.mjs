// What the person sees: the progress line while rows are re-sealed, the banner sentences after the sign-in, and the
// texts History shows for a row that stays behind.
import test from 'node:test';
import assert from 'node:assert/strict';
import { bannerText, initSitePage, PAGE_MESSAGES } from '../../main/resources/web/js/site-page.js';
import { MESSAGES as WORDS, WAITING_SENTENCE } from '../../main/resources/web/js/password-change-words.js';
import { MESSAGES as SESSION_MESSAGES } from '../../main/resources/web/js/web-session.js';
import { mountTranscriptions } from '../../main/resources/web/js/transcriptions-view.js';
import { formatStamp } from '../../main/resources/web/js/site-text.js';
import { createSeenDates } from '../../main/resources/web/js/seen-dates.js';
import { fakeDocument } from './site-dom-fixtures.mjs';
import {
  NEW_TEXT, USER, cutShort, realCrypto, reply, sessionOn, signIn, stampOf,
} from './rekey-signin-fixtures.mjs';

const IDS = [
  'view-home', 'view-reset', 'view-history', 'view-devices', 'view-settings', 'view-download', 'view-setup',
  'nav-history', 'nav-devices', 'nav-settings', 'nav-signout', 'site-banner', 'site-who',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card', 'login-keep',
  'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root', 'mic-root',
  'admin-wrapper', 'admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root',
  'admin-service-root', 'admin-git-tag-root', 'admin-updates-root',
];
const ONE_UNREADABLE = '1 older transcription could not be opened. History shows it as "cannot be read", and you can '
  + 'delete it there.';

async function signedInPage(server, channelFactory = null, store = null, seenDates = undefined) {
  const doc = fakeDocument(IDS);
  doc.documentElement = { setAttribute() {}, getAttribute: () => null, removeAttribute() {} };
  globalThis.document = doc;
  const mounted = [];
  const record = (root, deps) => { mounted.push(deps); return { load: async () => {} }; };
  const location = { hash: '', origin: 'https://breaker.example' };
  const listeners = [];
  initSitePage({
    document: doc,
    window: { addEventListener: (type, fn) => listeners.push({ type, fn }) },
    location,
    history: { replaceState(state, unused, url) { location.hash = url; } },
    fetch: server.fetch,
    crypto: realCrypto,
    clipboard: {},
    mounts: { transcriptions: record, mic: record },
    channelFactory,
    store,
    seenDates,
  });
  doc.elements['login-keep'].checked = store !== null;
  doc.elements['login-username'].value = USER;
  doc.elements['login-password'].value = NEW_TEXT;
  await doc.elements['login-form'].fire('submit');
  const openHistory = () => {
    location.hash = '#history';
    for (const listener of listeners) if (listener.type === 'hashchange') listener.fn();
    return mounted.at(-1);
  };
  return { el: doc.elements, openHistory };
}

test('the status line counts the moved transcriptions while they go', async () => {
  const server = await cutShort();
  const { el } = await signedInPage(server);
  const lines = el['login-status'].writes.filter((line) => line.startsWith('Finishing'));
  assert.deepEqual(lines, [1, 2, 3].map((n) => 'Finishing an earlier password change: ' + n + ' of 3 transcriptions.'));
  assert.equal(el['login-status'].writes[0], PAGE_MESSAGES.signing_in);
});

test('the banner adds the number of unreadable transcriptions, and History gets the refused ids and the version', async () => {
  const server = await cutShort({ broken: ['row-b'] });
  server.fault = (path, body) => (path === '/v1/sync' && body.client_id === 'row-c' ? reply(400, {}) : undefined);
  const { el, openHistory } = await signedInPage(server);
  const banner = el['site-banner'].text;
  assert.ok(banner.includes(ONE_UNREADABLE), banner);
  assert.ok(banner.includes('could not be moved to the new password. It is not damaged, so do not delete it.'), banner);
  const deps = openHistory();
  assert.deepEqual(deps.refused, ['row-c']);
  assert.equal(deps.keyVersion, 2);
});

const KEYS_CHANGED = '2030-01-20T11:00:00.000Z';
const KEYS_LINE = PAGE_MESSAGES.rekeyed + formatStamp(KEYS_CHANGED) + '.';

// The sign-in answer of this server names the date of the key change.
function nameKeyDate(server) {
  const plain = server.handle;
  server.handle = (path, method, body) => {
    const answer = plain(path, method, body);
    if (path !== '/v1/auth/login' || answer.status !== 200) return answer;
    return { ...answer, json: async () => ({ ...await answer.json(), rekeyed_at: KEYS_CHANGED }) };
  };
}

test('a re-seal that moves every row warns of nothing: the key change shows once in a browser, as a quiet line', async () => {
  const server = await cutShort();
  nameKeyDate(server);
  const seen = createSeenDates({});
  const { el } = await signedInPage(server, null, null, seen);
  assert.deepEqual(server.uploads, ['row-a', 'row-b', 'row-c']);
  assert.equal(el['site-banner'].text, KEYS_LINE);
  assert.equal(el['site-banner'].className, 'banner is-notice');
  assert.equal(el['login-status'].text, '');
  const again = await signedInPage(server, null, null, seen);
  assert.equal(again.el['site-banner'].text, '');
  assert.equal(again.el['site-banner'].hidden, true);
});

test('a row the re-seal leaves behind is a warning on every page, and the sign of the key change goes with its page', async () => {
  const server = await cutShort({ broken: ['row-b'] });
  nameKeyDate(server);
  const { el, openHistory } = await signedInPage(server);
  assert.equal(el['site-banner'].text, ONE_UNREADABLE + ' ' + KEYS_LINE);
  assert.equal(el['site-banner'].className, 'banner');
  openHistory();
  assert.equal(el['site-banner'].text, ONE_UNREADABLE);
  assert.equal(el['site-banner'].className, 'banner');
  assert.equal(el['site-banner'].hidden, false);
});

test('a sign-out in another tab during the re-seal: its line stays, and no failure is shown over it', async () => {
  const server = await cutShort();
  let hear;
  const channel = { addEventListener: (type, fn) => { hear = fn; }, postMessage() {}, close() {} };
  server.fault = (path, body) => {
    if (path === '/v1/sync' && body.client_id === 'row-a') hear({ data: { type: 'signed-out' } });
    return undefined;
  };
  const { el } = await signedInPage(server, () => channel);
  assert.deepEqual(server.uploads, ['row-a']);
  assert.equal(el['login-status'].text, PAGE_MESSAGES.signed_out);
  assert.equal(el['login-submit'].disabled, false);
});

test('a sign-out in another tab while the kept sign-in is stored: its line stays, and no banner is shown', async () => {
  const server = await cutShort({ broken: ['row-b'] });
  let hear;
  const channel = { addEventListener: (type, fn) => { hear = fn; }, postMessage() {}, close() {} };
  const store = {
    available: () => true,
    persist: async () => { hear({ data: { type: 'signed-out' } }); return true; },
    restore: async () => null,
    wipe: async () => true,
  };
  const { el } = await signedInPage(server, () => channel, store);
  assert.equal(el['login-status'].text, PAGE_MESSAGES.signed_out);
  assert.equal(el['site-banner'].text, '');
});

test('a previous key that does not open: neither the banner nor History invites to delete the rows', async () => {
  const server = await cutShort();
  server.account.prev = Uint8Array.from(server.account.prev, (byte) => byte ^ 1);
  const { el, openHistory } = await signedInPage(server);
  assert.equal(el['site-banner'].text, '3 older entries could not be opened here. Do not delete them if a phone is '
    + 'signed in to this account: it may bring them back.');
  const texts = await historyTexts(server, openHistory().refused);
  assert.ok(texts.includes('cannot be read here'), texts.join('|'));
  assert.ok(texts.includes('Delete this transcription? Do not delete it if a phone is signed in to this account: it may '
    + 'bring it back.'), texts.join('|'));
  assert.equal(texts.some((text) => text.includes('Signing in again')), false);
});

test('a sign-in stopped by a lost connection shows its own sentence', async () => {
  const server = await cutShort();
  server.fault = (path) => {
    if (path === '/v1/sync') throw new Error('gone');
    return undefined;
  };
  const { el } = await signedInPage(server, () => null);
  assert.equal(el['login-status'].text, SESSION_MESSAGES.rekey_unfinished);
});

test('a wait during the re-seal is told before it starts and after it ends, then the count goes on', async () => {
  const server = await cutShort({ ids: ['row-a'] });
  const seen = [];
  let busy = true;
  server.fault = (path) => {
    if (path !== '/v1/sync' || !busy) return undefined;
    busy = false;
    return reply(429, {}, { 'Retry-After': '3' });
  };
  const result = await signIn(sessionOn(server, async (ms) => { seen.push(ms); }), {
    onWait: (waiting) => seen.push(waiting), onProgress: (done, total) => seen.push(done + ' of ' + total),
  });
  assert.equal(result.ok, true, result.message);
  assert.deepEqual(seen, [true, 1000, 1000, 1000, false, '1 of 1']);
});

const info = { resetAt: null, rekeyedAt: null, conversion: { converted: 0, skipped: 0, failed: 0 } };
const refusedAt = (n) => Array.from({ length: n }, (_, i) => ({ id: 'row-' + i, storedAt: stampOf(i) }));

test('the banner sentences: singular, plural, and a cap on the named times', () => {
  const at = (iso) => 'T' + iso.slice(17, 19);
  assert.equal(bannerText(info, at), '');
  assert.equal(bannerText({ ...info, unreadable: 1 }, at), ONE_UNREADABLE);
  assert.equal(bannerText({ ...info, unreadable: 2 }, at), '2 older transcriptions could not be opened. History '
    + 'shows them as "cannot be read", and you can delete them there.');
  assert.equal(bannerText({ ...info, unreadable: 1, keyLost: true }, at), '1 older entry could not be opened here. Do '
    + 'not delete it if a phone is signed in to this account: it may bring it back.');
  assert.equal(bannerText({ ...info, refused: refusedAt(1) }, at), 'The transcription from T10 could not be moved '
    + 'to the new password. It is not damaged, so do not delete it. The next sign-in tries again.');
  assert.equal(bannerText({ ...info, refused: refusedAt(2) }, at), 'The transcriptions from T10; T11 could not be '
    + 'moved to the new password. They are not damaged, so do not delete them. The next sign-in tries again.');
  assert.equal(bannerText({ ...info, refused: refusedAt(5) }, at), 'The transcriptions from T10; T11; T12 and 2 '
    + 'more could not be moved to the new password. They are not damaged, so do not delete them. The next sign-in '
    + 'tries again.');
});

test('a wait of the backoff shows the waiting sentence', async () => {
  const { signInWatch } = await import('../../main/resources/web/js/site-text.js');
  const lines = [];
  const watch = signInWatch((line) => lines.push(line));
  watch.onWait(true);
  watch.onWait(false);
  watch.onProgress(1, 1);
  watch.onWait(true);
  watch.onWait(false);
  const one = 'Finishing an earlier password change: 1 of 1 transcription.';
  assert.deepEqual(lines, [WAITING_SENTENCE, PAGE_MESSAGES.signing_in, one, WAITING_SENTENCE, one]);
});

// Every text the history view writes for a row below the key version and a damaged row at it.
async function historyTexts(server, refused) {
  const doc = fakeDocument([]);
  globalThis.document = doc;
  const root = doc.createElement('div');
  const net = {
    listTranscriptions: async () => ({ status: 200, body: { items: [
      { client_id: 'row-a', key_version: 1, encrypted: server.rows.get('row-a').encrypted, stored_at: stampOf(0) },
      { client_id: 'row-b', key_version: 2, encrypted: 'AAAA', stored_at: stampOf(1) },
    ], more: false } }),
  };
  const view = mountTranscriptions(root, {
    getToken: () => 't', onSignedOut() {}, net, dek: server.newDek, copy: async () => 'COPIED', format: (x) => x,
    keyVersion: 2, refused,
  });
  await view.transcriptions.load();
  const texts = [];
  const walk = (node) => { if (node.text) texts.push(node.text); node.children.forEach(walk); };
  walk(root);
  return texts;
}

test('a row below the key version in a session that does not know reads "cannot be read here"', async () => {
  const texts = await historyTexts(await cutShort(), undefined);
  assert.ok(texts.includes('cannot be read here'), texts.join('|'));
  assert.ok(texts.includes('cannot be read'), texts.join('|'));
  assert.ok(texts.includes('Delete this transcription? Signing in again may make it readable.'), texts.join('|'));
  assert.equal(texts.filter((text) => text === 'Delete this transcription?').length, 1);
});

test('the sentences of a sign-in that stops say what happened, that nothing is lost, and what to do', () => {
  assert.equal(SESSION_MESSAGES.rekey_pending, 'A password change on this account is not finished, so sign-in stopped. '
    + 'Nothing is lost. Ask the owner of the server.');
  assert.equal(SESSION_MESSAGES.rekey_unfinished, 'Not all older transcriptions could be moved to the new password. '
    + 'Nothing is lost. Sign in again to go on.');
});

test('no sentence of the website sends the person to the app to finish a password change', () => {
  for (const text of [SESSION_MESSAGES.rekey_pending, SESSION_MESSAGES.rekey_unfinished, WORDS.held,
    WORDS.changed_rows_pending]) {
    assert.equal(typeof text, 'string');
    assert.doesNotMatch(text, /\b(app|phone)\b/i);
  }
});
