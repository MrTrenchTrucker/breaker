import test from 'node:test';
import assert from 'node:assert/strict';
import { createSessionStore } from '../../main/resources/web/js/session-store.js';

// An in-memory stand-in for IndexedDB: the open, upgrade, get, put and delete surface the store uses, plus a
// dump() the tests read to inspect what a persist really wrote. Transactions are modelled like the real ones:
// a readwrite transaction records its changes and lands them only at its complete event; abort() drops them
// and fires abort instead. abortNext() arms one later readwrite transaction to abort after its request
// succeeded, so a test can see that a delete the transaction never committed really did not happen.
// deferCommits() keeps each readwrite transaction's commit until releaseCommit() lands it, so a test can
// interleave two connections' commits. deleteDatabase() drops the whole database and counts its attempts;
// deleteFail makes it refuse. lateSettle keeps the open pending until settleLateOpen() settles it.
function fakeIdb({ blocked = false, hungOpen = false, blockedOpen = false, versionChangeOnOpen = false,
                  failDeleteIn = null, failOpenTimes = 0, deferCommits = false, lateSettle = false,
                  deleteFail = true } = {}) {
  const databases = new Map();
  let abortArmed = false;
  let openAttempts = 0;
  let deleteAttempts = 0;
  let lastLateConn = null;
  let lateHandle = null;
  const heldCommits = [];
  function req(setup) {
    const handle = { onsuccess: null, onerror: null, result: undefined, error: null };
    queueMicrotask(() => {
      try {
        setup(handle);
        if (handle.error !== null) { if (handle.onerror !== null) handle.onerror({ target: handle }); return; }
        if (handle.onsuccess !== null) handle.onsuccess({ target: handle });
      } catch (err) {
        handle.error = err;
        if (handle.onerror !== null) handle.onerror({ target: handle });
      }
    });
    return handle;
  }
  function makeDb(name) {
    const stores = new Map();
    return { name, stores };
  }
  // A connection is per-open; closing it does not close the database, so a later open gets a fresh, usable
  // connection to the same stores (the real IndexedDB behaviour).
  function makeConnection(db) {
    const conn = {
      name: db.name,
      closed: false,
      objectStoreNames: { contains: (storeName) => db.stores.has(storeName) },
      createObjectStore(storeName, options) {
        db.stores.set(storeName, { keyPath: options.keyPath, rows: new Map() });
      },
      transaction(storeName, mode) {
        const store = db.stores.get(storeName);
        const readwrite = mode === 'readwrite';
        const denied = () => {
          const handle = { onsuccess: null, onerror: null, result: undefined, error: Object.assign(new Error('read-only'), { name: 'ReadOnlyError' }) };
          queueMicrotask(() => { if (handle.onerror !== null) handle.onerror({ target: handle }); });
          return handle;
        };
        const invalid = () => {
          const handle = { onsuccess: null, onerror: null, result: undefined, error: Object.assign(new Error('transaction on a closed connection'), { name: 'InvalidStateError' }) };
          queueMicrotask(() => { if (handle.onerror !== null) handle.onerror({ target: handle }); });
          return handle;
        };
        // The transaction body: changes are recorded and land only at commit; abort drops them.
        const pending = [];
        let issued = 0;
        let done = 0;
        let committed = false;
        let aborted = false;
        function queued(apply) {
          if (conn.closed) return invalid();
          issued += 1;
          const handle = { onsuccess: null, onerror: null, result: undefined, error: null };
          queueMicrotask(() => {
            if (aborted) {
              handle.error = new Error('transaction aborted');
              if (handle.onerror !== null) handle.onerror({ target: handle });
              return;
            }
            pending.push(apply);
            if (handle.onsuccess !== null) handle.onsuccess({ target: handle });
            done += 1;
            if (done === issued) {
              if (abortArmed) { abortArmed = false; tx.abort(); return; }
              if (deferCommits) { heldCommits.push(tx); return; }
              committed = true;
              for (const fn of pending) fn();
              if (tx.oncomplete !== null) tx.oncomplete({ target: tx });
            }
          });
          return handle;
        }
        const tx = {
          oncomplete: null,
          onabort: null,
          error: null,
          // Deferred-commit mode: land the recorded changes in issue order.
          release() {
            if (committed || aborted) return;
            committed = true;
            for (const fn of pending) fn();
            if (tx.oncomplete !== null) tx.oncomplete({ target: tx });
          },
          objectStore: () => ({
            get: (key) => conn.closed ? invalid() : req((handle) => { handle.result = store.rows.has(key) ? store.rows.get(key) : undefined; }),
            put: (value) => readwrite ? queued(() => { store.rows.set(value[store.keyPath], value); }) : denied(),
            delete: (key) => readwrite ? (storeName === failDeleteIn
              ? (() => {
                  const handle = { onsuccess: null, onerror: null, result: undefined, error: new Error('delete refused') };
                  queueMicrotask(() => { if (handle.onerror !== null) handle.onerror({ target: handle }); });
                  return handle;
                })()
              : queued(() => { store.rows.delete(key); })) : denied(),
          }),
          abort() {
            if (committed || aborted) return;
            aborted = true;
            tx.error = new Error('transaction aborted');
            queueMicrotask(() => { if (tx.onabort !== null) tx.onabort({ target: tx }); });
          },
        };
        return tx;
      },
      close() { conn.closed = true; },
    };
    return conn;
  }
  return {
    open(name) {
      openAttempts += 1;
      if (failOpenTimes > 0 && openAttempts <= failOpenTimes) {
        // A transient storage failure: this open refuses, later opens succeed.
        return req((handle) => { handle.error = new Error('storage open refused'); });
      }
      if (hungOpen) {
        // A handle that never settles: the open request stays pending forever.
        return { onsuccess: null, onerror: null, onblocked: null, onupgradeneeded: null, result: undefined, error: null };
      }
      if (lateSettle) {
        // An open that settles late: the handle stays pending until settleLateOpen() fires
        // onupgradeneeded and onsuccess, by which time the store's open timeout has refused.
        let db = databases.get(name);
        const fresh = db === undefined;
        if (fresh) { db = makeDb(name); databases.set(name, db); }
        const conn = makeConnection(db);
        lastLateConn = conn;
        const handle = { onsuccess: null, onerror: null, onblocked: null, onupgradeneeded: null, result: conn, error: null };
        if (fresh) handle.transaction = { objectStore: (storeName) => conn.transaction(storeName).objectStore() };
        lateHandle = handle;
        return handle;
      }
      if (blockedOpen) {
        // Another connection keeps the database open: this open is blocked, onblocked fires, then it stays pending.
        const handle = { onsuccess: null, onerror: null, onblocked: null, onupgradeneeded: null, result: undefined, error: null };
        queueMicrotask(() => { if (handle.onblocked !== null) handle.onblocked({ target: handle }); });
        return handle;
      }
      return req((handle) => {
        if (blocked) { handle.error = new Error('storage blocked'); return; }
        let db = databases.get(name);
        const fresh = db === undefined;
        if (fresh) { db = makeDb(name); databases.set(name, db); }
        const conn = makeConnection(db);
        handle.result = conn;
        if (fresh && handle.onupgradeneeded !== null) {
          handle.transaction = { objectStore: (storeName) => conn.transaction(storeName).objectStore() };
          handle.onupgradeneeded({ target: handle });
        }
        if (versionChangeOnOpen) {
          // A version change on the open connection, fired once the store has set its handler.
          queueMicrotask(() => {
            if (typeof conn.onversionchange === 'function') conn.onversionchange({ target: conn });
          });
        }
      });
    },
    // Arm the next readwrite transaction to abort after its request succeeded.
    abortNext() { abortArmed = true; },
    // Deferred-commit mode: land the next held transaction, in issue order.
    releaseCommit() {
      const tx = heldCommits.shift();
      if (tx === undefined) return false;
      tx.release();
      return true;
    },
    // Late-settle mode: fire onupgradeneeded and onsuccess on the pending open handle.
    settleLateOpen() {
      if (lateHandle === null) return false;
      const handle = lateHandle;
      lateHandle = null;
      if (handle.onupgradeneeded !== null) handle.onupgradeneeded({ target: handle });
      if (handle.onsuccess !== null) handle.onsuccess({ target: handle });
      return true;
    },
    // The IDBFactory deleteDatabase surface: drop the whole database, every store gone.
    // deleteFail makes it refuse. The attempts are counted for the tests.
    deleteDatabase(name) {
      deleteAttempts += 1;
      const handle = { onsuccess: null, onerror: null, onblocked: null, result: undefined, error: null };
      queueMicrotask(() => {
        if (deleteFail) {
          handle.error = new Error('delete database refused');
          if (handle.onerror !== null) handle.onerror({ target: handle });
          return;
        }
        databases.delete(name);
        if (handle.onsuccess !== null) handle.onsuccess({ target: handle });
      });
      return handle;
    },
    // The deleteDatabase attempt count, for the tests.
    get deleteCount() { return deleteAttempts; },
    // The connection a late-settle open made, for the leak check.
    get lateConn() { return lastLateConn; },
    // Write a row straight into a store, bypassing the strict transaction, to simulate a row that predates
    // this test (e.g. a ciphertext an earlier build left behind). Used by the wipe test to prove wipe removes
    // it even though the store's own write path lacked the readwrite mode.
    seed(storeName, value) {
      const db = databases.get('breaker-session');
      if (db === undefined) throw new Error('seed: open the database first');
      const store = db.stores.get(storeName);
      if (store === undefined) throw new Error('seed: no store ' + storeName);
      store.rows.set(value[store.keyPath], value);
    },
    dump() {
      const out = {};
      for (const [dbName, db] of databases) {
        for (const [storeName, store] of db.stores.entries()) {
          out[dbName + '/' + storeName] = [...store.rows.values()];
        }
      }
      return out;
    },
  };
}

// A stand-in for localStorage: a plain Map behind the three storage calls the store makes.
// full makes setItem throw, the quota-exhausted shape: the marker cannot be written.
function fakeLocalStorage({ full = false } = {}) {
  const rows = new Map();
  return {
    getItem: (key) => (rows.has(key) ? rows.get(key) : null),
    setItem: (key, value) => { if (full) throw new Error('quota exceeded'); rows.set(key, String(value)); },
    removeItem: (key) => { rows.delete(key); },
  };
}

// A bounded sleep: let timers and microtasks run for a bounded number of milliseconds.
function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

// Runs a promise against a wall-clock bound, so a store call that hangs fails the test instead of
// hanging the runner. The bound must sit above the store's own open timeout.
function bounded(promise, ms, label) {
  let timer = null;
  const guard = new Promise((resolve, reject) => {
    timer = setTimeout(() => reject(new Error(label + ' hung past ' + ms + 'ms')), ms);
  });
  return Promise.race([promise, guard]).finally(() => clearTimeout(timer));
}

// A text view of every stored value: strings as they are, byte arrays as latin1 text and as hex, CryptoKeys as
// their shape, objects walked recursively. The plaintext checks search this view.
function view(value) {
  if (typeof value === 'string') return value;
  if (value instanceof Uint8Array) {
    let latin1 = '';
    let hex = '';
    for (const byte of value) { latin1 += String.fromCharCode(byte); hex += byte.toString(16).padStart(2, '0'); }
    return latin1 + ' ' + hex;
  }
  if (typeof CryptoKey !== 'undefined' && value instanceof CryptoKey) {
    return 'cryptokey type=' + value.type + ' extractable=' + value.extractable;
  }
  if (value === null || typeof value !== 'object') return String(value);
  let out = '';
  for (const key of Object.keys(value)) out += key + ' ' + view(value[key]) + ' ';
  return out;
}

function storedText(fake) {
  let out = '';
  for (const rows of Object.values(fake.dump())) {
    for (const value of rows) out += view(value) + ' ';
  }
  return out;
}

function storedKeys(fake) {
  const keys = [];
  for (const rows of Object.values(fake.dump())) {
    for (const value of rows) {
      if (typeof CryptoKey !== 'undefined' && value instanceof CryptoKey) keys.push(value);
      if (value !== null && typeof value === 'object' && value.key instanceof CryptoKey) keys.push(value.key);
    }
  }
  return keys;
}

const TOKEN = 'session-token-sample-0123456789';
const DEK = new Uint8Array(32);
for (let i = 0; i < DEK.length; i += 1) DEK[i] = (i * 7 + 3) & 255;

function record(overrides = {}) {
  return {
    token: TOKEN,
    dek: new Uint8Array(DEK),
    keyVersion: 1,
    role: 'user',
    username: 'account one',
    resetAt: '2026-12-20T00:00:00Z',
    rekeyedAt: null,
    ...overrides,
  };
}

function sameRecord(a, b) {
  return a.token === b.token
    && a.keyVersion === b.keyVersion
    && a.role === b.role
    && a.username === b.username
    && a.resetAt === b.resetAt
    && a.rekeyedAt === b.rekeyedAt
    && a.dek instanceof Uint8Array
    && b.dek instanceof Uint8Array
    && a.dek.length === b.dek.length
    && a.dek.every((byte, index) => byte === b.dek[index]);
}

test('available is true with an indexedDB factory and subtle', () => {
  const store = createSessionStore({ indexedDB: fakeIdb(), subtle: globalThis.crypto.subtle });
  assert.equal(store.available(), true);
});

test('available is false with no indexedDB, the plain-http stand-in', () => {
  const store = createSessionStore({ indexedDB: null, subtle: globalThis.crypto.subtle });
  assert.equal(store.available(), false);
});

test('available is false with no subtle', () => {
  const store = createSessionStore({ indexedDB: fakeIdb(), subtle: null });
  assert.equal(store.available(), false);
});

test('persist then restore returns the whole record, the data key as bytes', async () => {
  const fake = fakeIdb();
  const store = createSessionStore({ indexedDB: fake, subtle: globalThis.crypto.subtle });
  const made = record();
  await store.persist(made);
  const back = await store.restore();
  assert.ok(back !== null);
  assert.ok(sameRecord(made, back), 'the restored record does not match');
  assert.equal(back.dek instanceof Uint8Array, true);
});

test('a fresh store over the same database restores the persisted record', async () => {
  const fake = fakeIdb();
  await createSessionStore({ indexedDB: fake, subtle: globalThis.crypto.subtle }).persist(record());
  const back = await createSessionStore({ indexedDB: fake, subtle: globalThis.crypto.subtle }).restore();
  assert.ok(back !== null, 'a second store found no record');
  assert.equal(back.token, TOKEN);
  assert.equal(back.keyVersion, 1);
});

test('wipe leaves nothing: restore is null and every stored record is gone', async () => {
  const fake = fakeIdb();
  const store = createSessionStore({ indexedDB: fake, subtle: globalThis.crypto.subtle });
  await store.persist(record());
  await store.wipe();
  assert.equal(await store.restore(), null);
  for (const rows of Object.values(fake.dump())) {
    assert.equal(rows.length, 0, 'a record survived the wipe');
  }
});

test('wipe leaves the payload and key rows gone through a strict fake', async () => {
  const fake = fakeIdb();
  const store = createSessionStore({ indexedDB: fake, subtle: globalThis.crypto.subtle });
  // Open the database through the store so its upgrade creates the 'keys'/'payloads' stores.
  await store.persist(record());
  // Simulate stored rows a signed-out browser must not keep: a ciphertext payload and the key record,
  // seeded directly (bypassing the strict transaction) as if left by an earlier build.
  fake.seed('payloads', { id: 'session', frame: new Uint8Array([9, 9, 9]) });
  fake.seed('keys', { id: 'session', key: new Uint8Array([4, 4, 4]) });
  await store.wipe();
  assert.equal(await store.restore(), null);
  const dump = fake.dump();
  assert.equal((dump['breaker-session/payloads'] || []).length, 0, 'the payload row survived the wipe through a strict fake');
  assert.equal((dump['breaker-session/keys'] || []).length, 0, 'the key row survived the wipe through a strict fake');
});

test('with no indexedDB the record lives in memory only and a fresh store finds nothing', async () => {
  const made = record();
  const store = createSessionStore({ indexedDB: null, subtle: globalThis.crypto.subtle });
  await store.persist(made);
  const back = await store.restore();
  assert.ok(back !== null, 'the memory-only store lost the record');
  assert.ok(sameRecord(made, back));
  const fresh = createSessionStore({ indexedDB: null, subtle: globalThis.crypto.subtle });
  assert.equal(await fresh.restore(), null, 'a fresh memory-only store kept a record it never got');
});

test('a database that refuses to open falls back to memory only', async () => {
  const fake = fakeIdb({ blocked: true });
  const store = createSessionStore({ indexedDB: fake, subtle: globalThis.crypto.subtle });
  await store.persist(record());
  const back = await store.restore();
  assert.ok(back !== null, 'the blocked database did not fall back to memory');
  assert.equal(back.token, TOKEN);
  for (const rows of Object.values(fake.dump())) {
    assert.equal(rows.length, 0, 'the blocked database kept records');
  }
});

test('the raw data key and the token appear in no stored record in plaintext', async () => {
  const fake = fakeIdb();
  await createSessionStore({ indexedDB: fake, subtle: globalThis.crypto.subtle }).persist(record());
  const text = storedText(fake);
  assert.equal(text.includes(TOKEN), false, 'the token is stored in plaintext');
  let latin1 = '';
  let hex = '';
  for (const byte of DEK) { latin1 += String.fromCharCode(byte); hex += byte.toString(16).padStart(2, '0'); }
  assert.equal(text.includes(latin1), false, 'the data key is stored as plaintext bytes');
  assert.equal(text.includes(hex), false, 'the data key is stored as plaintext hex');
});

test('the stored session key is non-extractable', async () => {
  const fake = fakeIdb();
  await createSessionStore({ indexedDB: fake, subtle: globalThis.crypto.subtle }).persist(record());
  const keys = storedKeys(fake);
  assert.ok(keys.length >= 1, 'no key is stored');
  for (const key of keys) {
    assert.equal(key.extractable, false, 'the stored key can be exported');
    assert.deepEqual(key.usages, ['encrypt', 'decrypt']);
  }
});

// The wipe-pending marker name the store writes to localStorage. The module keeps it private, so the test
// pins the observable name here.
const WIPE_PENDING_MARKER = 'breaker-session-wipe-pending';

// A — a delete whose transaction aborts after the request succeeded must not resolve as committed.
test('a delete whose transaction aborts after the request succeeded is not committed', async () => {
  const fake = fakeIdb();
  const store = createSessionStore({ indexedDB: fake, subtle: globalThis.crypto.subtle });
  await store.persist(record());
  fake.abortNext();
  const result = await store.wipe();
  assert.equal(result, false, 'a delete the transaction never committed must not report a wiped store');
  assert.equal((fake.dump()['breaker-session/payloads'] || []).length, 1, 'the deleted row must remain');
  const fresh = createSessionStore({ indexedDB: fake, subtle: globalThis.crypto.subtle });
  const back = await fresh.restore();
  assert.ok(back !== null, 'the commit window closed, so the session must restore');
});

// B — wipe during a storage outage answers false, marks wipe-pending in localStorage, and the next restore
// on a store with working storage wipes first and answers null.
test('wipe during a storage outage answers false, marks wipe-pending, and the next restore wipes first and answers null', async () => {
  const ls = fakeLocalStorage();
  globalThis.localStorage = ls;
  try {
    const blocked = fakeIdb({ blocked: true });
    const store = createSessionStore({ indexedDB: blocked, subtle: globalThis.crypto.subtle });
    await store.persist(record());
    const result = await store.wipe();
    assert.equal(result, false, 'wipe during an outage must answer false');
    assert.equal(ls.getItem(WIPE_PENDING_MARKER), '1', 'the wipe-pending marker must sit in localStorage');
    const working = fakeIdb();
    await createSessionStore({ indexedDB: working, subtle: globalThis.crypto.subtle }).persist(record());
    const fresh = createSessionStore({ indexedDB: working, subtle: globalThis.crypto.subtle });
    const back = await fresh.restore();
    assert.equal(back, null, 'a wipe-pending restore must answer null');
    assert.equal(ls.getItem(WIPE_PENDING_MARKER), null, 'the marker must be cleared by the wipe');
    assert.equal((working.dump()['breaker-session/payloads'] || []).length, 0, 'the wipe-pending restore must wipe the stored row first');
  } finally {
    delete globalThis.localStorage;
  }
});

// B — wipe with a failing key-row delete answers false, marks wipe-pending, and restore wipes first and answers null.
test('wipe with a failing key-row delete answers false, marks wipe-pending, and restore wipes first and answers null', async () => {
  const ls = fakeLocalStorage();
  globalThis.localStorage = ls;
  try {
    const fake = fakeIdb({ failDeleteIn: 'keys' });
    const store = createSessionStore({ indexedDB: fake, subtle: globalThis.crypto.subtle });
    await store.persist(record());
    const result = await store.wipe();
    assert.equal(result, false, 'a wipe that could not delete the key row must answer false');
    assert.equal(ls.getItem(WIPE_PENDING_MARKER), '1', 'the wipe-pending marker must be set');
    const fresh = createSessionStore({ indexedDB: fake, subtle: globalThis.crypto.subtle });
    const back = await fresh.restore();
    assert.equal(back, null, 'a wipe-pending restore must answer null');
  } finally {
    delete globalThis.localStorage;
  }
});

// C — wipe zero-fills the memory slot bytes (which carry the token and the data key) and the data key copy.
test('wipe zero-fills the memory slot bytes and the data key, not only the key', async () => {
  const fake = fakeIdb({ blocked: true });
  let slot = null;
  const store = createSessionStore({
    indexedDB: fake,
    subtle: globalThis.crypto.subtle,
    inspectMemory: (captured) => { slot = captured; },
  });
  await store.persist(record());
  await store.wipe();
  assert.ok(slot !== null, 'wipe must hand the memory slot to the inspect hook');
  assert.equal(slot.bytes.every((byte) => byte === 0), true, 'wipe left the memory record bytes unzeroed');
  assert.equal(slot.dek.every((byte) => byte === 0), true, 'wipe left the memory data key unzeroed');
  assert.equal(await store.restore(), null, 'the wiped memory slot must not restore');
});

// D — parse refuses a record with a trailing byte after a valid one (the test-only seam exports the codec).
test('parse refuses a record with a trailing byte after a valid one', async () => {
  const { parse, serialize } = await import('../../main/resources/web/js/session-store.js');
  const valid = serialize(record());
  assert.ok(valid !== null, 'the sample record did not serialize');
  const withTrailing = new Uint8Array(valid.length + 1);
  withTrailing.set(valid, 0);
  withTrailing[valid.length] = 7;
  assert.equal(parse(withTrailing), null, 'parse accepted a trailing byte');
});

// D — parse refuses a record truncated at every shorter length, and accepts the full record.
test('parse refuses a record truncated at every shorter length', async () => {
  const { parse, serialize } = await import('../../main/resources/web/js/session-store.js');
  const valid = serialize(record());
  assert.ok(valid !== null, 'the sample record did not serialize');
  assert.ok(parse(valid) !== null, 'the full record must parse');
  for (let len = 1; len < valid.length; len += 1) {
    assert.equal(parse(valid.subarray(0, len)), null, 'parse accepted a record truncated at length ' + len);
  }
});

// E — an open that never settles times out and the operation falls back to memory-only.
test('an open that never settles times out and the operation falls back to memory-only', async () => {
  const fake = fakeIdb({ hungOpen: true });
  const store = createSessionStore({ indexedDB: fake, subtle: globalThis.crypto.subtle });
  await bounded(store.persist(record()), 6000, 'persist with a hung open');
  const back = await bounded(store.restore(), 6000, 'restore with a hung open');
  assert.ok(back !== null, 'the memory-only fallback lost the record');
  assert.equal(back.token, TOKEN);
});

// E — a blocked open is handled without hanging: the operation falls back to memory-only.
test('a blocked open is handled without hanging', async () => {
  const fake = fakeIdb({ blockedOpen: true });
  const store = createSessionStore({ indexedDB: fake, subtle: globalThis.crypto.subtle });
  await bounded(store.persist(record()), 6000, 'persist with a blocked open');
  const back = await bounded(store.restore(), 6000, 'restore with a blocked open');
  assert.ok(back !== null, 'the memory-only fallback lost the record');
  assert.equal(back.token, TOKEN);
});

// E — a version change on the open connection closes it; the operation falls back and does not hang.
test('a version change on the open connection closes it and the operation does not hang', async () => {
  const fake = fakeIdb({ versionChangeOnOpen: true });
  const store = createSessionStore({ indexedDB: fake, subtle: globalThis.crypto.subtle });
  await bounded(store.persist(record()), 6000, 'persist with a version change');
  assert.equal((fake.dump()['breaker-session/payloads'] || []).length, 0, 'the version change must close the connection before the write');
  const back = await bounded(store.restore(), 6000, 'restore with a version change');
  assert.ok(back !== null, 'the memory-only fallback lost the record');
  assert.equal(back.token, TOKEN);
});

// F — a fresh persist after a restore failure goes to storage, not stuck memory-only.
test('a fresh persist after a restore failure goes to storage, not stuck memory-only', async () => {
  const fake = fakeIdb({ failOpenTimes: 1 });
  const store = createSessionStore({ indexedDB: fake, subtle: globalThis.crypto.subtle });
  const lost = await store.restore();
  assert.equal(lost, null, 'the transient restore failure must answer null');
  await store.persist(record());
  assert.equal((fake.dump()['breaker-session/payloads'] || []).length, 1, 'a fresh persist after a restore failure must reach storage');
});

// F — a corrupt stored record is wiped, restore answers null, and the store stays usable.
test('a corrupt stored record is wiped, restore answers null, and the store stays usable', async () => {
  const fake = fakeIdb();
  const store = createSessionStore({ indexedDB: fake, subtle: globalThis.crypto.subtle });
  await store.persist(record());
  fake.seed('payloads', { id: 'session', frame: new Uint8Array(20).fill(7) });
  const back = await store.restore();
  assert.equal(back, null, 'a corrupt record must not restore');
  assert.equal((fake.dump()['breaker-session/payloads'] || []).length, 0, 'the corrupt record must be wiped');
  assert.equal((fake.dump()['breaker-session/keys'] || []).length, 0, 'the key row must be wiped with the corrupt record');
  await store.persist(record());
  const again = await store.restore();
  assert.ok(again !== null, 'the store must stay usable after wiping a corrupt record');
  assert.equal(again.token, TOKEN);
});

// G — serialize refuses a keyVersion above the uint32 cap.
test('serialize refuses a keyVersion above the uint32 cap', async () => {
  const { serialize } = await import('../../main/resources/web/js/session-store.js');
  assert.equal(serialize(record({ keyVersion: 4294967296 })), null, 'serialize accepted a keyVersion above the cap');
  assert.ok(serialize(record({ keyVersion: 4294967295 })) !== null, 'serialize refused the cap itself');
});

// Build the serialized record bytes with an arbitrary keyVersion text field, bypassing serialize's cap so a
// test can feed parse a record whose keyVersion sits above or at the cap.
function recordBytesWithKeyVersion(keyVersionText) {
  const enc = new TextEncoder();
  const made = record();
  const pieces = [new Uint8Array([1])];
  const pushText = (bytes) => {
    const head = new Uint8Array(2 + bytes.length);
    head[0] = Math.floor(bytes.length / 256) % 256;
    head[1] = bytes.length % 256;
    head.set(bytes, 2);
    pieces.push(head);
  };
  pushText(enc.encode(made.token));
  pieces.push(new Uint8Array(made.dek));
  pushText(enc.encode(keyVersionText));
  pushText(enc.encode(made.role));
  pushText(enc.encode(made.username));
  pieces.push(new Uint8Array([0]));
  pieces.push(new Uint8Array([0]));
  let total = 0;
  for (const piece of pieces) total += piece.length;
  const out = new Uint8Array(total);
  let at = 0;
  for (const piece of pieces) { out.set(piece, at); at += piece.length; }
  return out;
}

// G — parse refuses a keyVersion above the uint32 cap, the same cap serialize uses, and accepts the cap.
test('parse refuses a keyVersion above the uint32 cap', async () => {
  const { parse } = await import('../../main/resources/web/js/session-store.js');
  assert.ok(parse(recordBytesWithKeyVersion('4294967295')) !== null, 'parse refused the cap itself');
  assert.equal(parse(recordBytesWithKeyVersion('4294967296')), null, 'parse accepted a keyVersion above the cap');
});

// PD — the first persist on a fresh instance races a wipe. The fake keeps every commit held, so a
// test interleaves them: the wipe's deletes land while the persist's writes remain uncommitted. With
// the promise queue the wipe runs after the persist's commits, the rows are gone and the session does
// not come back. Without the queue the deletes land on an empty database and the persist's commits
// resurrect the session after wipe returns true.
test('the first persist on a fresh instance racing a wipe does not resurrect the session', async () => {
  const fake = fakeIdb({ deferCommits: true });
  const store = createSessionStore({ indexedDB: fake, subtle: globalThis.crypto.subtle });
  let persistError = null;
  let wipeError = null;
  const persisting = store.persist(record()).catch((err) => { persistError = err; });
  const wiping = store.wipe().catch((err) => { wipeError = err; });
  // Release the held commits one at a time, with a bounded sleep between releases so the queue can run
  // the next op and issue its transactions. With the queue the persist's two writes commit first, then
  // the wipe's two deletes run against the committed rows. Without the queue the deletes land on an
  // empty database and the persist's commits resurrect the session.
  await sleep(30);
  assert.equal(fake.releaseCommit(), true, 'the first held commit must be released');
  await sleep(30);
  assert.equal(fake.releaseCommit(), true, 'the second held commit must be released');
  await sleep(30);
  assert.equal(fake.releaseCommit(), true, 'the third held commit must be released');
  await sleep(30);
  assert.equal(fake.releaseCommit(), true, 'the fourth held commit must be released');
  const wipeResult = await bounded(wiping, 6000, 'the racing wipe');
  assert.equal(wipeError, null, 'the racing wipe must not reject: ' + String(wipeError));
  assert.equal(wipeResult, true, 'the racing wipe must answer true');
  await bounded(persisting, 6000, 'the racing persist');
  assert.equal(persistError, null, 'the racing persist must not reject: ' + String(persistError));
  assert.equal(fake.releaseCommit(), false, 'no held commit may remain after the queue ran both ops');
  for (const rows of Object.values(fake.dump())) {
    assert.equal(rows.length, 0, 'a record survived the racing wipe');
  }
  const back = await bounded(store.restore(), 6000, 'the restore after the racing wipe');
  assert.equal(back, null, 'the session must not come back after the racing wipe');
});

// PB — the key-row delete fails and the deleteDatabase fallback drops the whole database: both rows are
// gone, the answer is true, and the session does not come back. The marker is not writable (localStorage
// is full), so the durable proof is the drop itself.
test('wipe with a failing key-row delete drops the database and answers true', async () => {
  const ls = fakeLocalStorage({ full: true });
  globalThis.localStorage = ls;
  try {
    const fake = fakeIdb({ failDeleteIn: 'keys', deleteFail: false });
    const store = createSessionStore({ indexedDB: fake, subtle: globalThis.crypto.subtle });
    await store.persist(record());
    const result = await store.wipe();
    assert.equal(result, true, 'the deleteDatabase fallback must make the wipe answer true');
    assert.equal(fake.deleteCount, 1, 'the wipe must attempt deleteDatabase once');
    for (const rows of Object.values(fake.dump())) {
      assert.equal(rows.length, 0, 'the dropped database must leave no rows');
    }
    assert.equal(ls.getItem(WIPE_PENDING_MARKER), null, 'no marker may sit in localStorage');
    const fresh = createSessionStore({ indexedDB: fake, subtle: globalThis.crypto.subtle });
    assert.equal(await fresh.restore(), null, 'the session must not come back after the drop');
  } finally {
    delete globalThis.localStorage;
  }
});

// PE — wipe with no IndexedDB capability keeps a set wipe-pending marker and answers false; the memory
// slot is zeroed. With no marker set the answer is true.
test('wipe with no indexedDB keeps a set marker and answers false', async () => {
  const store = createSessionStore({ indexedDB: null, subtle: globalThis.crypto.subtle });
  await store.persist(record());
  // Set the marker through a store whose wipe fails first, so the marker is durable in localStorage.
  const ls = fakeLocalStorage();
  globalThis.localStorage = ls;
  try {
    const blocked = createSessionStore({ indexedDB: fakeIdb({ blocked: true }), subtle: globalThis.crypto.subtle });
    await blocked.persist(record());
    assert.equal(await blocked.wipe(), false, 'the blocked wipe must answer false');
    assert.equal(ls.getItem(WIPE_PENDING_MARKER), '1', 'the marker must be set');
    // A store with no IDB capability at all: the marker is set, so the wipe keeps it and answers false.
    const noIdb = createSessionStore({ indexedDB: null, subtle: globalThis.crypto.subtle });
    assert.equal(await noIdb.wipe(), false, 'a no-IDB wipe with a set marker must answer false');
    assert.equal(ls.getItem(WIPE_PENDING_MARKER), '1', 'the no-IDB wipe must keep the marker');
    // With no marker set, the answer is true.
    ls.removeItem(WIPE_PENDING_MARKER);
    assert.equal(await noIdb.wipe(), true, 'a no-IDB wipe with no marker must answer true');
  } finally {
    delete globalThis.localStorage;
  }
});

// PC — an open that settles after the timeout is closed: the refused open leaks no connection handle.
test('an open that settles after the timeout is closed', async () => {
  const fake = fakeIdb({ lateSettle: true });
  const store = createSessionStore({ indexedDB: fake, subtle: globalThis.crypto.subtle });
  const persisting = store.persist(record());
  await bounded(persisting, 6000, 'persist with a late-settle open');
  // The open timeout has fired and the operation fell back to memory. Settle the open late.
  assert.equal(fake.settleLateOpen(), true, 'the late open must be settleable');
  await sleep(50);
  assert.equal(fake.lateConn.closed, true, 'the late-settling connection must be closed');
  const back = await bounded(store.restore(), 6000, 'restore after the late settle');
  assert.ok(back !== null, 'the memory-only fallback must survive the late settle');
  assert.equal(back.token, TOKEN);
});

// Item 5 — keepMemory zero-fills the slot it overwrites before installing the new one. The replaced slot
// reaches the inspect seam during the second persist and must read zero at that moment.
test('keepMemory zero-fills the slot it overwrites', async () => {
  const fake = fakeIdb({ blocked: true });
  const seen = [];
  const store = createSessionStore({
    indexedDB: fake,
    subtle: globalThis.crypto.subtle,
    inspectMemory: (captured) => { seen.push(captured); },
  });
  await store.persist(record({ token: 'token-one' }));
  assert.equal(seen.length, 0, 'the first persist must not hand over a slot');
  await store.persist(record({ token: 'token-two' }));
  assert.equal(seen.length, 1, 'the replaced slot must reach the inspect hook');
  const replaced = seen[0];
  assert.equal(replaced.bytes.every((byte) => byte === 0), true, 'the replaced slot bytes must be zero-filled');
  assert.equal(replaced.dek.every((byte) => byte === 0), true, 'the replaced slot data key must be zero-filled');
  const back = await store.restore();
  assert.ok(back !== null, 'the memory slot must restore');
  assert.equal(back.token, 'token-two', 'the memory slot must carry the second record');
});
