// Sign-in page logic: from the sign-in link to the return link. The salt, the derivation, the login, the
// box public key, the seal, the handoff start and the pending-sealed conversion are injected; the two key
// unwraps use the real aesgcm.js through login-steps.js. Keys live only in local variables and zero-filled arrays.
import {
  field, isBytes, readLoginAnswer, readSaltAnswer, sameBytes, unwrapKeys as openStoredKeys, OUTPUT_BYTES, WRAPPED_BYTES,
} from './login-steps.js';
import {
  parseFragment, passwordToBytes, decodeBase64Padded, encodeBase64Padded, isCode, wipeBytes, cleanUsername,
} from './signin-link.js';

// One plain sentence per result code. Every result code has one plain sentence, and a locked answer always uses MESSAGES.locked.
export const MESSAGES = Object.freeze({
  bad_link: 'This sign-in link is not valid, so start the sign-in again from the app.',
  bad_credentials: 'The username or the password is not right.',
  locked: 'The account is locked after too many wrong tries, so try again later.',
  bad_salt: 'The account salt could not be read, so nothing was sent.',
  kdf_refused: 'The account key settings are outside the allowed range, so nothing was sent.',
  derive_refused: 'The password could not be checked, so nothing was sent.',
  keys_refused: 'The account keys could not be opened, so nothing was sent.',
  upload_refused: 'The account keys could not be stored, so sign-in stopped and nothing was sent.',
  box_key_mismatch: 'The stored account key does not match, so sign-in stopped and nothing was sent.',
  seal_refused: 'The keys could not be sealed for the app, so nothing was sent.',
  bad_code: 'The sign-in code was not valid, so nothing was sent.',
  start_refused: 'The sign-in could not be started, so nothing was sent.',
  network: 'The connection failed, so try again later.',
  unexpected: 'Sign-in could not finish. Try again.',
});

// The one summary sentence the hand-off adds after a conversion; the flow reads only the counts.
export function conversionSummaryText({ converted, skipped, failed }) {
  return 'Pending transcriptions: ' + converted + ' converted, ' + skipped + ' skipped, ' + failed + ' failed.';
}

const PACKAGE_BYTES = 65;
const SEALED_BYTES = 113;

// A refusal carries its code and its message out of the flow. Any other thrown error is the unexpected result.
class Stop {
  constructor(code, message = MESSAGES[code]) { this.code = code; this.message = message; }
}
function stop(code, message) { throw new Stop(code, message); }
function failure(code, message = MESSAGES[code]) { return { ok: false, code, message }; }
// Any error that is not a Stop is a programming or runtime fault, so it gets the generic sentence.
function outcome(error) { return error instanceof Stop ? failure(error.code, error.message) : failure('unexpected'); }
// Only this turns a failed request into the network result: the page throws it when the request itself fails.
export function networkFailure() { return new Stop('network'); }

// Records a secret array in its run so the run's finally block zero-fills it. Anything else passes through.
function keep(cur, value) {
  if (value instanceof Uint8Array) cur.secrets.push(value);
  return value;
}

// The two stored keys, opened by login-steps.js and recorded in the run so its finally block zero-fills them.
function unwrapStored(cur, kek, wrappedDek, wrappedBox) {
  const opened = openStoredKeys(kek, wrappedDek, wrappedBox);
  if (opened === null) return stop('keys_refused');
  return { dek: keep(cur, opened.dek), boxKey: keep(cur, opened.boxKey) };
}

export function createSignin(deps) {
  let challenge = null;
  let appKey = null;
  let gen = 0;
  const active = new Set();

  // Called after every await: a wipeAll during the wait stops the run before anything else is called.
  function checkOpen(cur) {
    if (cur.gen !== gen) stop('unexpected');
  }

  // One logout per run, and only once a session token exists. Best effort: a throw or a rejection is ignored,
  // and the token leaves the run record as it is sent.
  async function logoutOnce(cur) {
    if (cur.token === null || cur.loggedOut) return;
    const token = cur.token;
    cur.token = null;
    cur.loggedOut = true;
    try {
      await deps.logout(token);
    } catch {
      // Ignored: a failed logout never changes the result.
    }
  }

  function readLink(hash) {
    const parsed = parseFragment(hash);
    deps.history.replaceState(null, '', deps.cleanUrl);
    wipeBytes(appKey);
    challenge = null;
    appKey = null;
    if (!parsed.ok) return failure('bad_link');
    challenge = parsed.challenge;
    appKey = parsed.appKey;
    return { ok: true };
  }

  async function readSalt(cur, username) {
    const answer = await deps.getSalt(username);
    checkOpen(cur);
    const read = readSaltAnswer(answer);
    if (read.code !== undefined) stop(read.code);
    return { salt: read.salt, kdf: read.kdf };
  }

  async function deriveKeys(cur, input, salt, kdf) {
    const password = keep(cur, passwordToBytes(input.typedText));
    const out = await deps.derive(password, salt, kdf);
    const kek = keep(cur, field(out, 'kek'));
    const verifier = keep(cur, field(out, 'verifier'));
    checkOpen(cur);
    if (!isBytes(kek, OUTPUT_BYTES) || !isBytes(verifier, OUTPUT_BYTES)) stop('derive_refused');
    return { kek, verifier };
  }

  async function login(cur, username, verifier) {
    const answer = await deps.login(username, encodeBase64Padded(verifier));
    checkOpen(cur);
    const session = readLoginAnswer(answer);
    if (session.token !== null) cur.token = session.token;
    if (session.code !== null) stop(session.code);
    if (session.keyless === true) {
      return { token: session.token, keyless: true, boxPubText: session.boxPubText, keyVersion: session.keyVersion };
    }
    return {
      token: session.token,
      keyless: false,
      wrappedDek: keep(cur, session.wrappedDek),
      wrappedBox: keep(cur, session.wrappedBox),
      boxPubText: session.boxPubText,
      keyVersion: session.keyVersion,
    };
  }

  // The stored path: open the two wrapped keys, and carry the stored box public text to the check.
  async function storedKeys(cur, kek, session) {
    const { dek, boxKey } = unwrapStored(cur, kek, session.wrappedDek, session.wrappedBox);
    return { dek, boxKey, boxPubText: session.boxPubText, keyVersion: session.keyVersion };
  }

  // The keyless path: the injected bootstrap makes a new data key and box key pair under the KEK, the
  // three members are uploaded, and the flow continues with the NEW keys. A throw, a bad shape or a
  // refused upload stops here, so nothing is sealed and nothing is started.
  async function bootstrapKeys(cur, kek) {
    let made;
    try {
      made = await deps.bootstrap(kek);
    } catch {
      return stop('keys_refused');
    }
    checkOpen(cur);
    const answer = made === null || typeof made !== 'object' ? {} : made;
    const dek = keep(cur, field(answer, 'dek'));
    const boxKey = keep(cur, field(answer, 'boxPrivkey'));
    const boxPub = keep(cur, field(answer, 'boxPubkey'));
    const { wrappedDek, wrappedBoxPrivkey: wrappedBox } = answer;
    if (!isBytes(dek, OUTPUT_BYTES) || !isBytes(boxKey, OUTPUT_BYTES) || !isBytes(boxPub, OUTPUT_BYTES)
      || !isBytes(wrappedDek, WRAPPED_BYTES) || !isBytes(wrappedBox, WRAPPED_BYTES)) stop('keys_refused');
    const uploaded = await deps.postKeys(cur.token, {
      wrappedDek,
      wrappedBoxPrivkey: wrappedBox,
      boxPubkey: boxPub,
    });
    checkOpen(cur);
    if (field(uploaded, 'ok') !== true) stop('upload_refused');
    return { dek, boxKey, boxPubText: encodeBase64Padded(boxPub), keyVersion: field(uploaded, 'keyVersion') };
  }

  async function checkBoxKey(cur, boxKey, boxPubText) {
    const boxPub = keep(cur, decodeBase64Padded(boxPubText, 32));
    if (boxPub === null) stop('keys_refused');
    const computed = keep(cur, await deps.boxPublicKey(boxKey));
    checkOpen(cur);
    if (!isBytes(computed, 32)) stop('keys_refused');
    if (!sameBytes(boxPub, computed)) stop('box_key_mismatch');
  }

  async function sealPackage(cur, dek, boxKey) {
    const pkg = keep(cur, new Uint8Array(PACKAGE_BYTES));
    pkg[0] = 1;
    pkg.set(dek, 1);
    pkg.set(boxKey, 33);
    const sealed = await deps.seal(pkg, cur.appCopy);
    checkOpen(cur);
    if (!isBytes(sealed, SEALED_BYTES)) stop('seal_refused');
    return encodeBase64Padded(sealed);
  }

  async function startHandoff(cur, token, sealedBase64) {
    const answer = await deps.startHandoff(cur.challenge, sealedBase64, token);
    checkOpen(cur);
    if (field(answer, 'status') !== 201) stop('start_refused');
    const code = field(field(answer, 'body'), 'code');
    if (!isCode(code)) stop('bad_code');
    return code;
  }

  // The pending-sealed conversion runs between the tamper check and the seal; it never blocks and never
  // alters the hand-off. A throw is one counted failure; a 401/403 counts like any other, never a sign-out.
  async function convertPending(cur, keys) {
    let outcome;
    try {
      outcome = await deps.convert(cur, keys);
    } catch {
      outcome = { status: 'list_failed', converted: 0, skipped: 0, failed: 1 };
    }
    const counts = field(outcome, 'status') === 'signed_out' ? { converted: 0, skipped: 0, failed: 1 } : outcome;
    return conversionSummaryText({
      converted: field(counts, 'converted') || 0, skipped: field(counts, 'skipped') || 0, failed: field(counts, 'failed') || 0,
    });
  }

  async function flow(cur, input) {
    const username = cleanUsername(input.username);
    const { salt, kdf } = await readSalt(cur, username);
    const { kek, verifier } = await deriveKeys(cur, input, salt, kdf);
    const session = await login(cur, username, verifier);
    const keys = session.keyless === true ? await bootstrapKeys(cur, kek) : await storedKeys(cur, kek, session);
    await checkBoxKey(cur, keys.boxKey, keys.boxPubText);
    keys.summary = await convertPending(cur, keys);
    const sealed = await sealPackage(cur, keys.dek, keys.boxKey);
    const code = await startHandoff(cur, session.token, sealed);
    await logoutOnce(cur);
    checkOpen(cur);
    const url = 'breaker://handoff?code=' + code;
    const open = () => deps.location.replace(url);
    if (typeof deps.confirmHandoff !== 'function') {
      open();
    } else {
      // The confirmation receives the open function and the trimmed name. A throw opens the hand-off at once.
      try {
        deps.confirmHandoff({ open, username });
      } catch {
        open();
      }
    }
    return { ok: true, summary: keys.summary };
  }

  async function run(input) {
    if (challenge === null) return failure('bad_link');
    const cur = { gen, challenge, appCopy: null, secrets: [], token: null, loggedOut: false };
    active.add(cur);
    try {
      cur.appCopy = keep(cur, new Uint8Array(appKey));
      return await flow(cur, input);
    } catch (error) {
      return outcome(error);
    } finally {
      for (const bytes of cur.secrets) wipeBytes(bytes);
      logoutOnce(cur);
      active.delete(cur);
    }
  }

  // For the page-hide hook: zero every secret of every run in flight and the stored app key.
  function wipeAll() {
    gen += 1;
    for (const cur of active) {
      for (const bytes of cur.secrets) wipeBytes(bytes);
    }
    wipeBytes(appKey);
    challenge = null;
    appKey = null;
  }

  // On page hide: every run in flight that holds a session token gets a keepalive logout. The guard of logoutOnce
  // is set here too, so a later normal logout sends nothing. A run with no token sends nothing.
  function pagehideLogout() {
    if (typeof deps.logoutKeepalive !== 'function') return;
    for (const cur of active) {
      if (cur.token === null || cur.loggedOut) continue;
      const token = cur.token;
      cur.token = null;
      cur.loggedOut = true;
      try {
        Promise.resolve(deps.logoutKeepalive(token)).catch(() => {});
      } catch {
        // Ignored: a failed logout never changes the result.
      }
    }
  }

  return { readLink, run, wipeAll, pagehideLogout };
}
