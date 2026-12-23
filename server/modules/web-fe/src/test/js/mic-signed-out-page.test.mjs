// The microphone sign-out tests. A 401 from the server on the microphone upload or on the job poll ends the
// website session: the page drops the token, leaves home, and the home view shows the signed-out state with
// the microphone card hidden. The page runs on fakes: the real microphone view and the real adapter, with the
// page fetch answering the upload and the poll, a fake capture and timers the test fires by hand.
import test from 'node:test';
import assert from 'node:assert/strict';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { mountMic } from '../../main/resources/web/js/mic-view.js';
import { BOX_PUB, KEK, VERIFIER, loginAnswer, poisoned, saltAnswer } from './signin-fixtures.mjs';
import { fakeDocument } from './site-dom-fixtures.mjs';

const ORIGIN = 'http://page.test:8080';
const HOST = 'page.test:8080';
const JOB_ID = 'job-77';

const IDS = [
  'view-home', 'view-reset', 'view-setup', 'view-history', 'view-devices', 'view-settings', 'view-download',
  'nav-history', 'nav-devices', 'nav-settings', 'nav-login', 'nav-logout', 'nav-signout', 'site-banner', 'site-who',
  'login-form', 'login-username', 'login-password', 'login-submit', 'login-status', 'login-card', 'register-card',
  'mic-root', 'mic-card', 'server-value', 'last-dictation-row', 'last-dictation-value', 'transcript-card', 'last-transcript',
  'history-root', 'devices-root', 'settings-root', 'download-root', 'register-root', 'reset-root',
  'admin-wrapper', 'admin-status', 'admin-users-root', 'admin-tokens-root', 'admin-store-root', 'admin-settings-root', 'admin-service-root', 'admin-git-tag-root', 'admin-updates-root',
];

const flush = () => new Promise((resolve) => setImmediate(resolve));

function reply(status, body) {
  return { status, json: async () => body };
}

// A microphone answer as the adapter reads it: the status, the body text and the headers.
function answer(status, text = '{"error":"no"}') {
  return { status, text: async () => text, headers: { get: () => null } };
}

// Timers the test fires by hand. Firing them runs every cap timer that has not been cleared.
function fakeTimers() {
  let timers = new Map();
  let nextHandle = 1;
  return {
    setTimeout(fn) {
      const handle = nextHandle;
      nextHandle += 1;
      timers.set(handle, fn);
      return handle;
    },
    clearTimeout(handle) {
      timers.delete(handle);
    },
    fireTimers() {
      const pending = [...timers.values()];
      timers = new Map();
      for (const fn of pending) fn();
    },
  };
}

// A signed-in page. The upload and the poll answer what the test passes in; the rest answers as the sign-in does.
function mountPage({ upload, poll }) {
  const doc = fakeDocument(IDS);
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  globalThis.document = doc;
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  const timers = fakeTimers();
  const take = { starts: 0 };
  const capture = {
    async start() {
      take.starts += 1;
      return null;
    },
    stop() {
      return Int16Array.of(100, -100, 300);
    },
  };
  const sent = [];
  const mics = [];
  const win = { isSecureContext: true, listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash: '', origin: ORIGIN, host: HOST };
  const history = { replaceState(state, unused, url) { location.hash = url; } };
  const fetch = async (url) => {
    sent.push(url);
    if (url === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (url === '/v1/auth/login') return reply(200, loginAnswer().body);
    if (url === '/v1/sync/pending-sealed') return reply(200, []);
    if (url === '/v1/audio/transcriptions') return upload;
    if (url === `/v1/jobs/${JOB_ID}`) return poll;
    return reply(204, null);
  };
  const crypto = {
    available: true,
    derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }),
    boxPublicKey: async () => new Uint8Array(BOX_PUB),
  };
  const record = (root) => {
    root.appendChild(globalThis.document.createElement('div'));
    return { load: async () => {} };
  };
  const mounts = {
    register: (root) => record(root),
    reset: (root) => record(root),
    transcriptions: (root) => record(root),
    devices: (root) => record(root),
    settings: (root) => record(root),
    download: (root) => record(root),
    settingsSections: (root) => record(root),
    mic: (root, deps) => {
      mics.push({ getToken: deps.getToken });
      return mountMic(root, {
        ...deps,
        capture,
        isSecureContext: () => true,
        setTimeout: (fn) => timers.setTimeout(fn),
        clearTimeout: (handle) => timers.clearTimeout(handle),
      });
    },
    admin: (roots) => {
      for (const root of Object.values(roots)) root.appendChild(globalThis.document.createElement('div'));
      return { refreshStatus: async () => {} };
    },
  };
  initSitePage({ document: doc, window: win, location, history, fetch, crypto, clipboard: { writeText: async () => {} }, mounts });
  const el = doc.elements;
  async function signIn() {
    el['login-username'].value = 'account one';
    el['login-password'].value = 'typed sample text';
    await el['login-form'].fire('submit');
  }
  async function navigate(next) {
    location.hash = next;
    for (const l of win.listeners) if (l.type === 'hashchange') l.fn();
    await flush();
  }
  return { el, take, timers, sent, mics, signIn, navigate };
}

// Signs in, opens home and starts a take with the card's own button.
async function recordingOnHome(upload, poll) {
  const page = mountPage({ upload, poll });
  await page.signIn();
  await page.navigate('#home');
  page.el['mic-root'].children[0].click();
  await flush();
  assert.equal(page.take.starts, 1, 'the take did not start on home');
  return page;
}

test('a 401 on the microphone upload ends the website session', async () => {
  const page = await recordingOnHome(answer(401), null);
  page.timers.fireTimers();
  await flush();
  assert.equal(page.el['mic-card'].hidden, true, 'the mic card shows after a 401 on the upload, so the home view is not signed out');
  assert.equal(Boolean(page.mics[0].getToken()), false, 'the session token is kept after a 401 on the upload');
  assert.equal(page.sent.some((url) => url.startsWith('/v1/jobs/')), false, 'a job poll reached the server after a 401 on the upload');
});

test('a 401 on the microphone job poll ends the website session', async () => {
  const page = await recordingOnHome(answer(202, JSON.stringify({ job_id: JOB_ID, status: 'queued' })), answer(401));
  page.timers.fireTimers();
  await flush();
  assert.ok(page.sent.includes(`/v1/jobs/${JOB_ID}`), 'the job poll did not reach the server');
  assert.equal(page.el['mic-card'].hidden, true, 'the mic card shows after a 401 on the poll, so the home view is not signed out');
  assert.equal(Boolean(page.mics[0].getToken()), false, 'the session token is kept after a 401 on the poll');
});
