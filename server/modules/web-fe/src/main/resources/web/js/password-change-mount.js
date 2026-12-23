// The password change on the settings page: one section under the settings view, a heading and the change form from
// password-change-view.js. The section is built only while a person is signed in. Its run is the real flow from
// password-change.js, wired from the page's own modules the way the integration test wires them. A committed change
// ends this session, because the person signs in again with the new password. While a retry waits, the status line
// of the form shows the waiting sentence. Before the change request the waiting agent results are saved. When some
// can never be saved the form asks first, and the number that is lost is handed to onChanged, with true when older
// rows are left. A dead session that stops the change calls onNotChanged. One account has one run at a time on a
// page: the view can be left and opened again while a run goes on, so the mark of a run belongs to the session and
// not to the form.
import { createPasswordChange } from './password-change.js';
import { createPasswordChangeNet } from './password-change-net.js';
import { wrapPrevious } from './password-change-wrap.js';
import { createRecordUpload } from './conversion-upload.js';
import { createBackoffUpload } from './password-change-backoff.js';
import { createWaitingStep } from './password-change-waiting.js';
import { createNet } from './signin-net.js';
import { createPendingSealedNet } from './pending-sealed-net.js';
import { createConversion, createRowStep, pause } from './session-deps.js';
import { unwrapKeys } from './login-steps.js';
import { unseal } from './unseal.js';
import { seal } from './signin-seal.js';
import { getCoarseBrowserLabel } from './browser-label.js';
import { withTimeout } from './fetch-timeout.js';
import { createBootstrapCrypto } from './bootstrap-crypto.js';
import { checkPassword } from './register-policy.js';
import { randomBytes } from './vendor/noble-ciphers/utils.js';
import { wipeBytes } from './signin-link.js';
import { mountPasswordChange } from './password-change-view.js';
import { WAITING_SENTENCE } from './password-change-words.js';

// The heading over the form.
export const SECTION_HEADING = 'Password';

// The outcomes after which the person must sign in again.
const ENDS_SESSION = Object.freeze(['changed', 'changed_rows_pending']);

// The usernames with a run going on, for each session object.
const RUNNING = new WeakMap();

// Runs work, or answers still_running and does nothing while another run for the same username goes on.
async function alone(session, work) {
  const names = RUNNING.get(session) ?? new Set();
  RUNNING.set(session, names);
  const name = session.username();
  if (names.has(name)) return 'still_running';
  names.add(name);
  try {
    return await work();
  } finally {
    names.delete(name);
  }
}

// The step that saves the waiting agent results. Its sign-in makes a second session, which the step ends; its
// uploads take the session token of the run and back off like the row upload. The list and the sign-in end at the
// request timeout, so a stalled connection stops the step with its plain sentence.
function waitingFor(fetchFn, crypto, wait) {
  const timedFetch = (url, init) => fetchFn(url, withTimeout(init));
  const net = createNet(timedFetch, getCoarseBrowserLabel);
  return createWaitingStep({
    fetchList: createPendingSealedNet({ baseUrl: '', fetchFn: timedFetch }).fetchPendingSealed,
    login: net.login,
    logout: net.logout,
    unwrapKeys,
    unseal,
    seal,
    boxPublicKey: crypto.boxPublicKey,
    createConversion,
    createUpload: (token, seen) => createBackoffUpload({
      upload: createRecordUpload({
        baseUrl: '',
        fetchFn: async (url, init) => {
          const response = await fetchFn(url, init);
          seen(response?.status);
          return response;
        },
        getToken: () => token,
        tellRefusals: true,
      }),
      wait,
    }),
    wipe: wipeBytes,
  });
}

// The real flow. getToken answers the token of the run, or null once the session of that run is gone: a row never goes
// out with the token of the person who signs in next. The row upload backs off on a rate-limited answer, with the
// injected wait.
function flowFor(fetchFn, crypto, getToken, wait) {
  const rows = createRowStep({ fetchFn, getToken, wait });
  return createPasswordChange({
    net: createPasswordChangeNet({ baseUrl: '', fetchFn }),
    rows,
    derive: crypto.derive,
    bootstrap: createBootstrapCrypto().bootstrap,
    randomBytes,
    checkPassword,
    wrapPrevious,
    wipe: wipeBytes,
    waiting: waitingFor(fetchFn, crypto, wait),
  });
}

// Mounts the section into root. Nothing is mounted while no one is signed in.
export function mountPasswordChangeSection(root, { session, fetchFn, crypto, onSignedOut, onNotChanged = onSignedOut, onChanged = onSignedOut, document, wait = pause }) {
  if (session.dek() === null) return;
  const section = document.createElement('section');
  const heading = document.createElement('h3');
  heading.textContent = SECTION_HEADING;
  const body = document.createElement('div');
  section.appendChild(heading);
  section.appendChild(body);
  root.appendChild(section);
  // The status line of the form. It is set once the form is mounted, so until then a wait shows nothing.
  let setStatus = () => {};
  // The injected wait, with the waiting sentence in the status line while it runs. The line is cleared when it ends.
  const waitShown = async (ms) => {
    setStatus(WAITING_SENTENCE);
    try {
      await wait(ms);
    } finally {
      setStatus('');
    }
  };
  // The token of the run, and whether the page holds another session or none.
  let held = null;
  const gone = () => session.getToken() !== held;
  const flow = flowFor(fetchFn, crypto, () => (gone() ? null : held), waitShown);
  // The view's onDone takes no outcome, so the outcome of the last run is kept here.
  let outcome = null;
  const view = mountPasswordChange(body, {
    run: async ({ oldText, newText, accepted }) => {
      outcome = await alone(session, () => {
        held = session.getToken();
        // The flow takes its own copy of the data key before its first wait, and wipes it.
        return flow.run({
          token: held,
          username: session.username(),
          oldText,
          newText,
          oldDek: session.dek(),
          oldVersion: session.keyVersion(),
          accepted,
          gone,
        });
      });
      if (outcome === 'signed_out') onNotChanged();
      return outcome;
    },
    lost: () => flow.lostResults(),
    onDone: () => { if (ENDS_SESSION.includes(outcome)) onChanged(flow.lostResults(), outcome === 'changed_rows_pending'); },
  });
  setStatus = view.setStatus;
}
