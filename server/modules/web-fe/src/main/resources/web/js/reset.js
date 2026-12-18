// Complete-reset flow: the password policy, a confirm match, the cheap shape checks, a fresh sixteen
// byte salt from an injected random source, the existing sign-in stretch, the complete-reset call, then
// the token and keys taken exactly as register.js takes them after a login — the account a reset
// completed is keyless, so the same first-login bootstrap wiring runs (deps.bootstrap and deps.postKeys,
// the one implementations, never rewritten here). Every dependency is injected: random(size),
// derive(passwordBytes, salt, params), completeReset(members), bootstrap(kek), postKeys(token, members).
// No DOM, no network of its own, no storage. Secret arrays are zero-filled on every path.
import { cleanUsername, passwordToBytes, wipeBytes } from './signin-link.js';
import { checkPassword, MESSAGES as POLICY_MESSAGES } from './register-policy.js';

// The cost the Android app uses and the floor signin-kdf.js accepts, so a reset derives at the
// same strength as a sign-in and as a registration.
export const DEFAULT_KDF_PARAMS = Object.freeze({ memoryKib: 65536, iterations: 3, parallelism: 1 });

// The contract's own username pattern, repeated here so a bad name is refused before the stretch runs.
const USERNAME_RE = /^[A-Za-z0-9._-]{1,64}$/;

// One plain sentence per result. A refusal carries its code and its message out of the flow. The
// refused sentence is the server's own fixed text and never holds a password or code character.
export const MESSAGES = Object.freeze({
  password_too_short: POLICY_MESSAGES.too_short,
  password_mismatch: 'The two passwords are not the same, so nothing was sent.',
  bad_username: 'That username is not allowed, so nothing was sent.',
  bad_code: 'That reset code is not a code this server accepts, so nothing was sent.',
  refused: 'Invalid username or reset code',
  random_refused: 'A random value could not be drawn, so nothing was sent.',
  derive_refused: 'The password could not be checked, so nothing was sent.',
  keys_refused: 'The account keys could not be made, so nothing was stored.',
  upload_refused: 'The account keys could not be stored, so sign-in stopped and nothing was sent.',
  network: 'The connection failed, so try again later.',
  unknown: 'The server answered in a way this page does not understand.',
});

const SALT_BYTES = 16;
const OUTPUT_BYTES = 32;
const PUBKEY_BYTES = 32;
const WRAPPED_BYTES = 60;
const KDF_VERSION = 1;

function failure(code, message = MESSAGES[code]) {
  return { ok: false, code, message };
}

function isBytes(value, length) {
  return value instanceof Uint8Array && value.length === length;
}

function isObject(value) {
  return value !== null && typeof value === 'object';
}

function field(source, name) {
  return isObject(source) ? source[name] : undefined;
}

const missing = (value) => value === null || value === undefined;

// Draws one salt and copies it, so a source that keeps and mutates its buffer cannot change the
// bytes that were reset.
function drawSalt(random) {
  if (typeof random !== 'function') throw new Error('no random source');
  const raw = random(SALT_BYTES);
  if (!(raw instanceof Uint8Array) || raw.length !== SALT_BYTES) throw new Error('bad salt length');
  return new Uint8Array(raw);
}

// Reads the complete-reset answer. The net layer answers a refusal with ok:false before here, so only
// the 200 reaches this reader: a 200 with a session token is the only answer that lets the flow
// continue. The account a reset completed is keyless, so both wrapped keys missing together is the
// account that gets bootstrapped, exactly one missing is an inconsistent account that is refused, and
// any other answer is an account that already has its keys.
function readSession(answer) {
  const status = field(answer, 'status');
  const body = field(answer, 'body');
  if (status !== 200 || !isObject(body) || typeof body.token !== 'string' || body.token === '') {
    return { code: 'network' };
  }
  const dekMissing = missing(field(body, 'wrapped_dek'));
  const boxMissing = missing(field(body, 'wrapped_box_privkey'));
  const role = field(body, 'role');
  if (dekMissing && boxMissing) return { token: body.token, keyless: true, role };
  if (dekMissing || boxMissing) return { code: 'keys_refused' };
  return { token: body.token, keyless: false, role };
}

export function createReset(deps) {
  // The bootstrap members are the three byte arrays signin.js hands to its postKeys; the net module
  // encodes them for the wire. This is the same first-login bootstrap register.js runs after a login,
  // not a second bootstrap.
  async function bootstrapKeys(kek, token, secrets) {
    let made;
    try {
      made = await deps.bootstrap(kek);
    } catch {
      return failure('keys_refused');
    }
    const dek = field(made, 'dek');
    const boxPrivkey = field(made, 'boxPrivkey');
    // Track both secrets the moment bootstrap answers, so the finally block in run() zeroes them on
    // every later path: a refused shape, a refused upload, a throw or an early return.
    if (dek instanceof Uint8Array) secrets.push(dek);
    if (boxPrivkey instanceof Uint8Array) secrets.push(boxPrivkey);
    const boxPubkey = field(made, 'boxPubkey');
    const wrappedDek = field(made, 'wrappedDek');
    const wrappedBox = field(made, 'wrappedBoxPrivkey');
    if (!isBytes(dek, OUTPUT_BYTES) || !isBytes(boxPrivkey, OUTPUT_BYTES) || !isBytes(boxPubkey, PUBKEY_BYTES)
      || !isBytes(wrappedDek, WRAPPED_BYTES) || !isBytes(wrappedBox, WRAPPED_BYTES)) return failure('keys_refused');

    let uploaded;
    try {
      uploaded = await deps.postKeys(token, {
        wrappedDek,
        wrappedBoxPrivkey: wrappedBox,
        boxPubkey: boxPubkey,
      });
    } catch {
      return failure('upload_refused');
    }
    if (!isObject(uploaded) || uploaded.ok !== true) return failure('upload_refused');
    return { ok: true, keyVersion: field(uploaded, 'keyVersion') };
  }

  async function flow(input, secrets) {
    const typedText = field(input, 'newPassword');
    if (!checkPassword(typedText).ok) return failure('password_too_short');

    // The confirm check is client-only: the route has no such field, so the two typed passwords must
    // be the same text before anything is sent. Nothing is trimmed and no case is folded.
    if (field(input, 'confirmPassword') !== typedText) return failure('password_mismatch');

    // The cheap shapes before the expensive one. The server is the authority, but a name or a code it
    // would refuse costs a 64 MiB stretch first, so the flow refuses here with one fixed sentence each
    // and sends nothing.
    const typedName = cleanUsername(field(input, 'username'));
    if (typeof typedName !== 'string' || !USERNAME_RE.test(typedName)) return failure('bad_username');
    const typedCode = field(input, 'resetCode');
    if (typeof typedCode !== 'string' || typedCode === '') return failure('bad_code');

    const keep = (value) => {
      if (value instanceof Uint8Array) secrets.push(value);
      return value;
    };

    let salt;
    try {
      salt = keep(drawSalt(deps.random));
    } catch {
      return failure('random_refused');
    }

    const password = keep(passwordToBytes(typedText));
    let out;
    try {
      out = await deps.derive(password, salt, { ...DEFAULT_KDF_PARAMS, outputLength: OUTPUT_BYTES });
    } catch {
      return failure('derive_refused');
    }
    const kek = field(out, 'kek');
    const verifier = field(out, 'verifier');
    // Track before validating: a valid kek must be wiped even when its partner is malformed,
    // otherwise this refusal path leaks it.
    keep(kek);
    keep(verifier);
    if (!isBytes(kek, OUTPUT_BYTES) || !isBytes(verifier, OUTPUT_BYTES)) return failure('derive_refused');

    let answer;
    try {
      answer = await deps.completeReset({
        username: typedName,
        resetCode: typedCode,
        salt,
        kdfParams: {
          memory_kib: DEFAULT_KDF_PARAMS.memoryKib,
          iterations: DEFAULT_KDF_PARAMS.iterations,
          parallelism: DEFAULT_KDF_PARAMS.parallelism,
        },
        kdfVersion: KDF_VERSION,
        verifier,
      });
    } catch {
      return failure('network');
    }
    if (!isObject(answer) || answer.ok !== true) {
      const code = field(answer, 'code');
      const message = field(answer, 'message');
      return failure(typeof code === 'string' ? code : 'refused',
        typeof message === 'string' ? message : MESSAGES[code] || MESSAGES.refused);
    }

    const read = readSession(answer);
    if (read.code !== undefined) return failure(read.code);

    // The token and keys are taken exactly as register.js takes them after a login.
    // A completed reset leaves the account keyless, so the first-login bootstrap runs; an account
    // that somehow answers with both keys is left alone, and exactly one missing key never reaches here.
    if (!read.keyless) {
      return { ok: true, username: typedName, role: read.role };
    }
    const bootstrapped = await bootstrapKeys(kek, read.token, secrets);
    if (!bootstrapped.ok) return bootstrapped;
    return {
      ok: true,
      username: typedName,
      role: read.role,
      keyVersion: bootstrapped.keyVersion,
    };
  }

  async function run(input) {
    const secrets = [];
    try {
      return await flow(input, secrets);
    } catch {
      return failure('network');
    } finally {
      for (const bytes of secrets) wipeBytes(bytes);
    }
  }

  return { run };
}