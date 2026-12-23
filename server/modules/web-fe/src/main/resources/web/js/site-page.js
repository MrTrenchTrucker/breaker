// Website page: the DOM glue for index.html. Only this file touches document, window and location for the site.
// It signs the person in through web-session.js (token and data key in memory only), shows one view at a time from
// the URL fragment (web-router.js), and mounts the built views into their roots: the setup screen, the history
// list, the device list and the app download. Every sentence is written with textContent.
import * as cryptoModule from './signin-crypto.js';
import { createNet } from './signin-net.js';
import { createBootstrapCrypto } from './bootstrap-crypto.js';
import { createBootstrapNet } from './bootstrap-net.js';
import { createCipher } from './aesgcm.js';
import { unseal } from './unseal.js';
import { createRecordEncrypt } from './conversion-encrypt.js';
import { createRecordUpload } from './conversion-upload.js';
import { createPendingSealed } from './pending-sealed.js';
import { createPendingSealedNet } from './pending-sealed-net.js';
import { createSessionDeps } from './session-deps.js';
import { createWebSession } from './web-session.js';
import { createSessionProbe } from './session-probe.js';
import { createSessionStore } from './session-store.js';
import { browserStoreDeps } from './session-adapter.js';
import { createSessionSync } from './session-sync.js';
import { createSiteRestore } from './site-restore.js';
import { HOME, ROUTES, hashFor, resolve } from './web-router.js';
import { createRegister } from './register.js';
import { createRegisterNet } from './register-net.js';
import { createReset } from './reset.js';
import { createResetNet } from './reset-net.js';
import { randomBytes } from './vendor/noble-ciphers/utils.js';
import { mountRegister } from './register-view.js';
import { mountReset } from './reset-view.js';
import { mountTranscriptions } from './transcriptions-view.js';
import { createCopy } from './site-copy.js';
import { createTranscriptionsNet } from './transcriptions-net.js';
import { mountDevices } from './devices-view.js';
import { mountMic } from './mic-view.js';
import { createHomeStatus } from './home-status.js';
import { createDevicesNet } from './devices-net.js';
import { mountDownload } from './download-view.js';
import { createDownloadNet, hideWithoutRelease } from './download.js';
import { mountAdminPanel } from './admin-panel.js';
import { mountSettings } from './settings-view.js';
import { mountSettingsSections } from './settings-sections.js';
import { mountMenu } from './menu-toggle.js';
import { PAGE_MESSAGES, formatStamp, bannerText, signedUpText } from './site-text.js';
import { getCoarseBrowserLabel } from './browser-label.js';
export { PAGE_MESSAGES, formatStamp, bannerText, signedUpText } from './site-text.js';

const TITLES = Object.freeze({
  home: 'Breaker', reset: 'Complete your reset', setup: 'Set up the admin account', history: 'History', devices: 'Devices', settings: 'Settings', download: 'Get the App',
});

function defaultMounts() {
  return {
    register: mountRegister, reset: mountReset, transcriptions: mountTranscriptions, devices: mountDevices, download: mountDownload,
    admin: mountAdminPanel, settings: mountSettings,
    settingsSections: mountSettingsSections, mic: mountMic,
  };
}

export function initSitePage({
  document, window, location, history, fetch, crypto, clipboard, now = () => Date.now(), mounts = defaultMounts(),
  store = null, channelFactory = null,
}) {
  const $ = (id) => document.getElementById(id);
  const views = {};
  for (const name of Object.keys(ROUTES)) views[name] = $('view-' + name);
  const nav = { history: $('nav-history'), devices: $('nav-devices'), settings: $('nav-settings'), signOut: $('nav-signout') };
  const loginLink = $('nav-login'); const logoutButton = $('nav-logout');
  const banner = $('site-banner'); const who = $('site-who');
  const form = $('login-form');
  const username = $('login-username');
  const password = $('login-password');
  const submit = $('login-submit');
  const status = $('login-status');
  const signedOutCards = [$('login-card')];
  const roots = {
    history: $('history-root'), devices: $('devices-root'), download: $('download-root'), setup: $('register-root'), reset: $('reset-root'), settings: $('settings-root'), home: $('mic-root'),
  };
  const adminRoots = {
    status: $('admin-status'), users: $('admin-users-root'), tokens: $('admin-tokens-root'),
    store: $('admin-store-root'), settings: $('admin-settings-root'), service: $('admin-service-root'), gitTag: $('admin-git-tag-root'), updates: $('admin-updates-root'),
  };
  if ($('nav-menu') !== null && $('site-nav') !== null) mountMenu({ button: $('nav-menu'), nav: $('site-nav'), document, rows: [$('nav-how'), $('nav-about')], onRow: () => showBanner('Not available yet.') });

  const fetchFn = (url, init) => fetch(url, init);
  const keepBox = $('login-keep');
  const keptLine = $('site-kept');
  const session = createWebSession({ ...createSessionDeps(fetchFn, crypto), store, probe: createSessionProbe({ fetchFn }), wantKeep: () => keepBox !== null && keepBox.checked === true });
  // A sign-out in one tab signs the other tabs out through the same channel name.
  const sync = createSessionSync({ factory: channelFactory, name: 'breaker-session', onSignOut: () => { session.end(); leave(PAGE_MESSAGES.signed_out); } });
  const getToken = () => session.getToken();
  let shown = null;
  let mic = null;
  // When this browser first saw each service down; kept for the session only.
  let statusMemory = null;
  // Bumped whenever the session ends or a new one starts. A status answer carries the mark of
  // the session that mounted the view, so one landing after that session is gone is dropped.
  let sessionMark = 0;
  let running = false;
  function say(text) { status.textContent = text; }
  function shownTheme() { const v = document.documentElement.getAttribute('data-theme'); return v === 'light' || v === 'dark' ? v : null; }
  function showBanner(text) { banner.textContent = text; banner.hidden = text === ''; }
  function empty(root) { while (root.firstChild !== null) root.removeChild(root.firstChild); }
  // Empties every root of one view; settings also holds the admin roots, and home ends its microphone take first.
  function clearView(name) {
    if (name === 'home') { mic?.dispose?.(); mic = null; }
    for (const root of name === 'settings' ? [roots.settings, ...Object.values(adminRoots)] : [roots[name]]) { if (root !== null) empty(root); }
  }

  // A view's own 401 or 403: the server has ended the session, so the page drops it with no logout call. Each
  // callback acts only on the session whose token the view received at mount, so a late answer never ends a later one.
  const onSignedOutFor = (token) => () => { if (getToken() === token) { session.drop(); leave(PAGE_MESSAGES.session_ended); } };

  // A committed password change: the server keeps this session, so the page ends it with a logout for its token.
  const onChangedFor = (token) => () => { if (getToken() === token) { session.end(); leave(PAGE_MESSAGES.session_ended); } };

  // Forgets this page's view of the session and shows one sentence on the home view.
  function leave(text) {
    sessionMark += 1;
    if (keepBox !== null) keepBox.checked = false;
    statusMemory = null;
    showBanner('');
    say(text);
    go(HOME);
  }

  // The copy helper the history view receives; the paths it takes live in site-copy.js.
  const copy = createCopy({ window, document, clipboard });
  const home = createHomeStatus({ document, host: location.host });

  // Each view is mounted fresh when it is opened, so it loads the current answer and carries nothing from before.
  const mounters = {
    history: (root) => mounts.transcriptions(root, {
      getToken, onSignedOut: onSignedOutFor(getToken()), net: createTranscriptionsNet({ baseUrl: '', fetchFn }), dek: session.dek(), copy, format: formatStamp,
    }),
    devices: (root) => mounts.devices(root, {
      getToken, onSignedOut: onSignedOutFor(getToken()), net: createDevicesNet({ baseUrl: '', fetchFn }), format: formatStamp, kept: () => session.kept(),
    }),
    settings: (root) => {
      mounts.settings(root, {
        initial: shownTheme(),
        setTheme: (value) => {
          if (value === null) document.documentElement.removeAttribute('data-theme');
          else document.documentElement.setAttribute('data-theme', value);
        },
        document,
      });
      mounts.settingsSections(root, { session, fetchFn, crypto, onSignedOut: onSignedOutFor(getToken()), onChanged: onChangedFor(getToken()), document });
      if (session.isAdmin()) {
        const mark = sessionMark;
        // Once that session is gone or replaced, a late answer must not refill the memory of the next session.
        mounts.admin(adminRoots, {
          getToken, onSignedOut: onSignedOutFor(getToken()), fetchFn, format: formatStamp, now, memory: statusMemory,
          onMemory: (next) => { if (mark === sessionMark) statusMemory = next; },
          ownUsername: () => session.username(),
        }).refreshStatus();
      }
    },
    download: (root) => mounts.download(root, { net: createDownloadNet({ baseUrl: '', fetchFn }), origin: location.origin }).load(),
    reset: (root) => mounts.reset(root, { reset: createReset({ random: randomBytes, derive: crypto.derive, completeReset: createResetNet({ baseUrl: '', fetchFn, getBrowserLabel: getCoarseBrowserLabel }).completeReset, bootstrap: createBootstrapCrypto().bootstrap, postKeys: createBootstrapNet({ baseUrl: '', fetchFn }).postKeys }).run, onReset: () => { go(HOME); say(PAGE_MESSAGES.reset_done); username.focus(); } }),
    home: (root) => { const signedIn = session.signedIn(); home.setSignedIn(signedIn); if (signedIn) mic = mounts.mic(root, { getToken, copy, onSignedOut: onSignedOutFor(getToken()), onResult: home.showDictation, getUserMedia: (constraints) => window.navigator.mediaDevices.getUserMedia(constraints), AudioContext: window.AudioContext, AudioWorkletNode: window.AudioWorkletNode, isSecureContext: () => window.isSecureContext, fetchFn, baseUrl: '' }); },
    // The setup screen carries the register form: the same form and the same calls the site makes for a
    // first account, mounted fresh each time the screen opens.
    setup: (root) => {
      const registerNet = createRegisterNet({ baseUrl: '', fetchFn });
      const net = createNet(fetchFn, getCoarseBrowserLabel);
      mounts.register(root, {
        // The salt comes from the browser's crypto.getRandomValues, the source aesgcm.js and bootstrap-crypto.js use.
        register: createRegister({
          random: randomBytes,
          derive: crypto.derive,
          register: registerNet.register,
          login: net.login,
          bootstrap: createBootstrapCrypto().bootstrap,
          postKeys: createBootstrapNet({ baseUrl: '', fetchFn }).postKeys,
          adopt: session.adopt,
        }),
        onRegistered: () => {
          if (session.signedIn()) {
            sessionMark += 1;
            say('');
            showBanner(signedUpText(session.username()));
            // A registration lands on home, not history.
            go(HOME);
            session.keepSettled().then(() => render());
          } else {
            say(PAGE_MESSAGES.registered);
            username.focus();
          }
        },
      });
    },
  };

  function paintChrome(signedIn) {
    nav.history.hidden = nav.devices.hidden = nav.settings.hidden = !signedIn;
    $('admin-wrapper').hidden = !session.isAdmin();
    loginLink.hidden = signedIn;
    logoutButton.hidden = nav.signOut.hidden = !signedIn;
    if (keptLine !== null) keptLine.hidden = !session.kept();
    who.textContent = signedIn ? session.username() : '';
    for (const card of signedOutCards) card.hidden = signedIn;
  }

  function render() {
    const signedIn = session.signedIn();
    const route = resolve(location.hash, { signedIn, isAdmin: session.isAdmin() });
    if (location.hash !== hashFor(route)) history.replaceState(null, '', hashFor(route));
    paintChrome(signedIn);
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
    sync.announce();
    leave(PAGE_MESSAGES.signed_out);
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
        go(HOME);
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
  for (const button of [logoutButton, nav.signOut]) button.addEventListener('click', signOut);
  window.addEventListener('hashchange', render);
  // A back-forward-cache restore fires pageshow. The page drops its memory on pagehide, so the signed-out chrome
  // shows and the signed-in views stay hidden while the restore runs; a kept sign-in is restored again after it.
  window.addEventListener('pageshow', (event) => { if (store !== null && event.persisted === true && !session.signedIn()) { paintChrome(false); for (const [name, who] of Object.entries(ROUTES)) if (who === 'signed_in') { clearView(name); views[name].hidden = true; } shown = null; restoreThenRender(); } else render(); });
  window.addEventListener('pagehide', () => {
    password.value = '';
    session.suspend(); clearView('home');
    sessionMark += 1;
  });

  if (crypto.available !== true) {
    username.disabled = true;
    password.disabled = true;
    submit.disabled = true;
    say(PAGE_MESSAGES.not_available);
  }
  hideWithoutRelease(fetchFn, location.origin, [$('nav-download'), $('download-card')]);
  // With a store, the first view waits for the restore, so a kept sign-in opens on its own view.
  const restorer = createSiteRestore({ session, store, say, showBanner, render, words: PAGE_MESSAGES, setTimeout: (fn, ms) => globalThis.setTimeout(fn, ms) });
  const restoreThenRender = () => restorer.run().then(render);
  if (store === null) render();
  else restoreThenRender();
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
    store: createSessionStore(browserStoreDeps(globalThis)),
    channelFactory: typeof BroadcastChannel === 'function' ? (name) => new BroadcastChannel(name) : null,
  });
}
