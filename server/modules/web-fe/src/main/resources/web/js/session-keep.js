// Keeping the website session across a reload: hands a copy of the session to the injected store when the
// person ticked the keep box, reads the record back, probes its token with the server and wipes it. Every
// capability comes through deps (store, probe, wantKeep) and every store call is guarded, so a store that throws
// or rejects answers false. Nothing here names browser storage; the store decides where a record lives.
import { field, isBytes } from './login-steps.js';
import { wipeBytes } from './signin-link.js';

const DEK_BYTES = 32;
const NONE = () => ({ ok: false, code: 'none' });

// True when a made session has a token, a data key copy of the right size, a key version of at least one, a role
// and a username.
export function validSession(made) {
  const token = field(made, 'token');
  const keyVersion = field(made, 'keyVersion');
  return typeof token === 'string' && token !== ''
    && isBytes(field(made, 'dek'), DEK_BYTES)
    && Number.isInteger(keyVersion) && keyVersion >= 1
    && typeof field(made, 'role') === 'string' && typeof field(made, 'username') === 'string';
}

// The details a sign-in or a restore answers with for a session. The rows that a re-seal left behind are named
// only when there are any.
export function infoOf(made) {
  return {
    ...(made.unreadable > 0 ? { unreadable: made.unreadable } : {}),
    ...(made.refused?.length > 0 ? { refused: made.refused } : {}),
    ...(made.refused === null ? { keyLost: true } : {}),
    username: made.username,
    role: made.role,
    resetAt: made.resetAt,
    rekeyedAt: made.rekeyedAt,
    conversion: made.conversion,
  };
}

// The probe's word on a token: the status it answered as a whole number, or null when the answer has none, and
// whether the answer carries the list shape. A probe that throws or rejects answers a null status.
async function probeOnce(probe, token) {
  try {
    const reply = await probe(token);
    const status = field(reply, 'status');
    return { status: Number.isInteger(status) ? status : null, shape: field(reply, 'shape') === true };
  } catch {
    return { status: null, shape: false };
  }
}

// host: busy() is true while a sign-in runs, current() answers the installed session or null, stamp() answers the
// session generation, which moves on every end and drop, and install(session) puts a restored session in place.
export function createKeep(deps, host) {
  let owedWipe = false;
  let owedToken;
  let restoring = null;

  function hasStore() {
    return deps.store !== undefined && deps.store !== null;
  }

  // Calls store.wipe at once, or store.wipeIfToken(token) when a token is given (a store without it takes the plain
  // wipe). Answers true only for a true answer; a throw or a rejection answers false. The owed flag follows the
  // answer, so a false answer makes the next restore wipe first, with the same token when one is given.
  function wipe(token) {
    if (!hasStore()) return Promise.resolve(true);
    let outcome;
    try {
      outcome = Promise.resolve(token !== undefined && typeof deps.store.wipeIfToken === 'function'
        ? deps.store.wipeIfToken(token) : deps.store.wipe());
    } catch {
      outcome = Promise.resolve(false);
    }
    return outcome
      .then((answer) => answer === true, () => false)
      .then((done) => { owedWipe = !done; owedToken = done ? undefined : token; return done; });
  }

  // Hands a copy of the session to the store when the keep box is ticked and the store is available. The copy is
  // zero-filled once the store answers, and a refused write clears the store's memory copy. kept is true only on a
  // true answer, a committed write. Never throws.
  function persist(session) {
    const dek = new Uint8Array(session.dek);
    const answer = (ok) => { wipeBytes(dek); session.kept = ok; return ok; };
    const forgetRefused = () => {
      if (typeof deps.store.forgetMemory !== 'function') return;
      try { deps.store.forgetMemory(); } catch { /* the answer is not kept either way */ }
    };
    let pending;
    try {
      if (!hasStore() || deps.store.available() !== true
        || typeof deps.wantKeep !== 'function' || deps.wantKeep() !== true) {
        return Promise.resolve(answer(false));
      }
      pending = Promise.resolve(deps.store.persist({
        token: session.token,
        dek,
        keyVersion: session.keyVersion,
        role: session.role,
        username: session.username,
        resetAt: session.resetAt,
        rekeyedAt: session.rekeyedAt,
      }));
    } catch {
      return Promise.resolve(answer(false));
    }
    return pending.then((durable) => {
      if (durable !== true) forgetRefused();
      return answer(durable === true);
    }, () => {
      forgetRefused();
      return answer(false);
    });
  }

  async function readStored() {
    try {
      return (await deps.store.restore()) || null;
    } catch {
      return null;
    }
  }

  async function restoreRun() {
    if (host.busy()) return NONE();
    const current = host.current();
    if (current !== null) return { ok: true, offline: false, info: infoOf(current) };
    if (!hasStore() || typeof deps.probe !== 'function') return NONE();
    const stamp = host.stamp();
    if (owedWipe) {
      const owed = owedToken;
      const done = await wipe(owed);
      if (!done) return owed === undefined ? { ok: false, code: 'wipe_failed' } : NONE();
      if (owed === undefined) return NONE();
    }
    const stored = await readStored();
    if (!validSession(stored)) {
      wipeBytes(field(stored, 'dek'));
      return NONE();
    }
    const reply = await probeOnce(deps.probe, stored.token);
    if (stamp !== host.stamp()) {
      wipeBytes(stored.dek);
      return NONE();
    }
    if (reply.status === 401 || reply.status === 403) {
      wipeBytes(stored.dek);
      await wipe(stored.token);
      return { ok: false, code: 'ended' };
    }
    // Only a 200 with the list shape is online. Any other answer keeps the stored record and installs offline.
    const online = reply.status === 200 && reply.shape;
    stored.conversion = { converted: 0, skipped: 0, failed: 0 };
    stored.kept = true;
    host.install(stored);
    return { ok: true, offline: !online, info: infoOf(stored) };
  }

  // Answers the restore. A second call made while one runs shares its answer. Never throws.
  function restore() {
    if (restoring === null) {
      restoring = restoreRun().catch(NONE).finally(() => { restoring = null; });
    }
    return restoring;
  }

  return { persist, wipe, restore, wipeOwed: () => owedWipe };
}
