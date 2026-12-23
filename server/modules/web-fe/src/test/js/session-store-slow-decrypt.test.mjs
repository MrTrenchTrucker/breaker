import test from 'node:test';
import assert from 'node:assert/strict';
import { createSessionStore } from '../../main/resources/web/js/session-store.js';

// A decrypt that does not settle within the open timeout answers no stored session and keeps the rows. A decrypt
// that rejects is a corrupt record: its rows are wiped. Both cases run one restore against a store whose decrypt
// is held or rejects, and check the answer and the rows afterwards.
const GUARD_MS = 6000;
const TOKEN = 'session-token-sample-0123456789';

function record() {
  const dek = new Uint8Array(32);
  for (let i = 0; i < dek.length; i += 1) dek[i] = (i * 7 + 3) & 255;
  return { token: TOKEN, dek, keyVersion: 1, role: 'user', username: 'account one', resetAt: null, rekeyedAt: null };
}

// Runs a promise against a wall-clock bound, so a store call that never settles fails the case instead of hanging.
function bounded(promise, ms, label) {
  let timer = null;
  const guard = new Promise((resolve, reject) => {
    timer = setTimeout(() => reject(new Error(label + ' hung past ' + ms + 'ms')), ms);
  });
  return Promise.race([promise, guard]).finally(() => clearTimeout(timer));
}

function fakeLocalStorage() {
  const rows = new Map();
  return {
    getItem: (key) => (rows.has(key) ? rows.get(key) : null),
    setItem: (key, value) => { rows.set(key, String(value)); },
    removeItem: (key) => { rows.delete(key); },
  };
}

function newRequest() {
  return { onsuccess: null, onerror: null, onupgradeneeded: null, onblocked: null, result: undefined, error: null };
}

function fail(handle, message) {
  handle.error = new Error(message);
  if (handle.onerror !== null) handle.onerror({ target: handle });
}

// An in-memory stand-in for IndexedDB with the open, get, put, delete and deleteDatabase surface the store uses.
// Requests answer in a microtask. A transaction lands its changes at its complete event and drops them on abort.
function fakeIdb() {
  const databases = new Map();
  function transaction(db, storeName) {
    const store = db.stores.get(storeName);
    const changes = [];
    let finished = false;
    let commitQueued = false;
    function write(change) {
      const handle = newRequest();
      changes.push(change);
      queueMicrotask(() => {
        if (handle.onsuccess !== null) handle.onsuccess({ target: handle });
        requestCommit();
      });
      return handle;
    }
    function requestCommit() {
      if (commitQueued) return;
      commitQueued = true;
      queueMicrotask(() => {
        if (finished) return;
        commit();
      });
    }
    function commit() {
      if (finished) return;
      finished = true;
      for (const change of changes) change();
      if (tx.oncomplete !== null) tx.oncomplete({ target: tx });
    }
    const tx = {
      oncomplete: null,
      onabort: null,
      error: null,
      abort() {
        if (finished) return;
        finished = true;
        tx.error = new Error('transaction aborted');
        queueMicrotask(() => { if (tx.onabort !== null) tx.onabort({ target: tx }); });
      },
      objectStore: () => ({
        get(key) {
          const handle = newRequest();
          const answer = () => {
            handle.result = store.rows.has(key) ? store.rows.get(key) : undefined;
            if (handle.onsuccess !== null) handle.onsuccess({ target: handle });
          };
          queueMicrotask(answer);
          return handle;
        },
        put(value) { return write(() => store.rows.set(value[store.keyPath], value)); },
        delete(key) { return write(() => store.rows.delete(key)); },
      }),
    };
    return tx;
  }
  function connect(db) {
    return {
      onversionchange: null,
      objectStoreNames: { contains: (name) => db.stores.has(name) },
      createObjectStore(name, options) { db.stores.set(name, { keyPath: options.keyPath, rows: new Map() }); },
      transaction: (storeName) => transaction(db, storeName),
      close() {},
    };
  }
  const idb = {
    open(name) {
      const handle = newRequest();
      queueMicrotask(() => {
        let db = databases.get(name);
        const fresh = db === undefined;
        if (fresh) { db = { stores: new Map() }; databases.set(name, db); }
        handle.result = connect(db);
        if (fresh && handle.onupgradeneeded !== null) handle.onupgradeneeded({ target: handle });
        if (handle.onsuccess !== null) handle.onsuccess({ target: handle });
      });
      return handle;
    },
    deleteDatabase() {
      const handle = newRequest();
      queueMicrotask(() => fail(handle, 'delete database refused'));
      return handle;
    },
    counts() {
      const db = databases.get('breaker-session');
      const size = (storeName) => (db === undefined || !db.stores.has(storeName) ? 0 : db.stores.get(storeName).rows.size);
      return { keys: size('keys'), payloads: size('payloads') };
    },
  };
  return idb;
}

// The SubtleCrypto calls the store makes, bound to the real implementation. A name in the hang set holds its call
// pending until lateSettle() runs the real call and settles the held promise with its result.
function fakeSubtle(hang) {
  const real = globalThis.crypto.subtle;
  const held = [];
  const wrap = (name) => (...args) => {
    if (!hang.has(name)) return real[name](...args);
    return new Promise((resolve, reject) => {
      held.push(() => real[name](...args).then(resolve, reject));
    });
  };
  return {
    generateKey: wrap('generateKey'),
    encrypt: wrap('encrypt'),
    decrypt: wrap('decrypt'),
    lateSettle() {
      for (const settle of held.splice(0)) settle();
    },
  };
}

function newWorld() {
  const idb = fakeIdb();
  const subHang = new Set();
  const sub = fakeSubtle(subHang);
  return { idb, sub, subHang, make: () => createSessionStore({ indexedDB: idb, subtle: sub }) };
}

test('a decrypt that never settles answers null and keeps the stored rows', async () => {
  globalThis.localStorage = fakeLocalStorage();
  const world = newWorld();
  await world.make().persist(record());
  const before = world.idb.counts();
  assert.equal(before.payloads, 1, 'the setup must store the payload row');
  world.subHang.add('decrypt');
  const first = await bounded(world.make().restore(), GUARD_MS, 'the restore');
  assert.equal(first, null, 'a restore whose decrypt never settles must answer null');
  assert.deepEqual(world.idb.counts(), before, 'a decrypt that times out must not wipe the stored rows');
  world.sub.lateSettle();
  world.subHang.delete('decrypt');
  const later = await bounded(world.make().restore(), GUARD_MS, 'the later restore');
  assert.equal(later === null ? null : later.token, TOKEN, 'a later restore with a working decrypt must answer the stored record');
});

test('a decrypt that rejects wipes the stored rows and answers null', async () => {
  globalThis.localStorage = fakeLocalStorage();
  const world = newWorld();
  await world.make().persist(record());
  const rejecting = { ...world.sub, decrypt: async () => { throw new Error('decrypt rejected'); } };
  const store = createSessionStore({ indexedDB: world.idb, subtle: rejecting });
  const answer = await bounded(store.restore(), GUARD_MS, 'the restore');
  assert.equal(answer, null, 'a restore whose decrypt rejects must answer null');
  assert.deepEqual(world.idb.counts(), { keys: 0, payloads: 0 }, 'a decrypt that rejects must wipe the stored rows');
});
