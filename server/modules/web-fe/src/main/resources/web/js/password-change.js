// The password change flow for the website. One run checks the token, the new password and the old key; reads the
// account's key settings from the salt call; derives the old and the new keys; makes a fresh data key and box key;
// wraps the old data key under the new one; sends the change; and after a 200 re-encrypts the account's rows. Every
// dependency is injected: net { salt(username), changePassword(token, members) } (password-change-net.js, which
// encodes the bytes itself), rows { preflight({token}) } (the row count, asked before the change) and { run(args) }
// (the row step), derive(password, salt, params), bootstrap(kek),
// randomBytes(size), checkPassword(text), wrapPrevious(newDek, oldDek, oldVersion), wipe(bytes). A run answers one
// outcome code and keeps no state between runs. No DOM, no network and no storage of its own.
import { field, isBytes, OUTPUT_BYTES, WRAPPED_BYTES, readSaltAnswer } from './login-steps.js';
import { passwordToBytes } from './signin-link.js';

const SALT_BYTES = 16;
const COMMITTED = 'committed';
const INVALID_OLD_VERIFIER = 'Invalid old verifier';
const RESET_PENDING = 'The account is waiting for a reset to be completed';
const HELD = 'A previous re-key is unfinished';
// The key settings for a new password. These are the registration values, copied so this file imports nothing
// from the registration flow.
const NEW_KDF = Object.freeze({ memoryKib: 65536, iterations: 3, parallelism: 1, outputLength: OUTPUT_BYTES });
// Every secret field a run may hold. Each one is zero-filled on every path, after its last use.
const SECRET_FIELDS = Object.freeze(['oldCopy', 'oldVerifier', 'newSalt', 'newVerifier', 'dek', 'boxPrivkey', 'prevWrapped']);

function isObject(value) {
  return value !== null && typeof value === 'object';
}

// A token is used only when it is a non-empty string. Anything else is the signed-out answer, with no call.
function hasToken(token) {
  return typeof token === 'string' && token !== '';
}

// The outcome of the change answer. A 200 is the committed answer: the row step runs next.
function changeOutcome(answer) {
  if (!isObject(answer)) return 'server_error';
  if (answer.code === 'network') return 'network';
  if (answer.code === 'signed_out') return 'signed_out';
  const message = isObject(answer.body) ? answer.body.message : undefined;
  if (answer.status === 200) return COMMITTED;
  if (answer.status === 401) return message === INVALID_OLD_VERIFIER ? 'wrong_password' : 'signed_out';
  if (answer.status === 409) {
    if (message === RESET_PENDING) return 'reset_pending';
    return message === HELD ? 'held' : 'refused';
  }
  if (answer.status === 423) return 'locked';
  if (answer.status === 429) return 'rate_limited';
  if (answer.status === 503) return 'unavailable';
  return 'server_error';
}

export function createPasswordChange(deps) {
  const { net, rows, derive, bootstrap, randomBytes, checkPassword, wrapPrevious, wipe } = deps;

  // Zero-fills one secret when it is bytes. Every secret the run holds goes through here.
  function zero(bytes) {
    if (bytes instanceof Uint8Array) wipe(bytes);
  }

  // The salt answer: { salt, kdf } or { code }. The salt call comes before any change request, so nothing was sent when
  // it fails: every failure of it is unreachable_before. A key settings version other than 1 is kdf_refused.
  async function readSalt(username) {
    let answer;
    try {
      answer = await net.salt(username);
    } catch {
      return { code: 'unreachable_before' };
    }
    if (field(answer, 'code') === 'network') return { code: 'unreachable_before' };
    if (field(answer, 'status') !== 200) return { code: 'unreachable_before' };
    const read = readSaltAnswer(answer);
    if (read.code === 'kdf_refused') return { code: 'kdf_refused' };
    return read.code === undefined ? read : { code: 'unreachable_before' };
  }

  // Derives the KEK and the verifier from one password. The password bytes are zero-filled as soon as derive answers.
  async function deriveKeys(text, salt, params) {
    let password = null;
    let out;
    try {
      password = passwordToBytes(text);
      out = await derive(password, salt, params);
    } catch {
      return null;
    } finally {
      zero(password);
    }
    const kek = field(out, 'kek');
    const verifier = field(out, 'verifier');
    if (isBytes(kek, OUTPUT_BYTES) && isBytes(verifier, OUTPUT_BYTES)) return { kek, verifier };
    zero(kek);
    zero(verifier);
    return null;
  }

  // Runs the key bootstrap on the new KEK, then zero-fills that KEK on every path. Answers the five values or null.
  async function bootstrapFor(kek, state) {
    let made;
    try {
      made = await bootstrap(kek);
    } catch {
      return null;
    } finally {
      zero(kek);
    }
    state.dek = field(made, 'dek');
    state.boxPrivkey = field(made, 'boxPrivkey');
    const boot = {
      dek: state.dek,
      boxPrivkey: state.boxPrivkey,
      boxPubkey: field(made, 'boxPubkey'),
      wrappedDek: field(made, 'wrappedDek'),
      wrappedBoxPrivkey: field(made, 'wrappedBoxPrivkey'),
    };
    const ok = isBytes(boot.dek, OUTPUT_BYTES) && isBytes(boot.boxPrivkey, OUTPUT_BYTES)
      && isBytes(boot.boxPubkey, OUTPUT_BYTES) && isBytes(boot.wrappedDek, WRAPPED_BYTES)
      && isBytes(boot.wrappedBoxPrivkey, WRAPPED_BYTES);
    return ok ? boot : null;
  }

  // The row step after a committed change: re-encrypts the account's rows from the old key to the new one.
  async function rowStep(input, oldCopy, newDek) {
    let result;
    try {
      result = await rows.run({
        token: input.token, oldDek: oldCopy, newDek, oldVersion: input.oldVersion, newVersion: input.oldVersion + 1, wipe,
      });
    } catch {
      return 'changed_rows_pending';
    }
    const clean = isObject(result) && result.failed === 0 && result.listFailed !== true && result.signedOut !== true;
    return clean ? 'changed' : 'changed_rows_pending';
  }

  // The row ceiling, asked before the change request. Nothing is sent when the account has too many rows, so the
  // change is never committed for a reason the rows cannot finish. A thrown preflight is unavailable, with no call.
  async function preflightRows(token) {
    let answer;
    try {
      answer = await rows.preflight({ token });
    } catch {
      return 'unavailable';
    }
    const status = field(answer, 'status');
    if (status === 'ok') return 'ok';
    if (status === 'too_many') return 'too_many_rows';
    if (status === 'signed_out') return 'signed_out';
    return 'unavailable';
  }

  async function flow(input, state) {
    const { token, username, oldText, newText, oldVersion } = input;
    if (!hasToken(token)) return 'signed_out';
    if (checkPassword(newText).ok !== true) return 'too_short';
    if (!isBytes(input.oldDek, OUTPUT_BYTES) || !Number.isInteger(oldVersion) || oldVersion < 1) return 'signed_out';
    state.oldCopy = new Uint8Array(input.oldDek);

    const salt = await readSalt(username);
    if (salt.code !== undefined) return salt.code;

    const old = await deriveKeys(oldText, salt.salt, salt.kdf);
    if (old === null) return 'derive_refused';
    state.oldVerifier = old.verifier;
    zero(old.kek);

    let newSalt;
    try {
      newSalt = randomBytes(SALT_BYTES);
    } catch {
      return 'keys_failed';
    }
    state.newSalt = newSalt;
    if (!isBytes(newSalt, SALT_BYTES)) return 'keys_failed';

    const fresh = await deriveKeys(newText, newSalt, NEW_KDF);
    if (fresh === null) return 'derive_refused';
    state.newVerifier = fresh.verifier;

    const boot = await bootstrapFor(fresh.kek, state);
    if (boot === null) return 'keys_failed';

    let prev;
    try {
      prev = await wrapPrevious(boot.dek, state.oldCopy, oldVersion);
    } catch {
      return 'keys_failed';
    }
    state.prevWrapped = prev;
    if (!isBytes(prev, WRAPPED_BYTES)) return 'keys_failed';

    const pre = await preflightRows(token);
    if (pre !== 'ok') return pre;

    const members = {
      oldAuthVerifier: state.oldVerifier,
      newSalt,
      newKdfParams: { memoryKib: NEW_KDF.memoryKib, iterations: NEW_KDF.iterations, parallelism: NEW_KDF.parallelism },
      newAuthVerifier: state.newVerifier,
      newWrappedDek: boot.wrappedDek,
      newWrappedBoxPrivkey: boot.wrappedBoxPrivkey,
      newBoxPubkey: boot.boxPubkey,
      newKeyVersion: oldVersion + 1,
      prevWrappedDek: prev,
    };
    let answer;
    try {
      answer = await net.changePassword(token, members);
    } catch {
      answer = { status: 0, code: 'network' };
    }
    const outcome = changeOutcome(answer);
    if (outcome !== COMMITTED) return outcome;
    return rowStep(input, state.oldCopy, boot.dek);
  }

  // One run. Every secret it makes or copies is zero-filled on every path, after the last step that uses it.
  async function run(input) {
    const state = {};
    try {
      return await flow(input, state);
    } finally {
      for (const name of SECRET_FIELDS) zero(state[name]);
    }
  }

  return { run };
}
