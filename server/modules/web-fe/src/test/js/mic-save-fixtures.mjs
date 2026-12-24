// What the two test files of a take spoken on the website share: the page on fakes with a real sign-in, the real
// microphone card with a fake capture and a fake transcription net, and the real save. The server is a fake that
// keeps every POST /v1/sync and answers it when the test says so. The two seconds before a repeat are held by the
// test. This file is a helper, not a test file.
import { createCipher } from '../../main/resources/web/js/aesgcm.js';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { mountMic } from '../../main/resources/web/js/mic-view.js';
import { BOX_PUB, DEK, KEK, VERIFIER, loginAnswer, poisoned, saltAnswer } from './signin-fixtures.mjs';
import { fakeDocument } from './site-dom-fixtures.mjs';

export const IDS = [
  'view-home', 'view-reset', 'view-setup', 'view-history', 'view-devices', 'view-settings', 'view-download',
  'nav-history', 'nav-devices', 'nav-settings', 'nav-signout', 'site-banner', 'site-who', 'home-app', 'home-notice',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card',
  'mic-root', 'mic-card', 'last-dictation-row', 'last-dictation-value', 'transcript-card', 'last-transcript', 'transcript-copy',
  'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root',
  'admin-wrapper', 'admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root', 'admin-service-root', 'admin-git-tag-root', 'admin-updates-root',
];
export const SAVED = 'Saved to History';
export const FAILED = 'Not saved to History. Copy the text.';
export const EARLIER = 'The dictation before this one was not saved to History.';
export const START = Date.UTC(2024, 0, 2, 12, 0, 0, 0);

const realTimeout = globalThis.setTimeout;
export const held = [];
globalThis.setTimeout = (fn, ms, ...rest) => (ms === 2000 ? held.push(fn) : realTimeout(fn, ms, ...rest));
export const drain = async () => { for (let i = 0; i < 6; i += 1) await new Promise((resolve) => setImmediate(resolve)); };
export const repeatNow = async () => { for (const fn of held.splice(0)) fn(); await drain(); };

export async function mountPage({ role, clipboardFails = false, texts = ['first words', 'second words', 'third words'] } = {}) {
  held.length = 0;
  const doc = fakeDocument(IDS);
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  globalThis.document = doc;
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  const clock = { at: START };
  const posts = [];
  const copied = [];
  const admin = [];
  let logins = 0;
  let spoken = 0;
  const win = { isSecureContext: true, listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash: '#home', origin: 'http://breaker.lan:8080', host: 'breaker.lan:8080' };
  const history = { replaceState(state, unused, url) { location.hash = url; } };
  const reply = (status, body) => ({ status, json: async () => body, text: async () => '', headers: { get: () => null } });
  const fetch = async (url, init) => {
    if (url === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (url === '/v1/auth/login') {
      logins += 1;
      return reply(200, loginAnswer({ token: 'token ' + logins, ...(role ? { role } : {}) }).body);
    }
    if (url === '/v1/sync/pending-sealed') return reply(200, []);
    if (url === '/v1/sync') {
      let answer;
      const answered = new Promise((resolve) => { answer = (status) => resolve(reply(status, null)); });
      posts.push({ init, body: JSON.parse(init.body), answer: async (status) => { answer(status); await drain(); } });
      return answered;
    }
    return reply(204, null);
  };
  const crypto = {
    available: true,
    derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }),
    boxPublicKey: async () => new Uint8Array(BOX_PUB),
  };
  const view = (root) => { root.appendChild(doc.createElement('div')); return { load: async () => {} }; };
  const capture = { start: async () => null, stop: () => new Int16Array(24000), level: () => 0 };
  const net = {
    upload: async () => ({ outcome: 'QUEUED', jobId: 'job' }),
    pollJob: async () => { clock.at += 5000; spoken += 1; return { outcome: 'DONE', result: { text: texts[spoken - 1] } }; },
  };
  let card = null;
  const mounts = {
    register: view, reset: view, transcriptions: view, devices: view, settings: view, settingsSections: view, download: view,
    mic: (root, deps) => {
      card = { root, deps, view: mountMic(root, { ...deps, capture, net, isSecureContext: true, setTimeout: () => 1, clearTimeout: () => {} }) };
      return card.view;
    },
    admin: (roots, deps) => { admin.push(deps); return { refreshStatus: async () => {} }; },
  };
  initSitePage({
    document: doc, window: win, location, history, fetch, crypto, mounts, now: () => clock.at,
    clipboard: { writeText: async (text) => { if (clipboardFails) throw new Error('refused'); copied.push(text); } },
  });
  const el = doc.elements;
  async function signIn() {
    el['login-username'].value = 'account one';
    el['login-password'].value = 'typed sample text';
    await el['login-form'].fire('submit');
    await drain();
  }
  async function navigate(next) {
    location.hash = next;
    for (const listener of win.listeners) if (listener.type === 'hashchange') listener.fn();
    await drain();
  }
  const tap = async () => { await card.root.children[0].click(); await drain(); };
  // One take through the card: the first tap records, the second sends.
  const speak = async () => { await tap(); await tap(); };
  await signIn();
  return { el, posts, copied, admin, clock, signIn, navigate, tap, speak, mic: () => card };
}

export const notice = (page) => (page.el['home-notice'].hidden ? '' : page.el['home-notice'].text);
export const words = (page) => page.el['last-transcript'].text;
export function recordOf({ body }) {
  const frame = Buffer.from(body.encrypted, 'base64');
  const sealed = { nonce: new Uint8Array(frame.subarray(0, 12)), ciphertext: new Uint8Array(frame.subarray(12, -16)), tag: new Uint8Array(frame.subarray(-16)) };
  return JSON.parse(new TextDecoder().decode(createCipher(new Uint8Array(DEK)).open(sealed, new TextEncoder().encode(body.client_id + '\n' + body.key_version))));
}
