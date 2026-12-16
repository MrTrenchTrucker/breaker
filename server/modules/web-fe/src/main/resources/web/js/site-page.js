// Website page: the DOM glue for index.html. Only this file touches document, window and location for the site.
// It signs the person in through web-session.js (token and data key in memory only), shows one view at a time from
// the URL fragment (web-router.js), and mounts the built views into their roots: the register card, the history
// list, the device list and the app download. Every sentence is written with textContent.
import * as cryptoModule from './signin-crypto.js';
import { createNet } from './signin-net.js';
import { conversionSummaryText } from './signin.js';
import { createBootstrapCrypto } from './bootstrap-crypto.js';
import { createBootstrapNet } from './bootstrap-net.js';
import { createCipher } from './aesgcm.js';
import { unseal } from './unseal.js';
import { createRecordEncrypt } from './conversion-encrypt.js';
import { createRecordUpload } from './conversion-upload.js';
import { createPendingSealed } from './pending-sealed.js';
import { createPendingSealedNet } from './pending-sealed-net.js';
import { createWebSession } from './web-session.js';
import { HOME, ROUTES, hashFor, resolve } from './web-router.js';
import { createRegister } from './register.js';
import { createRegisterNet } from './register-net.js';
import { createReset } from './reset.js';
import { createResetNet } from './reset-net.js';
import { randomBytes } from './vendor/noble-ciphers/utils.js';
import { mountRegister } from './register-view.js';
import { mountReset } from './reset-view.js';
import { mountTranscriptions } from './transcriptions-view.js';
import { createTranscriptionsNet } from './transcriptions-net.js';
import { mountDevices } from './devices-view.js';
import { createDevicesNet } from './devices-net.js';
import { mountDownload } from './download-view.js';
import { createDownloadNet } from './download.js';
import { mountAdminPanel } from './admin-panel.js';

export const PAGE_MESSAGES = Object.freeze({
  not_available: 'Signing in is not available in this browser.',
  signing_in: 'Signing in. This takes a few seconds.',
  signed_out: 'You are signed out.',
  session_ended: 'Your session ended, so sign in again.',
  registered: 'Your account is ready. Sign in with it below.',
  reset_done: 'Your password is reset. Sign in with your new password.',
  reset: 'This account was reset on ',
  rekeyed: 'The keys of this account last changed on ',
});

const TITLES = Object.freeze({
  home: 'Breaker', reset: 'Complete your reset', history: 'History', devices: 'Devices', download: 'Get the App', admin: 'Admin',
});

// A stored_at or last_seen stamp as local text; a stamp that does not parse is shown as it came.
export function formatStamp(iso) {
  if (typeof iso !== 'string' || iso === '') return '';
  const ms = Date.parse(iso);
  return Number.isNaN(ms) ? iso : new Date(ms).toLocaleString();
}

// The one banner line after a sign-in: the reset and re-key dates (each only when the login carried one) and the
// pending conversion counts (only when there was something to convert).
export function bannerText(info, format = formatStamp) {
  const parts = [];
  if (info.resetAt !== null) parts.push(PAGE_MESSAGES.reset + format(info.resetAt) + '.');
  if (info.rekeyedAt !== null) parts.push(PAGE_MESSAGES.rekeyed + format(info.rekeyedAt) + '.');
  const c = info.conversion;
  if (c.converted + c.skipped + c.failed > 0) parts.push(conversionSummaryText(c));
  return parts.join(' ');
}

function defaultMounts() {
  return {
    register: mountRegister, reset: mountReset, transcriptions: mountTranscriptions, devices: mountDevices, download: mountDownload,
    admin: mountAdminPanel,
  };
}

// The session's injected steps, built on the page's fetch and crypto. The pending-sealed conversion runs on every
// sign-in, exactly as on the app hand-off page, and writes nothing to the page itself.
function sessionDeps(fetchFn, crypto) {
  const net = createNet(fetchFn);
  const bootstrapNet = createBootstrapNet({ baseUrl: '', fetchFn });
  const pendingNet = createPendingSealedNet({ baseUrl: '', fetchFn });
  const silentRender = { showMessage() {}, showSignedOut() {} };
  const convert = async (token, keys) => {
    const conversion = createPendingSealed({
      unseal,
      encrypt: createRecordEncrypt({ cipher: createCipher(keys.dek) }),
      upload: createRecordUpload({ baseUrl: '', fetchFn, getToken: () => token }),
      fetch: pendingNet.fetchPendingSealed,
    });
    return conversion.run(token, keys.boxKey, keys.keyVersion, silentRender);
  };
  return {
    getSalt: net.getSalt,
    derive: crypto.derive,
    login: net.login,
    logout: net.logout,
    boxPublicKey: crypto.boxPublicKey,
    bootstrap: createBootstrapCrypto().bootstrap,
    postKeys: bootstrapNet.postKeys,
    convert,
  };
}

export function initSitePage({
  document, window, location, history, fetch, crypto, clipboard, now = () => Date.now(), mounts = defaultMounts(),
}) {
  const $ = (id) => document.getElementById(id);
  const views = {};
  for (const name of Object.keys(ROUTES)) views[name] = $('view-' + name);
  const nav = { history: $('nav-history'), devices: $('nav-devices'), admin: $('nav-admin') };
  const loginLink = $('nav-login');
  const logoutButton = $('nav-logout');
  const banner = $('site-banner');
  const who = $('site-who');
  const form = $('login-form');
  const username = $('login-username');
  const password = $('login-password');
  const submit = $('login-submit');
  const status = $('login-status');
  const signedOutCards = [$('login-card'), $('register-card')];
  const roots = {
    history: $('history-root'), devices: $('devices-root'), download: $('download-root'), register: $('register-root'), reset: $('reset-root'),
  };
  const adminRoots = {
    status: $('admin-status'), users: $('admin-users-root'), tokens: $('admin-tokens-root'),
    store: $('admin-store-root'), settings: $('admin-settings-root'), service: $('admin-service-root'), gitTag: $('admin-git-tag-root'),
  };

  const fetchFn = (url, init) => fetch(url, init);
  const session = createWebSession(sessionDeps(fetchFn, crypto));
  const getToken = () => session.getToken();
  let shown = null;
  // When this browser first saw each service down; kept for the session only.
  let statusMemory = null;
  // Bumped whenever the session ends or a new one starts. A status answer carries the mark of
  // the session that mounted the view, so one landing after that session is gone is dropped.
  let sessionMark = 0;
  let running = false;
  function say(text) { status.textContent = text; }
  function showBanner(text) { banner.textContent = text; banner.hidden = text === ''; }
  function empty(root) { while (root.firstChild !== null) root.removeChild(root.firstChild); }
  // Empties every root of one view; the admin view has five.
  function clearView(name) {
    for (const root of name === 'admin' ? Object.values(adminRoots) : [roots[name]]) empty(root);
  }

  // A view's own 401 or 403: the server already ended the session, so the page drops it with no logout call.
  function onSignedOut() {
    session.drop();
    sessionMark += 1;
    statusMemory = null;
    showBanner('');
    say(PAGE_MESSAGES.session_ended);
    go(HOME);
  }

  const copy = async (text) => {
    try {
      await clipboard.writeText(text);
      return 'COPIED';
    } catch {
      return 'FAILED';
    }
  };

  // Each view is mounted fresh when it is opened, so it loads the current answer and holds nothing from before.
  const mounters = {
    history: (root) => mounts.transcriptions(root, {
      getToken, onSignedOut, net: createTranscriptionsNet({ baseUrl: '', fetchFn }), dek: session.dek(), copy, format: formatStamp,
    }),
    devices: (root) => mounts.devices(root, {
      getToken, onSignedOut, net: createDevicesNet({ baseUrl: '', fetchFn }), format: formatStamp,
    }),
    download: (root) => mounts.download(root, { net: createDownloadNet({ baseUrl: '', fetchFn }), origin: location.origin }).load(),
    reset: (root) => mounts.reset(root, { reset: createReset({ random: randomBytes, derive: crypto.derive, completeReset: createResetNet({ baseUrl: '', fetchFn }).completeReset, bootstrap: createBootstrapCrypto().bootstrap, postKeys: createBootstrapNet({ baseUrl: '', fetchFn }).postKeys }).run, onReset: () => { go(HOME); say(PAGE_MESSAGES.reset_done); username.focus(); } }),
    admin: () => {
      const mark = sessionMark;
      mounts.admin(adminRoots, {
        getToken, onSignedOut, fetchFn, format: formatStamp, now, memory: statusMemory,
        // The answer belongs to the session that mounted this view. Once that session is gone or
        // replaced, a late answer must not refill the memory of the session that follows.
        onMemory: (next) => { if (mark === sessionMark) statusMemory = next; },
      }).refreshStatus();
    },
  };

  function render() {
    const signedIn = session.signedIn();
    const route = resolve(location.hash, { signedIn, isAdmin: session.isAdmin() });
    if (location.hash !== hashFor(route)) history.replaceState(null, '', hashFor(route));
    nav.history.hidden = !signedIn;
    nav.devices.hidden = !signedIn;
    nav.admin.hidden = !session.isAdmin();
    loginLink.hidden = signedIn;
    logoutButton.hidden = !signedIn;
    who.textContent = signedIn ? session.username() : '';
    for (const card of signedOutCards) card.hidden = signedIn;
    for (const [name, view] of Object.entries(views)) view.hidden = name !== route;
    document.title = TITLES[route];
    if (route !== shown || route === HOME) {
      for (const name of Object.keys(mounters)) if (name !== route) clearView(name);
      if (Object.hasOwn(mounters, route)) {
        clearView(route);
        mounters[route](roots[route]);
      }
    }
    shown = route;
  }

  function go(route) {
    history.replaceState(null, '', hashFor(route));
    render();
  }

  function signOut() {
    session.end();
    sessionMark += 1;
    statusMemory = null;
    showBanner('');
    say(PAGE_MESSAGES.signed_out);
    go(HOME);
  }

  form.addEventListener('submit', async (event) => {
    event.preventDefault();
    if (running || crypto.available !== true) return;
    running = true;
    submit.disabled = true;
    let typed = password.value;
    password.value = '';
    say(PAGE_MESSAGES.signing_in);
    try {
      const result = await session.signIn(username.value, typed);
      if (result.ok) {
        sessionMark += 1;
        say('');
        showBanner(bannerText(result.info));
        go('history');
      } else {
        say(result.message);
      }
    } finally {
      typed = '';
      running = false;
      submit.disabled = false;
    }
  });

  loginLink.addEventListener('click', () => {
    username.focus();
  });
  logoutButton.addEventListener('click', signOut);
  window.addEventListener('hashchange', render);
  // A back-forward-cache restore fires pageshow. The page ended its session on pagehide, so the restored
  // view re-reads the session instead of showing the signed-in view it came back with.
  window.addEventListener('pageshow', render);
  window.addEventListener('pagehide', () => {
    password.value = '';
    session.end();
    sessionMark += 1;
  });

  const registerNet = createRegisterNet({ baseUrl: '', fetchFn });
  const net = createNet(fetchFn);
  mounts.register(roots.register, {
    register: createRegister({
      // The salt comes from the browser's crypto.getRandomValues, the source aesgcm.js and bootstrap-crypto.js use.
      random: randomBytes,
      derive: crypto.derive,
      register: registerNet.register,
      login: net.login,
      bootstrap: createBootstrapCrypto().bootstrap,
      postKeys: createBootstrapNet({ baseUrl: '', fetchFn }).postKeys,
    }),
    onRegistered: () => {
      say(PAGE_MESSAGES.registered);
      username.focus();
    },
  });

  if (crypto.available !== true) {
    username.disabled = true;
    password.disabled = true;
    submit.disabled = true;
    say(PAGE_MESSAGES.not_available);
  }
  render();
  return { session, render };
}

// The page runs itself only in a browser, where document is an object. Under node nothing runs.
if (typeof document === 'object' && document !== null) {
  initSitePage({
    document,
    window,
    location,
    history,
    fetch: (url, init) => fetch(url, init),
    crypto: cryptoModule,
    clipboard: navigator.clipboard,
  });
}
