// Persistent session storage for the website: the token and the data key are encrypted under a non-extractable
// AES-GCM-256 key that lives in IndexedDB, so a reload restores the session instead of asking for the password
// again. Every capability is injected through deps ({ indexedDB, subtle }); the module never touches globals, so
// a test can inject fakes. Nothing throws: a storage or crypto step that fails serves that one call from the
// memory slot and the next call tries the storage again, which is the behaviour the site has on plain http, a
// blocked storage or a browser that cannot keep a key.
//
// Honest limit: the non-extractable flag stops exportKey, but a script running on the page can call
// subtle.decrypt with the stored key, and a reader of the browser profile can reach the key and the ciphertext,
// which live in the same origin's storage. The flag defeats an attacker who can read exactly one store; it is
// not a claim of two useless halves.
import { wipeBytes } from './signin-link.js';
import { randomBytes } from './vendor/noble-ciphers/utils.js';

const DB_NAME = 'breaker-session';
const DB_VERSION = 1;
const KEY_STORE = 'keys';
const PAYLOAD_STORE = 'payloads';
const ROW_ID = 'session';
const FORMAT_VERSION = 1;
const DEK_BYTES = 32;
const NONCE_BYTES = 12;
// The AAD binds the ciphertext to this record's context: the database and the two store names, in order, joined
// by one dash at runtime from the parts named below.
const AAD_PARTS = Object.freeze(['breaker', 'session', 'keys', 'payloads']);
const AAD = new TextEncoder().encode(AAD_PARTS.join('-'));
const KEY_VERSION_MAX = 4294967295;
const OPEN_TIMEOUT_MS = 2000;
const WIPE_PENDING_KEY = 'breaker-session-wipe-pending';

function isFunction(value) { return typeof value === 'function'; }
function isBytes(value, length) { return value instanceof Uint8Array && value.length === length; }
// A database factory is either a function or an object that carries open (the browser IDBFactory shape).
function hasOpen(value) {
  return isFunction(value) || (value !== null && typeof value === 'object' && isFunction(value.open));
}

function writeU16(bytes, at, value) { bytes[at] = Math.floor(value / 256) % 256; bytes[at + 1] = value % 256; }
function readU16(bytes, at) { return (bytes[at] << 8) | bytes[at + 1]; }

// A stored key is used only when it is a non-extractable AES-GCM key of 256 bits; any other key is replaced.
function isUsableKey(key) {
  return key instanceof CryptoKey && key.extractable === false
    && key.algorithm.name === 'AES-GCM' && key.algorithm.length === 256;
}

// The answer of an attempt that failed: the work rejected, or it did not settle within OPEN_TIMEOUT_MS.
const FAILED = Object.freeze({ failed: true });
// Runs work and answers its value, or FAILED. It never rejects. A late settle of timed-out work is ignored, and
// onTimeout, when given, runs once at the timeout.
function attempt(work, onTimeout) {
  return new Promise((resolve) => {
    let settled = false;
    let timer = null;
    const finish = (value) => {
      if (settled) return;
      settled = true;
      if (timer !== null) clearTimeout(timer);
      resolve(value);
    };
    timer = setTimeout(() => {
      if (settled) return;
      finish(FAILED);
      if (isFunction(onTimeout)) {
        try { onTimeout(); } catch { /* the abort is best effort */ }
      }
    }, OPEN_TIMEOUT_MS);
    Promise.resolve().then(work).then(finish, () => finish(FAILED));
  });
}
// Bounded like attempt. A failure throws, so the caller's catch path handles a timeout as it handles a rejection.
async function step(work, onTimeout) {
  const value = await attempt(work, onTimeout);
  if (value === FAILED) throw new Error('storage step failed');
  return value;
}

// The serialized record: one version byte, then the token and each text field as a length prefix and bytes, then
// the data key as its 32 bytes. The token and the data key are carried as bytes; the rest are carried as text.
// A malformed record answers null; nothing throws.
function serialize(record) {
  if (record === null || typeof record !== 'object') return null;
  const token = typeof record.token === 'string' ? new TextEncoder().encode(record.token) : null;
  const dek = isBytes(record.dek, DEK_BYTES) ? record.dek : null;
  const keyVersion = Number.isInteger(record.keyVersion) && record.keyVersion >= 1 && record.keyVersion <= KEY_VERSION_MAX
    ? new TextEncoder().encode(String(record.keyVersion)) : null;
  const role = typeof record.role === 'string' ? new TextEncoder().encode(record.role) : null;
  const username = typeof record.username === 'string' ? new TextEncoder().encode(record.username) : null;
  const resetAt = typeof record.resetAt === 'string' ? new TextEncoder().encode(record.resetAt) : null;
  const rekeyedAt = typeof record.rekeyedAt === 'string' ? new TextEncoder().encode(record.rekeyedAt) : null;
  if (token === null || token.length === 0 || token.length > 65535) return null;
  if (dek === null || keyVersion === null || role === null || username === null) return null;
  if (role.length > 65535 || username.length > 65535) return null;
  if (resetAt !== null && resetAt.length > 65535) return null;
  if (rekeyedAt !== null && rekeyedAt.length > 65535) return null;
  const pieces = [new Uint8Array([FORMAT_VERSION])];
  const pushText = (bytes) => {
    const head = new Uint8Array(2 + bytes.length);
    writeU16(head, 0, bytes.length);
    head.set(bytes, 2);
    pieces.push(head);
  };
  pushText(token);
  pieces.push(new Uint8Array(dek));
  pushText(keyVersion);
  pushText(role);
  pushText(username);
  const pushFlagged = (bytes) => {
    if (bytes === null) { pieces.push(new Uint8Array([0])); return; }
    const piece = new Uint8Array(3 + bytes.length);
    piece[0] = 1;
    writeU16(piece, 1, bytes.length);
    piece.set(bytes, 3);
    pieces.push(piece);
  };
  pushFlagged(resetAt);
  pushFlagged(rekeyedAt);
  let total = 0;
  for (const piece of pieces) total += piece.length;
  const out = new Uint8Array(total);
  let at = 0;
  for (const piece of pieces) { out.set(piece, at); at += piece.length; }
  return out;
}

// Reads the serialized record back, field by field. Any truncation, a wrong version or a trailing byte answers
// null; the data key comes back as its own Uint8Array.
function parse(bytes) {
  if (!(bytes instanceof Uint8Array) || bytes.length < 1 + 2 + DEK_BYTES) return null;
  if (bytes[0] !== FORMAT_VERSION) return null;
  let at = 1;
  const readText = () => {
    if (at + 2 > bytes.length) return undefined;
    const length = readU16(bytes, at);
    at += 2;
    if (at + length > bytes.length) return undefined;
    const text = new TextDecoder().decode(bytes.subarray(at, at + length));
    at += length;
    return text;
  };
  const tokenLength = readU16(bytes, at);
  at += 2;
  if (tokenLength === 0 || at + tokenLength > bytes.length) return null;
  const token = new TextDecoder().decode(bytes.subarray(at, at + tokenLength));
  at += tokenLength;
  const dek = new Uint8Array(bytes.subarray(at, at + DEK_BYTES));
  at += DEK_BYTES;
  const keyVersionText = readText();
  const role = readText();
  const username = readText();
  const resetFlag = at < bytes.length ? bytes[at] : undefined;
  at += 1;
  const resetAt = resetFlag === 1 ? readText() : null;
  const rekeyFlag = at < bytes.length ? bytes[at] : undefined;
  at += 1;
  const rekeyedAt = rekeyFlag === 1 ? readText() : null;
  if (keyVersionText === undefined || role === undefined || username === undefined
    || resetAt === undefined || rekeyedAt === undefined) return null;
  if (at !== bytes.length) return null;
  if (!/^[0-9]{1,10}$/.test(keyVersionText)) return null;
  const keyVersion = Number(keyVersionText);
  if (!Number.isInteger(keyVersion) || keyVersion < 1 || keyVersion > KEY_VERSION_MAX) return null;
  return { token, dek, keyVersion, role, username, resetAt, rekeyedAt };
}

export function createSessionStore(deps) {
  const source = deps !== null && typeof deps === 'object' ? deps : {};
  const indexedDB = source.indexedDB;
  const subtle = source.subtle;
  let memory = null;      // the in-memory slot: the record bytes and the data key copy, used when storage is out
  let wipePending = false; // the in-memory half of the wipe-pending marker, used when localStorage is out
  let keyPromise = null;  // the shared non-extractable key, generated or reused once
  // One promise chain per instance: persist, restore and wipe run one at a time, so a wipe cannot
  // interleave with a persist's commits. A failed op does not stall the chain: the next op runs
  // either way, because a rejection is swallowed into the chain's tail.
  let opChain = Promise.resolve();
  function serialise(run) {
    const step = () => run();
    const result = opChain.then(step, step);
    opChain = result.then(() => undefined, () => undefined);
    return result;
  }

  // The wipe-pending marker: a plain non-secret flag in localStorage, guarded like any storage call. It is
  // not in IndexedDB, which cannot be written when IndexedDB is down. When localStorage is out too, the
  // in-memory slot is all there is and wipe() answers false.
  function localStorageSlot() {
    try {
      if (typeof localStorage === 'undefined' || localStorage === null) return null;
      return localStorage;
    } catch {
      return null;
    }
  }
  function markWipePending() {
    wipePending = true;
    const slot = localStorageSlot();
    if (slot !== null) {
      try { slot.setItem(WIPE_PENDING_KEY, '1'); } catch { /* the memory flag is all there is */ }
    }
  }
  function clearWipePending() {
    wipePending = false;
    const slot = localStorageSlot();
    if (slot !== null) {
      try { slot.removeItem(WIPE_PENDING_KEY); } catch { /* nothing to clear */ }
    }
  }
  function wipePendingMarker() {
    if (wipePending) return true;
    const slot = localStorageSlot();
    if (slot === null) return false;
    try { return slot.getItem(WIPE_PENDING_KEY) === '1'; } catch { return false; }
  }

  // True when both capabilities are present: a secure context with storage that is not blocked. The key itself
  // is generated at the first persist; a failure there serves that one call from the memory slot.
  function available() {
    return hasOpen(indexedDB)
      && subtle !== null && typeof subtle === 'object'
      && isFunction(subtle.generateKey) && isFunction(subtle.encrypt) && isFunction(subtle.decrypt);
  }

  // Opens the database. A hung open is refused after OPEN_TIMEOUT_MS so the page does not stall: the caller
  // serves that operation from the memory slot. An open blocked by another connection is closed and refused
  // the same way. A version change on an open connection closes it, so the operation in flight falls back.
  // A connection that settles after the timeout is closed, so no handle leaks behind the refused open.
  function openDatabase() {
    return new Promise((resolve, reject) => {
      let settled = false;
      let timedOut = false;
      let timer = null;
      const finish = (error, db) => {
        if (settled) return;
        settled = true;
        if (timer !== null) clearTimeout(timer);
        if (error === null) resolve(db); else reject(error);
      };
      timer = setTimeout(() => { timedOut = true; finish(new Error('storage open timed out'), null); }, OPEN_TIMEOUT_MS);
      const request = indexedDB.open(DB_NAME, DB_VERSION);
      request.onupgradeneeded = () => {
        const db = request.result;
        if (!db.objectStoreNames.contains(KEY_STORE)) db.createObjectStore(KEY_STORE, { keyPath: 'id' });
        if (!db.objectStoreNames.contains(PAYLOAD_STORE)) db.createObjectStore(PAYLOAD_STORE, { keyPath: 'id' });
      };
      request.onblocked = () => {
        // Another connection keeps the database open. Close what this open has and refuse, so the operation
        // serves from the memory slot instead of waiting on the other connection.
        const db = request.result;
        if (db !== null && db !== undefined && isFunction(db.close)) db.close();
        finish(new Error('storage open blocked'), null);
      };
      request.onsuccess = () => {
        const db = request.result;
        if (timedOut) {
          // The open timed out before this settle: close the connection so no handle leaks.
          if (db !== null && db !== undefined && isFunction(db.close)) db.close();
          return;
        }
        // A version change on this connection closes it; the operation in flight then falls back.
        db.onversionchange = () => { db.close(); };
        finish(null, db);
      };
      request.onerror = () => {
        finish(request.error === null || request.error === undefined
          ? new Error('storage open refused') : request.error, null);
      };
    });
  }

  // Each row operation is bounded by OPEN_TIMEOUT_MS. A timed-out transaction is aborted, so its late commit
  // writes nothing.
  function readRow(db, storeName, id) {
    return step(() => new Promise((resolve, reject) => {
      const request = db.transaction(storeName).objectStore(storeName).get(id);
      request.onsuccess = () => resolve(request.result === undefined ? null : request.result);
      request.onerror = () => reject(request.error);
    }));
  }

  function abortTransaction(tx) {
    if (tx === null) return;
    try { tx.abort(); } catch { /* a transaction that has ended cannot abort */ }
  }

  // A write or a delete resolves only when its transaction commits (tx.oncomplete); a request error or an
  // aborted transaction rejects. Resolving on the request success instead would let a page close right after
  // a sign-out lose the delete and bring the session back.
  function writeRow(db, storeName, value) {
    let tx = null;
    return step(() => new Promise((resolve, reject) => {
      tx = db.transaction(storeName, 'readwrite');
      const request = tx.objectStore(storeName).put(value);
      request.onerror = () => reject(request.error);
      tx.oncomplete = () => resolve();
      tx.onabort = () => reject(tx.error === null || tx.error === undefined
        ? new Error('transaction aborted') : tx.error);
    }), () => abortTransaction(tx));
  }

  function deleteRow(db, storeName, id) {
    let tx = null;
    return step(() => new Promise((resolve, reject) => {
      tx = db.transaction(storeName, 'readwrite');
      const request = tx.objectStore(storeName).delete(id);
      request.onerror = () => reject(request.error);
      tx.oncomplete = () => resolve();
      tx.onabort = () => reject(tx.error === null || tx.error === undefined
        ? new Error('transaction aborted') : tx.error);
    }), () => abortTransaction(tx));
  }

  // Drops the whole database through indexedDB.deleteDatabase, bounded by the open timeout. The delete
  // removes every store, so both rows are gone and the wipe is complete. Answers true when the deletion
  // completes, false when the capability is absent, the delete throws, it is blocked, or it hangs past
  // the timeout.
  function dropDatabase() {
    return new Promise((resolve) => {
      let settled = false;
      let timer = null;
      const finish = (dropped) => {
        if (settled) return;
        settled = true;
        if (timer !== null) clearTimeout(timer);
        resolve(dropped);
      };
      timer = setTimeout(() => finish(false), OPEN_TIMEOUT_MS);
      if (!hasOpen(indexedDB) || !isFunction(indexedDB.deleteDatabase)) { finish(false); return; }
      let request = null;
      try {
        request = indexedDB.deleteDatabase(DB_NAME);
      } catch {
        finish(false);
        return;
      }
      request.onblocked = () => finish(false);
      request.onerror = () => finish(false);
      request.onsuccess = () => finish(true);
    });
  }

  // The non-extractable AES-GCM-256 key: the stored one when the database has a usable key, a fresh one when
  // it does not. The key never leaves this store through exportKey; the flag is what stops that.
  function sessionKey() {
    if (keyPromise === null) {
      const run = (async () => {
        const db = await openDatabase();
        try {
          const stored = await readRow(db, KEY_STORE, ROW_ID);
          if (stored !== null && isUsableKey(stored.key)) return stored.key;
          const key = await step(() => subtle.generateKey({ name: 'AES-GCM', length: 256 }, false, ['encrypt', 'decrypt']));
          await writeRow(db, KEY_STORE, { id: ROW_ID, key });
          return key;
        } finally {
          db.close();
        }
      })();
      keyPromise = run;
      run.catch(() => { if (keyPromise === run) keyPromise = null; });
    }
    return keyPromise;
  }

  // The caller's data key is copied, never zeroed here: the caller keeps its own copy and wipes it on its own
  // lifecycle. The store's copies, the serialized record bytes (which carry the token and the data key) and
  // the data key copy, are zero-filled in wipe(). A slot this call replaces is zero-filled before the new
  // slot is installed, so the bytes and data key it carried do not sit in the heap. The inspect seam hands
  // the replaced slot over for inspection; nothing in production provides it.
  function keepMemory(bytes, dek) {
    if (memory !== null) {
      wipeBytes(memory.bytes);
      wipeBytes(memory.dek);
      if (isFunction(source.inspectMemory)) {
        try { source.inspectMemory(memory); } catch { /* the inspection never breaks the persist */ }
      }
    }
    memory = { bytes, dek: new Uint8Array(dek) };
  }

  // Stores the record encrypted under the session key. Answers true only when the payload row write commits, and
  // false on every other path: a malformed record, an unavailable store or a failed storage step (memory slot).
  // One attempt per call: a failure is not remembered, so the next persist tries the storage again. Nothing is thrown.
  async function persistOp(record) {
    const bytes = serialize(record);
    if (bytes === null) return false;
    if (!available()) {
      keepMemory(bytes, record.dek);
      return false;
    }
    try {
      const key = await sessionKey();
      // The nonce comes from the vendored randomBytes, the same source aesgcm.js draws from; fresh per persist.
      const nonce = randomBytes(NONCE_BYTES);
      if (!isBytes(nonce, NONCE_BYTES)) throw new Error('nonce refused');
      const sealed = await step(() => subtle.encrypt({ name: 'AES-GCM', iv: nonce, additionalData: AAD }, key, bytes));
      const frame = new Uint8Array(NONCE_BYTES + sealed.byteLength);
      frame.set(nonce, 0);
      frame.set(new Uint8Array(sealed), NONCE_BYTES);
      const db = await openDatabase();
      try {
        await writeRow(db, PAYLOAD_STORE, { id: ROW_ID, frame });
      } finally {
        db.close();
      }
      // The serialized plaintext is not kept once the record is stored; the memory slot keeps it only on the fallback.
      wipeBytes(bytes);
      return true;
    } catch {
      keepMemory(bytes, record.dek);
      return false;
    }
  }

  // The stored record decrypted under the session key, or the memory slot when the store is not available or
  // one storage step fails. Null when there is nothing stored. A wipe-pending marker (set when an earlier
  // wipe could not prove itself) is handled here first: the rows are wiped again and the answer is null. A
  // stored record that cannot be decrypted or parsed is corrupt: its rows are wiped so the page stops reading
  // it, and the answer is null. One attempt per call: a failure is not remembered.
  async function restoreOp() {
    if (wipePendingMarker()) {
      await wipeOp();
      return null;
    }
    if (!available()) {
      return memory === null ? null : parse(memory.bytes);
    }
    try {
      const db = await openDatabase();
      let frame = null;
      try {
        const stored = await readRow(db, PAYLOAD_STORE, ROW_ID);
        frame = stored === null ? null : stored.frame;
      } finally {
        db.close();
      }
      if (!(frame instanceof Uint8Array) || frame.length <= NONCE_BYTES) return null;
      // The key fetch stays outside the decrypt guard: a storage failure there is not a corrupt record.
      const key = await sessionKey();
      let opened;
      try {
        opened = await step(() => subtle.decrypt(
          { name: 'AES-GCM', iv: frame.subarray(0, NONCE_BYTES), additionalData: AAD },
          key,
          frame.subarray(NONCE_BYTES),
        ));
      } catch {
        // A record that cannot be decrypted, or whose decrypt does not settle, is corrupt; its rows are wiped so
        // the page stops reading it.
        await wipeOp();
        return null;
      }
      // The decrypted plaintext is zero-filled once parse has copied out what it returns.
      const plain = new Uint8Array(opened);
      const parsed = parse(plain);
      wipeBytes(plain);
      if (parsed === null) {
        // A record that cannot be parsed is corrupt; its rows are wiped so the page stops reading it.
        await wipeOp();
        return null;
      }
      return parsed;
    } catch {
      return memory === null ? null : parse(memory.bytes);
    }
  }

  // Removes every stored piece: the payload row, the key row, and the memory slot with its record bytes and
  // its data key zero-filled. Returns true when both rows are gone and the memory slot is wiped, and false
  // when it could not prove that; on false it leaves the wipe-pending marker, so the next restore() wipes
  // first and answers null. When the row deletes fail, one more attempt drops the whole database through
  // indexedDB.deleteDatabase; a completed drop removes every store, so both rows are gone and the answer is
  // true. With no IndexedDB capability a set marker is kept and the answer is false; the answer is true
  // only when no marker is set. One attempt per call, no retry timers.
  async function wipeOp() {
    const slot = memory;
    memory = null;
    if (slot !== null) {
      wipeBytes(slot.bytes);
      wipeBytes(slot.dek);
      // A test-only seam: deps may hand the wiped slot over for inspection. Nothing in production provides it.
      if (isFunction(source.inspectMemory)) {
        try { source.inspectMemory(slot); } catch { /* the inspection never breaks the wipe */ }
      }
    }
    keyPromise = null;
    if (!available()) {
      // No IndexedDB capability: the memory wipe above is the whole job, but a set marker cannot be proven
      // cleared. Keep the marker and answer false; answer true only when no marker is set.
      if (wipePendingMarker()) return false;
      clearWipePending();
      return true;
    }
    try {
      const db = await openDatabase();
      try {
        await deleteRow(db, PAYLOAD_STORE, ROW_ID);
        await deleteRow(db, KEY_STORE, ROW_ID);
      } finally {
        db.close();
      }
      clearWipePending();
      return true;
    } catch {
      // The rows could not be deleted: drop the whole database instead, bounded by the open timeout.
      if (await dropDatabase()) {
        clearWipePending();
        return true;
      }
      markWipePending();
      return false;
    }
  }

  // The public surface runs through one promise chain per instance: persist, restore and wipe run one at a
  // time, so a wipe cannot interleave with a persist's commits. The internal wipe calls inside restoreOp
  // run directly, because restoreOp runs on the chain.
  function persist(record) { return serialise(() => persistOp(record)); }
  function restore() { return serialise(restoreOp); }
  function wipe() { return serialise(wipeOp); }

  // Clears the memory slot and zero-fills its bytes and data key; the rows are not touched. Synchronous, never throws.
  function forgetMemory() {
    const slot = memory;
    memory = null;
    if (slot !== null) {
      wipeBytes(slot.bytes);
      wipeBytes(slot.dek);
    }
  }

  return { available, persist, restore, wipe, forgetMemory };
}

// Test-only seam: the record codec, exported so a test can build a serialized record and feed parse one with
// a trailing byte or one truncated at a field boundary. The page imports createSessionStore only; these two
// names are not part of the page's surface.
export { parse, serialize };
