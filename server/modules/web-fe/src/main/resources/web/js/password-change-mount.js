// The password change on the settings page: one section under the settings view, a heading and the change form from
// password-change-view.js. The section is built only while a person is signed in. Its run is the real flow from
// password-change.js, wired from the page's own modules the way the integration test wires them. A committed change
// ends this session, because the person signs in again with the new password.
import { createPasswordChange } from './password-change.js';
import { createPasswordChangeNet } from './password-change-net.js';
import { wrapPrevious } from './password-change-wrap.js';
import { createRowRekey, decodeRowFrame, encodeRowFrame } from './password-change-rows.js';
import { createTranscriptionsNet } from './transcriptions-net.js';
import { createRecordUpload } from './conversion-upload.js';
import { isStrictBody } from './conversion-encrypt.js';
import { createBootstrapCrypto } from './bootstrap-crypto.js';
import { checkPassword } from './register-policy.js';
import { randomBytes } from './vendor/noble-ciphers/utils.js';
import { wipeBytes } from './signin-link.js';
import { mountPasswordChange } from './password-change-view.js';

// The heading over the form.
export const SECTION_HEADING = 'Password';

// The outcomes after which the person must sign in again.
const ENDS_SESSION = Object.freeze(['changed', 'changed_rows_pending']);

function copyOf(bytes) {
  return bytes === null ? null : new Uint8Array(bytes);
}

// The real flow. The list and the row upload both take the token the session holds now.
function flowFor(fetchFn, crypto, session) {
  const rows = createRowRekey({
    listPage: createTranscriptionsNet({ baseUrl: '', fetchFn }).listTranscriptions,
    upload: createRecordUpload({ baseUrl: '', fetchFn, getToken: () => session.getToken() }),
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
export function mountPasswordChangeSection(root, { session, fetchFn, crypto, onSignedOut, document }) {
  if (session.dek() === null) return;
  const section = document.createElement('section');
  const heading = document.createElement('h3');
  heading.textContent = SECTION_HEADING;
  const body = document.createElement('div');
  section.appendChild(heading);
  section.appendChild(body);
  root.appendChild(section);
  const flow = flowFor(fetchFn, crypto, session);
  // The view's onDone takes no outcome, so the outcome of the last run is kept here.
  let outcome = null;
  mountPasswordChange(body, {
    run: async ({ oldText, newText }) => {
      outcome = await flow.run({
        token: session.getToken(),
        username: session.username(),
        oldText,
        newText,
        oldDek: copyOf(session.dek()),
        oldVersion: session.keyVersion(),
      });
      return outcome;
    },
    onDone: () => { if (ENDS_SESSION.includes(outcome)) onSignedOut(); },
  });
}
