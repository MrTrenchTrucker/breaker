// The password change on the settings page: one section under the settings view, a heading and the change form from
// password-change-view.js. The section is built only while a person is signed in. Its run is the real flow from
// password-change.js, wired from the page's own modules the way the integration test wires them. A committed change
// ends this session, because the person signs in again with the new password. While a retry waits, the status line
// of the form shows the waiting sentence.
import { createPasswordChange } from './password-change.js';
import { createPasswordChangeNet } from './password-change-net.js';
import { wrapPrevious } from './password-change-wrap.js';
import { createRowRekey, decodeRowFrame, encodeRowFrame } from './password-change-rows.js';
import { createTranscriptionsNet } from './transcriptions-net.js';
import { createRecordUpload } from './conversion-upload.js';
import { createBackoffUpload } from './password-change-backoff.js';
import { isStrictBody } from './conversion-encrypt.js';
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

function copyOf(bytes) {
  return bytes === null ? null : new Uint8Array(bytes);
}

// The pause between upload attempts, in milliseconds. A test passes its own wait, so it never waits in real time.
const defaultWait = (ms) => new Promise((resolve) => { setTimeout(resolve, ms); });

// The real flow. The list and the row upload both take the token the session holds now. The row upload backs off
// on a rate-limited answer, with the injected wait.
function flowFor(fetchFn, crypto, session, wait) {
  const upload = createBackoffUpload({
    upload: createRecordUpload({ baseUrl: '', fetchFn, getToken: () => session.getToken() }),
    wait,
  });
  const rows = createRowRekey({
    listPage: createTranscriptionsNet({ baseUrl: '', fetchFn }).listTranscriptions,
    upload,
    decodeFrame: decodeRowFrame,
    encodeFrame: encodeRowFrame,
    strict: isStrictBody,
  });
  return createPasswordChange({
    net: createPasswordChangeNet({ baseUrl: '', fetchFn }),
    rows,
    derive: crypto.derive,
    bootstrap: createBootstrapCrypto().bootstrap,
    randomBytes,
    checkPassword,
    wrapPrevious,
    wipe: wipeBytes,
  });
}

// Mounts the section into root. Nothing is mounted while no one is signed in.
export function mountPasswordChangeSection(root, { session, fetchFn, crypto, onSignedOut, onChanged = onSignedOut, document, wait = defaultWait }) {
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
  const flow = flowFor(fetchFn, crypto, session, waitShown);
  // The view's onDone takes no outcome, so the outcome of the last run is kept here.
  let outcome = null;
  const view = mountPasswordChange(body, {
    run: async ({ oldText, newText }) => {
      outcome = await flow.run({
        token: session.getToken(),
        username: session.username(),
        oldText,
        newText,
        oldDek: copyOf(session.dek()),
        oldVersion: session.keyVersion(),
      });
      if (outcome === 'signed_out') onSignedOut();
      return outcome;
    },
    onDone: () => { if (ENDS_SESSION.includes(outcome)) onChanged(); },
  });
  setStatus = view.setStatus;
}
