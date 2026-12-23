import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { PAGE_MESSAGES, initSitePage } from '../../main/resources/web/js/site-page.js';
import { BOX_PUB, KEK, VERIFIER, loginAnswer, poisoned, saltAnswer } from './signin-fixtures.mjs';
import { fakeDocument } from './site-dom-fixtures.mjs';

const IDS = [
  'view-home', 'view-reset', 'view-history', 'view-devices', 'view-settings', 'view-download',
  'nav-history', 'nav-devices', 'nav-settings', 'nav-login', 'nav-logout', 'nav-signout', 'site-banner', 'site-who', 'site-kept',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card', 'login-keep', 'view-setup',
  'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root', 'mic-root',
  'admin-wrapper', 'admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root', 'admin-service-root', 'admin-git-tag-root', 'admin-updates-root',
];
const ORIGIN = 'http://breaker.lan:8080';
const PAGE_HTML = readFileSync(new URL('../../main/resources/web/index.html', import.meta.url), 'utf8');

function reply(status, body) {
  return { status, json: async () => body };
}

// A map-backed stand-in for the browser session store: persist keeps the record it is given, restore hands it
// back, and wipe empties the slot. The slot is the stored row the tests read.
function mapStore() {
  const slot = new Map();
  return {
    slot,
    available: () => true,
    persist: async (record) => { slot.set('record', record); return true; },
    restore: async () => (slot.has('record') ? slot.get('record') : null),
    wipe: async () => { slot.delete('record'); return true; },
  };
}

// Channels of one name in one process: a message reaches every other member, never the sender.
function channelBus() {
  const members = [];
  return {
    factory: (name) => {
      const member = {
        name,
        listeners: [],
        addEventListener(type, fn) { if (type === 'message') member.listeners.push(fn); },
        close() {},
        postMessage(data) {
          for (const other of members) {
            if (other !== member) queueMicrotask(() => { for (const fn of other.listeners) fn({ data }); });
          }
        },
      };
      members.push(member);
      return member;
    },
  };
}

// Lets the sign-in answer, the restore and the channel messages run to the end.
function settle() {
  return new Promise((resolve) => setTimeout(resolve, 0));
}

// One page on fakes. The keep box starts as the markup has it, unless the test says otherwise. The probe answers the
// status given, and the views are recording fakes, so a test sees which view is mounted.
async function mountSite({ store, channelFactory = null, hash = '#home', box = false, probeStatus = 200 } = {}) {
  const doc = fakeDocument(IDS);
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  doc.elements['login-keep'].checked = box;
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  const calls = [];
  const mounted = [];
  const win = { isSecureContext: true, listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash, origin: ORIGIN, host: 'breaker.lan:8080' };
  const history = { replaceState(state, unused, url) { location.hash = url; } };
  const fetch = async (url) => {
    calls.push(url);
    if (url === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (url === '/v1/auth/login') return reply(200, loginAnswer({}).body);
    if (url === '/v1/sync/pending-sealed') return reply(200, []);
    if (url === '/v1/auth/devices') return reply(probeStatus, []);
    return reply(204, null);
  };
  const crypto = {
    available: true,
    derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }),
    boxPublicKey: async () => new Uint8Array(BOX_PUB),
  };
  const fakeView = (name) => (root) => {
    mounted.push(name);
    root.appendChild(doc.createElement('div'));
    return { load: async () => {}, refreshStatus: async () => {} };
  };
  const mounts = {
    register: fakeView('register'), reset: fakeView('reset'), transcriptions: fakeView('history'), devices: fakeView('devices'),
    settings: fakeView('settings'), download: fakeView('download'), mic: fakeView('mic'), settingsSections: fakeView('settingsSections'),
    admin: () => ({ refreshStatus() {} }),
  };
  const clipboard = { writeText: async () => {} };
  const page = initSitePage({ document: doc, window: win, location, history, fetch, crypto, clipboard, mounts, store, channelFactory });
  await settle();
  const el = doc.elements;
  async function signIn() {
    el['login-username'].value = 'account one';
    el['login-password'].value = 'typed sample text';
    await el['login-form'].fire('submit');
  }
  function leave() {
    for (const l of win.listeners) if (l.type === 'pagehide') l.fn();
  }
  return { page, el, calls, mounted, signIn, leave };
}

test('a kept sign-in is restored on the next page with no login request and the history route shown', async () => {
  const store = mapStore();
  const first = await mountSite({ store, box: true });
  await first.signIn();
  first.leave();
  await settle();
  assert.equal(first.calls.includes('/v1/auth/logout'), false, 'the page left with a kept sign-in and sent no logout');
  assert.equal(store.slot.has('record'), true, 'the kept sign-in stays in the store');
  const second = await mountSite({ store, box: true, hash: '#history' });
  assert.equal(second.el['login-card'].hidden, true);
  assert.equal(second.el['nav-logout'].hidden, false);
  assert.deepEqual(second.mounted, ['history']);
  assert.equal(second.calls.some((url) => url === '/v1/auth/login' || url === '/v1/auth/salt'), false);
});

test('an unticked keep box ends the sign-in at pagehide, so the next page shows the signed-out view', async () => {
  const store = mapStore();
  const first = await mountSite({ store, box: false });
  await first.signIn();
  first.leave();
  await settle();
  assert.equal(first.calls.includes('/v1/auth/logout'), true, 'the unkept sign-in is ended with a logout');
  assert.equal(store.slot.has('record'), false, 'the unkept sign-in left nothing in the store');
  const second = await mountSite({ store, box: false, hash: '#history' });
  assert.equal(second.el['login-card'].hidden, false);
  assert.equal(second.el['nav-logout'].hidden, true);
  assert.deepEqual(second.mounted, []);
});

test('sign out on one page empties the store and signs the other page out through the channel', async () => {
  const store = mapStore();
  const bus = channelBus();
  const first = await mountSite({ store, channelFactory: bus.factory, box: true });
  await first.signIn();
  const second = await mountSite({ store, channelFactory: bus.factory, box: true, hash: '#history' });
  assert.equal(second.el['nav-logout'].hidden, false, 'the second page restored the kept sign-in');
  await first.el['nav-logout'].fire('click');
  await settle();
  assert.equal(store.slot.has('record'), false, 'the sign-out emptied the store');
  assert.equal(second.el['login-card'].hidden, false, 'the second page shows the signed-out view');
  assert.equal(second.el['login-status'].textContent, PAGE_MESSAGES.signed_out);
});

test('the signed in on this browser line is shown only for a kept sign-in', async () => {
  const kept = await mountSite({ store: mapStore(), box: true });
  await kept.signIn();
  assert.equal(kept.el['site-kept'].hidden, false);
  const plain = await mountSite({ store: mapStore(), box: false });
  await plain.signIn();
  assert.equal(plain.el['site-kept'].hidden, true);
});

test('a 401 from the device probe on the next page shows the session ended sentence', async () => {
  const store = mapStore();
  const first = await mountSite({ store, box: true });
  await first.signIn();
  first.leave();
  await settle();
  const second = await mountSite({ store, box: true, probeStatus: 401, hash: '#history' });
  assert.equal(second.el['login-status'].textContent, PAGE_MESSAGES.session_ended);
  assert.equal(store.slot.has('record'), false, 'the refused sign-in left nothing in the store');
});

test('the keep box is unticked in the markup and labelled Keep me signed in', () => {
  // The default is unticked: the box must not carry the checked attribute in the markup.
  assert.doesNotMatch(PAGE_HTML, /<input id="login-keep"[^>]*\schecked>/);
  assert.match(PAGE_HTML, /<label for="login-keep">Keep me signed in<\/label>/);
});

test('the signed in on this browser line is in the header and starts hidden', () => {
  assert.match(PAGE_HTML, /<span id="site-kept"[^>]*\shidden[^>]*>Signed in on this browser<\/span>/);
});
