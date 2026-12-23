import test from 'node:test';
import assert from 'node:assert/strict';
import { createSessionStore } from '../../main/resources/web/js/session-store.js';

// A wipe whose key row delete never answers and whose whole-database drop never answers. The row delete waits one
// bound, the drop waits a second bound, and the wipe answers false with the wipe-pending marker set.
const BOUND_MS = 2000;
const GUARD_MS = 9000;
const MARKER = 'breaker-session-wipe-pending';

function newRequest() {
  return { onsuccess: null, onerror: null, onupgradeneeded: null, onblocked: null, result: undefined, error: null };
}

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

// The payload row delete commits. The key row delete never commits: its transaction never fires complete.
// deleteDatabase never answers: its request keeps every callback unset.
function fakeIdb() {
  const stores = new Map([['keys', new Map([['session', 'key row']])], ['payloads', new Map([['session', 'payload row']])]]);
  const db = {
    objectStoreNames: { contains: (name) => stores.has(name) },
    createObjectStore() {},
    close() {},
    transaction(storeName) {
      const tx = { oncomplete: null, onabort: null, error: null, abort() {} };
      tx.objectStore = () => ({
        delete(id) {
          const handle = newRequest();
          queueMicrotask(() => {
            if (storeName === 'keys') return;
            stores.get(storeName).delete(id);
            if (handle.onsuccess !== null) handle.onsuccess({ target: handle });
            queueMicrotask(() => { if (tx.oncomplete !== null) tx.oncomplete({ target: tx }); });
          });
          return handle;
        },
      });
      return tx;
    },
  };
  const idb = {
    deleteAttempts: 0,
    open() {
      const handle = newRequest();
      queueMicrotask(() => {
        handle.result = db;
        if (handle.onsuccess !== null) handle.onsuccess({ target: handle });
      });
      return handle;
    },
    deleteDatabase() {
      idb.deleteAttempts += 1;
      return newRequest();
    },
    rows() {
      return { keys: stores.get('keys').size, payloads: stores.get('payloads').size };
    },
  };
  return idb;
}

test('a wipe whose key row delete and whole-database drop both hang answers false within two bounds and sets the wipe-pending marker', async () => {
  const savedStorage = globalThis.localStorage;
  const storage = fakeLocalStorage();
  globalThis.localStorage = storage;
  try {
    const idb = fakeIdb();
    const store = createSessionStore({ indexedDB: idb, subtle: globalThis.crypto.subtle });
    const started = process.hrtime.bigint();
    const answer = await bounded(store.wipe(), GUARD_MS, 'the wipe');
    const ms = Number(process.hrtime.bigint() - started) / 1e6;
    assert.equal(answer, false, 'a wipe whose key row delete and drop both hang must answer false');
    assert.equal(idb.deleteAttempts, 1, 'the wipe must attempt the whole-database drop once after the row delete times out');
    assert.ok(ms >= 2 * BOUND_MS - 100, 'the wipe answered before two bounds passed: ' + ms.toFixed(0) + 'ms');
    assert.ok(ms < 2 * BOUND_MS + 1500, 'the wipe took longer than about two bounds: ' + ms.toFixed(0) + 'ms');
    assert.equal(storage.getItem(MARKER), '1', 'a wipe that answers false must set the wipe-pending marker');
    assert.equal(idb.rows().payloads, 0, 'the payload row delete committed before the key row delete hung');
    assert.equal(idb.rows().keys, 1, 'the key row must remain because its delete never committed');
  } finally {
    globalThis.localStorage = savedStorage;
  }
});
