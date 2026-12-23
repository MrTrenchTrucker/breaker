// Website session: signs a person in to the website itself (not the app hand-off of signin.js) and holds the
// session token and the data key in memory for the pages that list and decrypt transcriptions. Every network
// and crypto step is injected; the checks and the stored-key unwrap come from login-steps.js. A copy of the
// session is handed to an injected store only when the person ticked the keep box; see session-keep.js.
import {
  field, isBytes, readLoginAnswer, readSaltAnswer, sameBytes, unwrapKeys, OUTPUT_BYTES, WRAPPED_BYTES,
} from './login-steps.js';
import { cleanUsername, decodeBase64Padded, encodeBase64Padded, passwordToBytes, wipeBytes } from './signin-link.js';
import { createKeep, infoOf, validSession } from './session-keep.js';

// One plain sentence per result code.
export const MESSAGES = Object.freeze({
  bad_credentials: 'The username or the password is not right.',
  locked: 'The account is locked after too many wrong tries, so try again later.',
  bad_salt: 'The account salt could not be read.',
  kdf_refused: 'The account key settings are outside the allowed range.',
  derive_refused: 'The password could not be checked.',
  keys_refused: 'The account keys could not be opened.',
  upload_refused: 'The account keys could not be stored, so sign-in stopped.',
  box_key_mismatch: 'The stored account key does not match, so sign-in stopped.',
  rekey_pending: 'A password change on this account is not finished, so sign-in stopped. Nothing is lost. Ask the owner of the server.',
  rekey_unfinished: 'Not all older transcriptions could be moved to the new password. Nothing is lost. Sign in again to go on.',
  busy: 'A sign-in is already running.',
  network: 'The connection failed, so try again later.',
});

class Stop {
  constructor(code) { this.code = code; }
}
function stop(code) { throw new Stop(code); }
function failure(code) { return { ok: false, code, message: MESSAGES[code] }; }

function keep(run, value) {
  if (value instanceof Uint8Array) run.secrets.push(value);
  return value;
}

// deps: getSalt, derive, login, logout, boxPublicKey, bootstrap, postKeys, convert. convert(token, keys) runs the
// pending-sealed conversion and answers its results; a throw there never stops the sign-in. Optional: rekey (the
// re-seal of password-change-wrap.js; without it a held previous key stops the sign-in), store (available, persist,
// restore, wipe), probe(token) for the restore check and wantKeep() for the keep box. Without them nothing is stored.
export function createWebSession(deps) {
  let session = null;
  let keepWrite = Promise.resolve(false);
  let gen = 0;
  let running = null;
  const keeper = createKeep(deps, {
    busy: () => running !== null,
    current: () => session,
    stamp: () => gen,
    install: (made) => { session = made; },
  });

  function checkOpen(run) {
    if (run.gen !== gen) stop(run.hidden === true ? 'rekey_unfinished' : 'network');
  }

  function logoutQuietly(token) {
    try {
      Promise.resolve(deps.logout(token)).catch(() => {});
    } catch {
      // Best effort: a failed logout never changes the result.
    }
  }

  async function stretch(run, username, typedText) {
    const salted = readSaltAnswer(await deps.getSalt(username));
    checkOpen(run);
    if (salted.code !== undefined) stop(salted.code);
    const password = keep(run, passwordToBytes(typedText));
    const out = await deps.derive(password, salted.salt, salted.kdf);
    const kek = keep(run, field(out, 'kek'));
    const verifier = keep(run, field(out, 'verifier'));
    checkOpen(run);
    if (!isBytes(kek, OUTPUT_BYTES) || !isBytes(verifier, OUTPUT_BYTES)) stop('derive_refused');
    return { kek, verifier };
  }

  async function bootstrapKeys(run, kek) {
    let made;
    try {
      made = await deps.bootstrap(kek);
    } catch {
      return stop('keys_refused');
    }
    checkOpen(run);
    const dek = keep(run, field(made, 'dek'));
    const boxKey = keep(run, field(made, 'boxPrivkey'));
    const boxPub = keep(run, field(made, 'boxPubkey'));
    const wrappedDek = field(made, 'wrappedDek');
    const wrappedBox = field(made, 'wrappedBoxPrivkey');
    if (!isBytes(dek, OUTPUT_BYTES) || !isBytes(boxKey, OUTPUT_BYTES) || !isBytes(boxPub, OUTPUT_BYTES)
      || !isBytes(wrappedDek, WRAPPED_BYTES) || !isBytes(wrappedBox, WRAPPED_BYTES)) stop('keys_refused');
    const uploaded = await deps.postKeys(run.token, { wrappedDek, wrappedBoxPrivkey: wrappedBox, boxPubkey: boxPub });
    checkOpen(run);
    const keyVersion = field(uploaded, 'keyVersion');
    if (field(uploaded, 'ok') !== true || !Number.isInteger(keyVersion) || keyVersion < 1) stop('upload_refused');
    return { dek, boxKey, boxPubText: encodeBase64Padded(boxPub), keyVersion };
  }

  async function checkBoxKey(run, boxKey, boxPubText) {
    const boxPub = keep(run, decodeBase64Padded(boxPubText, 32));
    if (boxPub === null) stop('keys_refused');
    const computed = keep(run, await deps.boxPublicKey(boxKey));
    checkOpen(run);
    if (!isBytes(computed, 32)) stop('keys_refused');
    if (!sameBytes(boxPub, computed)) stop('box_key_mismatch');
  }

  async function convertPending(run, keys) {
    try {
      const counts = await deps.convert(run.token, keys);
      return {
        converted: field(counts, 'converted') || 0, skipped: field(counts, 'skipped') || 0, failed: field(counts, 'failed') || 0,
      };
    } catch {
      return { converted: 0, skipped: 0, failed: 1 };
    }
  }

  // Re-seals the rows a password change left behind. Anything but a finished step stops the sign-in.
  async function renewRows(run, keys, wrapped, watch) {
    const told = (name) => (...values) => { if (run.gen === gen) watch?.[name]?.(...values); };
    let done;
    run.renewing = true;
    try {
      done = await deps.rekey({
        token: run.token, dek: keys.dek, keyVersion: keys.keyVersion, wrapped,
        stopped: () => run.gen !== gen, onProgress: told('onProgress'), onWait: told('onWait'),
      });
    } catch {
      done = null;
    } finally {
      run.renewing = false;
    }
    checkOpen(run);
    if (field(done, 'outcome') !== 'ok') stop('rekey_unfinished');
    return { unreadable: field(done, 'unreadable') || 0, refused: field(done, 'keyLost') === true ? null : field(done, 'refused') || [] };
  }

  async function flow(run, username, typedText, watch) {
    const { kek, verifier } = await stretch(run, username, typedText);
    const read = readLoginAnswer(await deps.login(username, encodeBase64Padded(verifier)));
    if (read.token !== null) run.token = read.token;
    checkOpen(run);
    if (read.code !== null) stop(read.code);
    if (read.rekeyPending && (read.keyless || deps.rekey === undefined)) stop('rekey_pending');
    let keys;
    if (read.keyless) {
      keys = await bootstrapKeys(run, kek);
    } else {
      keep(run, read.wrappedDek);
      keep(run, read.wrappedBox);
      const opened = unwrapKeys(kek, read.wrappedDek, read.wrappedBox);
      if (opened === null) stop('keys_refused');
      keys = { dek: keep(run, opened.dek), boxKey: keep(run, opened.boxKey), boxPubText: read.boxPubText, keyVersion: read.keyVersion };
    }
    await checkBoxKey(run, keys.boxKey, keys.boxPubText);
    const older = read.rekeyPending
      ? await renewRows(run, keys, read.prevWrappedDek, watch) : { unreadable: 0, refused: [] };
    const conversion = await convertPending(run, keys);
    checkOpen(run);
    return {
      token: run.token,
      dek: new Uint8Array(keys.dek),
      keyVersion: keys.keyVersion,
      role: read.role,
      username,
      resetAt: read.resetAt,
      rekeyedAt: read.rekeyedAt,
      conversion,
      ...older,
    };
  }

  // Signs in, replacing any earlier session (which is logged out first). Answers { ok, info } or a failure.
  // watch, when given, has onProgress(done, total) and onWait(waiting) for the re-seal.
  async function signIn(username, typedText, watch) {
    if (running !== null) return failure('busy');
    end();
    const run = { gen, secrets: [], token: null };
    running = run;
    try {
      const made = await flow(run, cleanUsername(String(username)), typedText, watch);
      session = made;
      run.token = null;
      await keeper.persist(made);
      return { ok: true, info: infoOf(made) };
    } catch (error) {
      if (run.token !== null) logoutQuietly(run.token);
      return failure(error instanceof Stop ? error.code : 'network');
    } finally {
      for (const bytes of run.secrets) wipeBytes(bytes);
      if (running === run) running = null;
    }
  }

  // Ends the session: the server session is logged out (fire and forget), the data key is zero-filled and the
  // stored record is wiped. Also stops a sign-in in flight. Safe to call at any time and more than once.
  function end() {
    endSession();
    keeper.wipe();
  }

  // The memory half of end(): stops a sign-in in flight, logs the session out and zero-fills its data key. The
  // stored record is left alone.
  function endSession() {
    gen += 1;
    if (running !== null) {
      for (const bytes of running.secrets) wipeBytes(bytes);
      if (running.token !== null) logoutQuietly(running.token);
      running.token = null;
    }
    if (session === null) return;
    const ended = session;
    session = null;
    wipeBytes(ended.dek);
    logoutQuietly(ended.token);
  }

  // Drops the session without a logout call, for a 401 the server gave: the token is dead there. The stored
  // record is wiped only when it holds that token, or at once when no session is held. A kept sign-in that another
  // tab stored is left in place. A restore in flight answers none.
  function drop() {
    gen += 1;
    const refused = session === null ? null : session.token;
    if (session !== null) {
      wipeBytes(session.dek);
      session = null;
    }
    if (refused === null) keeper.wipe();
    else keeper.wipe(refused);
  }

  // For pagehide. A signed-out page does nothing. A kept session drops its memory copy only: no logout and no
  // wipe, so a reload restores it. An unkept session ends in memory as end() does, but the stored record is left
  // alone, because it may belong to another tab. A re-seal in flight stops as unfinished.
  function suspend() {
    if (running !== null && running.renewing === true && running.gen === gen) {
      running.hidden = true;
      endSession();
      return;
    }
    if (session === null) return;
    if (session.kept === true) {
      wipeBytes(session.dek);
      session = null;
      return;
    }
    endSession();
  }

  // Takes a session the registration flow made. Every member is checked first: a bad one answers false, leaves the
  // current session as it is, and wipes the caller's data key copy. A good one replaces the current session the way
  // signIn does, then wipes the caller's copy.
  function adopt(made) {
    const dek = field(made, 'dek');
    if (!validSession(made)) {
      if (dek instanceof Uint8Array) wipeBytes(dek);
      return false;
    }
    end();
    session = {
      token: field(made, 'token'),
      dek: new Uint8Array(dek),
      keyVersion: field(made, 'keyVersion'),
      role: field(made, 'role'),
      username: field(made, 'username'),
      resetAt: null,
      rekeyedAt: null,
      conversion: { converted: 0, skipped: 0, failed: 0 },
      refused: [],
      kept: false,
    };
    wipeBytes(dek);
    keepWrite = keeper.persist(session);
    return true;
  }

  return {
    signIn,
    end,
    drop,
    adopt,
    keepSettled: () => keepWrite,
    suspend,
    restore: keeper.restore,
    kept: () => session !== null && session.kept === true,
    wipeOwed: keeper.wipeOwed,
    signedIn: () => session !== null,
    getToken: () => (session === null ? null : session.token),
    dek: () => (session === null ? null : session.dek),
    keyVersion: () => (session === null ? null : session.keyVersion),
    isAdmin: () => session !== null && session.role === 'admin',
    username: () => (session === null ? null : session.username),
    // Ids of refused rows, null when the previous key did not open, undefined when this session does not know.
    refusedRows: () => (session?.refused === null ? null : session?.refused?.map((row) => row.id)),
  };
}
