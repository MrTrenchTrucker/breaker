import test from 'node:test';
import assert from 'node:assert/strict';
import { createSessionStore } from '../../main/resources/web/js/session-store.js';

// The store runs persist, restore and wipe one at a time per instance. A rejecting operation, or one that waits on a
// held storage step, must not hold up the operations queued after it, and two instances must not share a queue.
const TOKEN = 'session-token-sample-0123456789';

function record() {
  const dek = new Uint8Array(32);
  for (let i = 0; i < dek.length; i += 1) dek[i] = (i * 7 + 3) & 255;
  return { token: TOKEN, dek, keyVersion: 1, role: 'user', username: 'account one', resetAt: null, rekeyedAt: null };
}

// A record whose token getter throws: persist rejects on it before it reaches storage.
function throwingRecord() {
  return { get token() { throw new Error('probe: throwing getter'); } };
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

// Runs a promise against a wall-clock bound, so a queue that stalls fails the test instead of hanging the runner.
function bounded(promise, ms, label) {
  let timer = null;
  const guard = new Promise((resolve, reject) => {
    timer = setTimeout(() => reject(new Error(label + ' hung past ' + ms + 'ms')), ms);
  });
  return Promise.race([promise, guard]).finally(() => clearTimeout(timer));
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
// The hang set names reads that stay pending, such as 'payloads.read': the request is held until lateSettle().
function fakeIdb() {
  const databases = new Map();
  const held = [];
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
      queueMicrotask(commit);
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
          if (idb.hang.has(storeName + '.read')) held.push(answer); else queueMicrotask(answer);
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
    hang: new Set(),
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
    lateSettle() {
      for (const settle of held.splice(0)) settle();
    },
    counts() {
      const db = databases.get('breaker-session');
      const size = (storeName) => (db === undefined || !db.stores.has(storeName) ? 0 : db.stores.get(storeName).rows.size);
      return { keys: size('keys'), payloads: size('payloads') };
    },
  };
  return idb;
}

test('a persist that rejects leaves the next restore running and answering null', async () => {
  const store = createSessionStore({ indexedDB: null, subtle: globalThis.crypto.subtle });
  await assert.rejects(store.persist(throwingRecord()), /probe: throwing getter/);
  const back = await bounded(store.restore(), 2000, 'the restore after a rejected persist');
  assert.equal(back, null);
});

test('a persist that rejects leaves the next wipe running and answering true', async () => {
  const store = createSessionStore({ indexedDB: null, subtle: globalThis.crypto.subtle });
  await assert.rejects(store.persist(throwingRecord()), /probe: throwing getter/);
  const wiped = await bounded(store.wipe(), 2000, 'the wipe after a rejected persist');
  assert.equal(wiped, true);
});

test('a good persist after a rejected one restores the token', async () => {
  const store = createSessionStore({ indexedDB: null, subtle: globalThis.crypto.subtle });
  await assert.rejects(store.persist(throwingRecord()), /probe: throwing getter/);
  await bounded(store.persist(record()), 2000, 'the persist after a rejected persist');
  const back = await bounded(store.restore(), 2000, 'the restore after the good persist');
  assert.ok(back !== null, 'the good persist did not reach the restore');
  assert.equal(back.token, TOKEN);
});

test('a wipe queued behind a persist runs after it and leaves no stored row', async () => {
  const idb = fakeIdb();
  const store = createSessionStore({ indexedDB: idb, subtle: globalThis.crypto.subtle });
  const persisting = store.persist(record());
  const wiping = store.wipe();
  assert.equal(await bounded(wiping, 6000, 'the queued wipe'), true, 'the queued wipe must answer true');
  await bounded(persisting, 6000, 'the persist ahead of the wipe');
  assert.deepEqual(idb.counts(), { keys: 0, payloads: 0 }, 'a stored row survived the queued wipe');
  assert.equal(await bounded(store.restore(), 6000, 'the restore after the queued wipe'), null);
});

test('an operation held on a read does not stall the operations queued behind it', async () => {
  const idb = fakeIdb();
  const store = createSessionStore({ indexedDB: idb, subtle: globalThis.crypto.subtle });
  idb.hang.add('payloads.read');
  const first = store.restore();
  // The held read is reached within a few milliseconds. The hang is lifted after that, but the queued persist does not
  // start until the held read times out at one store bound (2000 ms), so the persist lands about one bound later.
  await sleep(20);
  idb.hang.delete('payloads.read');
  const queuedAt = new Date().getTime();
  await bounded(store.persist(record()), 6000, 'the persist queued behind the held read');
  const waited = new Date().getTime() - queuedAt;
  assert.ok(waited < 3000, 'the persist queued behind the held read landed after ' + waited + ' ms, past one store bound and a margin of 1000 ms');
  const back = await bounded(store.restore(), 6000, 'the restore after the persist');
  assert.ok(back !== null, 'the persist queued behind the held read did not reach storage');
  assert.equal(back.token, TOKEN);
  assert.equal(await bounded(first, 6000, 'the held restore'), null, 'the held restore must answer null');
});

test('separate instances do not share a queue', async () => {
  const idb = fakeIdb();
  idb.hang.add('payloads.read');
  const stalled = createSessionStore({ indexedDB: idb, subtle: globalThis.crypto.subtle });
  let stalledDone = false;
  const pending = stalled.restore().then((value) => { stalledDone = true; return value; });
  await sleep(20);
  const other = createSessionStore({ indexedDB: null, subtle: globalThis.crypto.subtle });
  await bounded(other.persist(record()), 1000, 'the persist on the other instance');
  const back = await bounded(other.restore(), 1000, 'the restore on the other instance');
  assert.equal(back.token, TOKEN);
  assert.equal(stalledDone, false, 'the other instance waited for the held operation of the first instance');
  assert.equal(await bounded(pending, 6000, 'the held restore'), null);
});
