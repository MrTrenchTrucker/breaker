// Sign-in page: the DOM work for the sign-in page. Only this file touches document and window. The flow comes
// from signin.js, the four calls from signin-net.js, the first-login keys upload from bootstrap-net.js, the
// pending-sealed conversion from pending-sealed.js, and the three key functions from signin-crypto.js. Every
// message is written with textContent, and the password field is emptied after every run.
import * as cryptoModule from './signin-crypto.js';
import { createSignin, networkFailure } from './signin.js';
import { createNet } from './signin-net.js';
import { createBootstrapCrypto } from './bootstrap-crypto.js';
import { createBootstrapNet } from './bootstrap-net.js';
import { createCipher } from './aesgcm.js';
import { unseal } from './unseal.js';
import { createRecordEncrypt } from './conversion-encrypt.js';
import { createRecordUpload } from './conversion-upload.js';
import { createPendingSealed } from './pending-sealed.js';
import { createPendingSealedNet } from './pending-sealed-net.js';

export const PAGE_MESSAGES = Object.freeze({
  not_available: 'Signing in through the website is not available yet, so this page cannot hand your sign-in to the app.',
  bad_setup: 'This page could not be set up safely, so nothing was sent.',
  signed_in: 'Signed in. Returning to the app.',
  busy: 'Signing in...',
  submit: 'Sign in',
  signed_in_as: 'Signed in as ',
  opening: 'Opening Breaker.',
  open_button: 'Open Breaker',
  fallback: 'If Breaker does not open, tap Open Breaker.',
  unexpected: 'Sign-in could not finish. Try again.',
  interrupted: 'Sign-in was interrupted. Try again.',
});

// The wait between the confirmation block and the hand-off, in milliseconds.
export const HANDOFF_DELAY_MS = 1000;

// The sessionStorage key of the run flag. Its value is '1' while a run is open and nothing else.
export const RUN_FLAG_KEY = 'signin_run_open';

// Wires the five page elements to the sign-in flow. Every outcome is written to the status line.
export function initSigninPage({ document, window, location, history, fetch, crypto, cleanUrl }) {
  const form = document.getElementById('signin-form');
  const username = document.getElementById('signin-username');
  const password = document.getElementById('signin-password');
  const submit = document.getElementById('signin-submit');
  const status = document.getElementById('signin-status');
  let signin = null;
  let ready = false;
  let running = false;
  let handoffTimer = null;
  let blockShown = false;
  let pageHidden = false;

  // The run flag is sessionStorage text, '1' while a run is open. Each storage call is guarded: a refusing or
  // missing storage means no flag and no throw.
  function setRunFlag(on) {
    try {
      if (on) window.sessionStorage.setItem(RUN_FLAG_KEY, '1');
      else window.sessionStorage.removeItem(RUN_FLAG_KEY);
    } catch {
      // Storage refused: the page works without the flag.
    }
  }

  // Reads the flag and removes it. A flag found at load means the last run ended before it finished.
  function takeRunFlag() {
    try {
      const open = window.sessionStorage.getItem(RUN_FLAG_KEY) === '1';
      if (open) window.sessionStorage.removeItem(RUN_FLAG_KEY);
      return open;
    } catch {
      return false;
    }
  }

  // Writes the status line. An error is announced as an alert and styled as an error; a success clears the alert and the error style.
  function say(message, isError) {
    status.textContent = message;
    if (isError) {
      status.setAttribute('role', 'alert');
      status.classList.add('is-error');
    } else {
      status.setAttribute('role', 'status');
      status.classList.remove('is-error');
    }
  }

  // The submit button shows the busy text, aria-busy and the pressed look while a run is held.
  function setBusy(on) {
    if (on) {
      submit.textContent = PAGE_MESSAGES.busy;
      submit.setAttribute('aria-busy', 'true');
      submit.classList.add('is-busy');
    } else {
      submit.textContent = PAGE_MESSAGES.submit;
      submit.removeAttribute('aria-busy');
      submit.classList.remove('is-busy');
    }
  }

  // Hides the form and shows the confirmation block. The button opens the app link on every press. The timer opens it
  // only when no open has happened, so a press before the timer leaves the timer with nothing to do.
  function confirmHandoff({ open, username: name }) {
    let opened = false;
    const openNow = () => {
      opened = true;
      open();
    };
    form.hidden = true;
    const done = document.createElement('div');
    done.className = 'signin-done';
    done.setAttribute('role', 'status');
    const title = document.createElement('p');
    title.className = 'signin-done-name';
    title.textContent = PAGE_MESSAGES.signed_in_as + name + '.';
    const opening = document.createElement('p');
    opening.textContent = PAGE_MESSAGES.opening;
    const button = document.createElement('button');
    button.type = 'button';
    button.className = 'button-primary signin-open';
    button.textContent = PAGE_MESSAGES.open_button;
    button.addEventListener('click', openNow);
    const note = document.createElement('p');
    note.className = 'note';
    note.textContent = PAGE_MESSAGES.fallback;
    done.appendChild(title);
    done.appendChild(opening);
    done.appendChild(button);
    done.appendChild(note);
    form.parentNode.appendChild(done);
    blockShown = true;
    if (typeof window.setTimeout === 'function') {
      handoffTimer = window.setTimeout(() => {
        if (!opened) openNow();
      }, HANDOFF_DELAY_MS);
    } else {
      openNow();
    }
  }

  function disableAll() { username.disabled = true; password.disabled = true; submit.disabled = true; }

  form.addEventListener('submit', async (event) => {
    event.preventDefault();
    if (!ready || running) return;
    running = true;
    blockShown = false;
    setRunFlag(true);
    submit.disabled = true;
    setBusy(true);
    let typed = password.value;
    let ok = false;
    try {
      const result = await signin.run({ username: username.value, typedText: typed });
      ok = result.ok === true;
      // With the confirmation block shown, the status line stays empty: the block states the fact.
      if (result.ok && blockShown) {
        say('', false);
      } else {
        say(result.ok ? PAGE_MESSAGES.signed_in + (result.summary ? ' ' + result.summary : '') : result.message, !result.ok);
      }
    } catch {
      // A throw from inside the handler is shown as the generic line, so the handler itself never rejects.
      ok = false;
      say(PAGE_MESSAGES.unexpected, true);
    } finally {
      typed = '';
      password.value = '';
      running = false;
      // A page hidden during the run keeps the flag, so the next load shows the interrupted line.
      if (!pageHidden) setRunFlag(false);
      if (!ok) {
        setBusy(false);
        submit.disabled = false;
      }
      // A success without the confirmation block keeps the submit disabled and returns its label.
      if (ok && !blockShown) setBusy(false);
    }
  });

  const interrupted = takeRunFlag();
  if (typeof cleanUrl !== 'string' || cleanUrl === '') {
    say(PAGE_MESSAGES.bad_setup, true);
    form.hidden = true; // setup refused
    disableAll(); // setup refused
    return;
  }

  // Every request goes through this wrapper: when fetch itself rejects, the rejection becomes the network result.
  const netFetch = async (url, init) => {
    try {
      return await fetch(url, init);
    } catch {
      throw networkFailure();
    }
  };
  const net = createNet(netFetch);
  // The first-login keys upload is bootstrap-net.js's one net call, built with the page's own base URL (the same
  // root the calls use) and the wrapped fetch. Page code passes neither the random nor the wipe hook.
  const bootstrapNet = createBootstrapNet({ baseUrl: '', fetchFn: netFetch });
  // The pending-sealed conversion runs between the tamper check and the seal. Its own render writes
  // nothing to the page; the flow reads only the counts and the page shows one summary line.
  const pendingNet = createPendingSealedNet({ baseUrl: '', fetchFn: netFetch });
  const silentRender = { showMessage() {}, showSignedOut() {} };
  const convert = async (cur, keys) => {
    const encrypt = createRecordEncrypt({ cipher: createCipher(keys.dek) });
    const upload = createRecordUpload({ baseUrl: '', fetchFn: netFetch, getToken: () => cur.token });
    const conversion = createPendingSealed({
      unseal,
      encrypt,
      upload,
      fetch: pendingNet.fetchPendingSealed,
    });
    return conversion.run(cur.token, keys.boxKey, keys.keyVersion, silentRender);
  };
  signin = createSignin({
    cleanUrl,
    history,
    location,
    getSalt: net.getSalt,
    derive: crypto.derive,
    login: net.login,
    boxPublicKey: crypto.boxPublicKey,
    seal: crypto.seal,
    startHandoff: net.startHandoff,
    bootstrap: createBootstrapCrypto().bootstrap,
    postKeys: bootstrapNet.postKeys,
    convert,
    logout: net.logout,
    confirmHandoff,
    // The keepalive logout is the net's own logout: the same path, headers and keepalive flag.
    logoutKeepalive: net.logout,
  });
  window.addEventListener('pagehide', () => {
    pageHidden = true;
    signin.pagehideLogout();
    signin.wipeAll();
    password.value = '';
    if (handoffTimer !== null) window.clearTimeout(handoffTimer);
  });
  // A page restored from the back/forward cache is shown again: the run flag is cleared on the next run's end.
  window.addEventListener('pageshow', () => {
    pageHidden = false;
  });

  const linked = signin.readLink(location.hash);
  if (!linked.ok) {
    say(linked.message, true);
    form.hidden = true; // link refused
    disableAll(); // link refused
    return;
  }
  if (crypto.available !== true) {
    disableAll(); // crypto unavailable
    say(PAGE_MESSAGES.not_available, true);
    return;
  }
  username.disabled = false;
  password.disabled = false;
  submit.disabled = false;
  ready = true;
  if (interrupted) say(PAGE_MESSAGES.interrupted, true);
}

// The page runs itself only in a browser, where document is an object. Under node nothing runs.
if (typeof document === 'object' && document !== null) {
  initSigninPage({
    document,
    window,
    location,
    history,
    fetch,
    crypto: cryptoModule,
    cleanUrl: location.pathname + location.search,
  });
}
