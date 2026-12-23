import test from 'node:test';
import assert from 'node:assert/strict';
import { createSessionStore } from '../../main/resources/web/js/session-store.js';

// Two tabs of one browser profile share one IndexedDB and one localStorage. Each tab has its own store instance,
// so each keeps its own cached data key. This in-memory stand-in models the open, upgrade, get, put and delete
// surface the store uses; a shared database is handed to every tab. dump() lists the rows per store.
function sharedIdb() {
  const databases = new Map();
  function request(run) {
    const handle = { onsuccess: null, onerror: null, onupgradeneeded: null, result: undefined, error: null };
    queueMicrotask(() => {
      try {
        run(handle);
      } catch (err) {
        handle.error = err;
        if (handle.onerror !== null) handle.onerror({ target: handle });
        return;
      }
      if (handle.onsuccess !== null) handle.onsuccess({ target: handle });
    });
    return handle;
  }
  function connection(stores) {
    const conn = {
      closed: false,
      objectStoreNames: { contains: (name) => stores.has(name) },
      createObjectStore(name) { stores.set(name, new Map()); },
      close() { conn.closed = true; },
      transaction(storeName) {
        const rows = stores.get(storeName);
        const tx = { oncomplete: null, onabort: null, error: null };
        const commit = () => {
          queueMicrotask(() => { if (tx.oncomplete !== null) tx.oncomplete({ target: tx }); });
        };
        tx.objectStore = () => ({
          get: (key) => request((handle) => {
            handle.result = rows.has(key) ? rows.get(key) : undefined;
          }),
          put: (value) => {
            const handle = { onsuccess: null, onerror: null, result: undefined, error: null };
            queueMicrotask(() => {
              rows.set(value.id, value);
              if (handle.onsuccess !== null) handle.onsuccess({ target: handle });
              commit();
            });
            return handle;
          },
          delete: (key) => {
            const handle = { onsuccess: null, onerror: null, result: undefined, error: null };
            queueMicrotask(() => {
              rows.delete(key);
              if (handle.onsuccess !== null) handle.onsuccess({ target: handle });
              commit();
            });
            return handle;
          },
        });
        return tx;
      },
    };
    return conn;
  }
  return {
    open(name) {
      return request((handle) => {
        let stores = databases.get(name);
        const fresh = stores === undefined;
        if (fresh) { stores = new Map(); databases.set(name, stores); }
        handle.result = connection(stores);
        if (fresh && handle.onupgradeneeded !== null) handle.onupgradeneeded({ target: handle });
      });
    },
    dump() {
      const out = {};
      for (const [dbName, stores] of databases) {
        for (const [storeName, rows] of stores) {
          out[dbName + '/' + storeName] = [...rows.values()];
        }
      }
      return out;
    },
  };
}

// A stand-in for localStorage: a plain Map behind the three storage calls the store makes.
function sharedLocalStorage() {
  const rows = new Map();
  return {
    getItem: (key) => (rows.has(key) ? rows.get(key) : null),
    setItem: (key, value) => { rows.set(key, String(value)); },
    removeItem: (key) => { rows.delete(key); },
  };
}

const DEK_ONE = new Uint8Array(32).map((_, i) => (i * 7 + 3) & 255);
const DEK_TWO = new Uint8Array(32).map((_, i) => (i * 11 + 5) & 255);

function record(overrides = {}) {
  return {
    token: 'session-token-tab-one-0123456789',
    dek: new Uint8Array(DEK_ONE),
    keyVersion: 1,
    role: 'user',
    username: 'account one',
    resetAt: null,
    rekeyedAt: null,
    ...overrides,
  };
}

// Runs the test body with one shared localStorage in place, and removes it afterwards.
async function withSharedLocalStorage(body) {
  const ls = sharedLocalStorage();
  globalThis.localStorage = ls;
  try {
    await body();
  } finally {
    delete globalThis.localStorage;
  }
}

test('a single tab persists its record and restores that same record', async () => {
  await withSharedLocalStorage(async () => {
    const idb = sharedIdb();
    const tab = createSessionStore({ indexedDB: idb, subtle: globalThis.crypto.subtle });
    assert.equal(await tab.persist(record()), true, 'the persist did not commit');
    const back = await tab.restore();
    assert.ok(back !== null, 'the tab restored nothing for its own record');
    assert.equal(back.token, 'session-token-tab-one-0123456789');
    assert.equal(back.username, 'account one');
  });
});

test('a tab restore answers the record another tab wrote under its own data key', async () => {
  await withSharedLocalStorage(async () => {
    const idb = sharedIdb();
    const tabA = createSessionStore({ indexedDB: idb, subtle: globalThis.crypto.subtle });
    const tabB = createSessionStore({ indexedDB: idb, subtle: globalThis.crypto.subtle });
    // Tab A persists its record first, which caches the data key K1 on tab A.
    assert.equal(await tabA.persist(record()), true, 'tab A persist did not commit');
    // Tab B replaces the record: the wipe removes the rows, and the persist writes a new key K2 and its payload.
    assert.equal(await tabB.wipe(), true, 'tab B wipe did not complete');
    const recordY = record({ token: 'session-token-tab-two-9876543210', dek: new Uint8Array(DEK_TWO), username: 'account two' });
    assert.equal(await tabB.persist(recordY), true, 'tab B persist did not commit');
    // Tab A restores from its back-forward cache. The answer must be tab B's record, not a wipe.
    const backA = await tabA.restore();
    assert.ok(backA !== null, 'tab A restore answered null for the record tab B wrote');
    assert.equal(backA.token, 'session-token-tab-two-9876543210');
    assert.equal(backA.username, 'account two');
    // The rows stay: one key row and one payload row, no wipe from the restore.
    const rows = idb.dump();
    assert.equal(rows['breaker-session/keys'].length, 1, 'the key row count changed under tab A restore');
    assert.equal(rows['breaker-session/payloads'].length, 1, 'the payload row count changed under tab A restore');
    // A fresh tab restores the same record.
    const fresh = createSessionStore({ indexedDB: idb, subtle: globalThis.crypto.subtle });
    const backFresh = await fresh.restore();
    assert.ok(backFresh !== null, 'a fresh tab restored nothing after tab A restore');
    assert.equal(backFresh.token, 'session-token-tab-two-9876543210');
  });
});
