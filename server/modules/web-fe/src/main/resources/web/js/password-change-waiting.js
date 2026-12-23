// The step before a password change that saves the waiting agent results. The server keeps each one as a copy
// sealed to the box key of the account, and a password change deletes every waiting copy, so each copy is turned
// into a history row right before the change request. The step reads the list, signs in once more to get the keys,
// signs that extra session out as soon as the keys are read, and runs the pending-sealed conversion, one copy at a
// time, with the session token for the uploads. A copy that can never be saved is counted and does not stop the
// change: its list entry is malformed, it does not open with the current box key, its body has the wrong form or is
// over the size limit, or the server refuses its upload for good. Every other failure stops the change. To tell a
// copy that does not open from broken crypto, a few constant bytes are sealed to the same box key and opened with
// the same opener. Every dependency is injected; createUpload(token, seen) reports each response status to seen.
// A run answers { outcome, lost } and never throws. No DOM, no network and no storage of its own.
import { field, readLoginAnswer, sameBytes } from './login-steps.js';
import { encodeBase64Padded } from './signin-link.js';
import { isClientId, isStrictServerBody } from './conversion-encrypt.js';

const PROBE = new TextEncoder().encode('breaker box check');
const UNSAVED = 'waiting_unsaved';
const SILENT = Object.freeze({ showMessage() {}, showSignedOut() {} });
// The largest body the apps read back.
const MAX_BODY_BYTES = 524288;
// The upload statuses that refuse a copy for good. A 409 means the state differs, so it is not one of them.
const REFUSED_FOR_GOOD = Object.freeze([400, 413]);

function answered(outcome, lost = 0) {
  return Object.freeze({ outcome, lost });
}

// The outcome for a login answer that stops the step, or null when the login is usable.
function loginStop(answer, read, keyVersion) {
  if (field(answer, 'status') === 429) return 'rate_limited';
  if (read.code === 'bad_credentials') return 'wrong_password';
  if (read.code === 'locked') return 'locked';
  if (read.code !== null) return UNSAVED;
  if (read.rekeyPending) return 'held';
  return read.keyVersion === keyVersion ? null : 'refused';
}

export function createWaitingStep(deps) {
  const {
    fetchList, login, logout, unwrapKeys, unseal, seal, boxPublicKey, createConversion, createUpload, wipe,
  } = deps;

  // True when a box sealed to the public half of this key opens with this key.
  async function opensOwnBox(boxKey) {
    const box = seal(PROBE, boxPublicKey(boxKey));
    const opened = await unseal(box, boxKey);
    return opened instanceof Uint8Array && opened.length === PROBE.length && sameBytes(opened, PROBE);
  }

  // Runs the conversion over the listed copies, one at a time. Answers { outcome, lost }, where lost is the number
  // of copies that can never be saved.
  async function convert(token, list, keys, keyVersion) {
    let entry = null;
    // What the opener found for the current copy: null when it did not run, else 'good', 'never' or 'broken'.
    let found = null;
    let status = null;
    let refused = false;
    // The conversion's opener. A null answer from unseal is either a copy for another key or crypto that does not
    // work.
    const openCopy = async (sealed, boxKey) => {
      try {
        const plaintext = await unseal(sealed, boxKey);
        if (!(plaintext instanceof Uint8Array)) {
          found = await opensOwnBox(boxKey) ? 'never' : 'broken';
        } else if (plaintext.length <= MAX_BODY_BYTES && isStrictServerBody(plaintext)) {
          found = 'good';
          return plaintext;
        } else {
          plaintext.fill(0);
          found = 'never';
        }
      } catch {
        found = 'broken';
      }
      return null;
    };
    const send = createUpload(token, (code) => { status = code; });
    const conversion = createConversion({
      dek: keys.dek,
      unseal: openCopy,
      upload: async (...args) => {
        const answer = await send(...args);
        refused = answer === 'REFUSED';
        return answer;
      },
      fetch: async () => ({ status: 200, body: [entry] }),
    });

    let lost = 0;
    for (const listed of list) {
      if (!isClientId(field(listed, 'id'))) {
        lost += 1;
        continue;
      }
      entry = listed;
      found = null;
      status = null;
      refused = false;
      const result = await conversion.run(token, keys.boxKey, keyVersion, SILENT);
      if (result.converted === 1) continue;
      // A skip with no call to the opener is a malformed entry.
      const never = result.skipped === 1
        ? found === null || found === 'never'
        : refused && REFUSED_FOR_GOOD.includes(status);
      if (!never) return answered(UNSAVED);
      lost += 1;
    }
    return answered('ok', lost);
  }

  // Ends the session made here, never the one the page holds. Signing out is best effort.
  async function endExtra(extraToken, token) {
    if (extraToken === null || extraToken === token) return;
    try {
      await logout(extraToken);
    } catch {
      // The step goes on without it.
    }
  }

  async function run({ token, username, verifier, kek, keyVersion }) {
    let extraToken = null;
    let keys = null;
    try {
      const listed = await fetchList(token);
      const status = field(listed, 'status');
      if (status === 401 || status === 403) return answered('signed_out');
      const list = field(listed, 'body');
      if (status !== 200 || !Array.isArray(list)) return answered(UNSAVED);
      if (list.length === 0) return answered('ok');

      const answer = await login(username, encodeBase64Padded(verifier));
      const read = readLoginAnswer(answer);
      extraToken = read.token;
      const stop = loginStop(answer, read, keyVersion);
      if (stop !== null) return answered(stop);

      keys = unwrapKeys(kek, read.wrappedDek, read.wrappedBox);
      if (keys === null) return answered(UNSAVED);
      // The uploads take the page's own token, so the extra session ends before them.
      const done = extraToken;
      extraToken = null;
      await endExtra(done, token);
      return await convert(token, list, keys, keyVersion);
    } catch {
      return answered(UNSAVED);
    } finally {
      if (keys !== null) {
        wipe(keys.dek);
        wipe(keys.boxKey);
      }
      await endExtra(extraToken, token);
    }
  }

  return { run };
}
