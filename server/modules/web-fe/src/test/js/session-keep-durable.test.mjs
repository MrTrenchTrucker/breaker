import test from 'node:test';
import assert from 'node:assert/strict';
import { createSessionStore } from '../../main/resources/web/js/session-store.js';
import { createKeep } from '../../main/resources/web/js/session-keep.js';

// The keep answers true only when the store's persist answers true, and the store answers true only after the
// encrypted payload row commits. These cases run the real store and the real keep over an in-memory IndexedDB.

const TOKEN = 'durable-token-sample-0123456789';

function dekBytes() {
  const dek = new Uint8Array(32);
  for (let i = 0; i < dek.length; i += 1) dek[i] = (i * 5 + 1) & 255;
  return dek;
}

function session(overrides = {}) {
  return {
    token: TOKEN,
    dek: dekBytes(),
    keyVersion: 1,
    role: 'user',
    username: 'account one',
    resetAt: null,
    rekeyedAt: null,
    kept: undefined,
    ...overrides,
  };
}

function record(overrides = {}) {
  const { kept, ...fields } = session(overrides);
  return fields;
}

function host() {
  return { busy: () => false, current: () => null, stamp: () => 0, install: () => {} };
}

function newRequest() {
  return { onsuccess: null, onerror: null, onupgradeneeded: null, onblocked: null, result: undefined, error: null };
}

// An in-memory IndexedDB stand-in with the open, transaction, get and put surface the store uses. A readwrite
// transaction lands its puts at its complete event. With hangPayloadWrite, the complete event of a readwrite
// transaction on the payloads store never fires, so the payload write does not settle. openThrows makes open throw.
function fakeIdb({ hangPayloadWrite = false, openThrows = false } = {}) {
  let database = null;
  let attempts = 0;
  function connect(current) {
    return {
      objectStoreNames: { contains: (name) => current.stores.has(name) },
      createObjectStore(name, options) { current.stores.set(name, { keyPath: options.keyPath, rows: new Map() }); },
      transaction: (storeName, mode) => transaction(current, storeName, mode),
      close() {},
    };
  }
  function transaction(current, storeName, mode) {
    const store = current.stores.get(storeName);
    const changes = [];
    let finished = false;
    const tx = {
      oncomplete: null,
      onabort: null,
      error: null,
      objectStore: () => ({
        get(key) {
          const handle = newRequest();
          queueMicrotask(() => {
            handle.result = store.rows.has(key) ? store.rows.get(key) : undefined;
            if (handle.onsuccess !== null) handle.onsuccess({ target: handle });
          });
          return handle;
        },
        put(value) {
          const handle = newRequest();
          changes.push(() => store.rows.set(value[store.keyPath], value));
          queueMicrotask(() => {
            if (handle.onsuccess !== null) handle.onsuccess({ target: handle });
            queueMicrotask(() => {
              if (finished) return;
              if (hangPayloadWrite && storeName === 'payloads' && mode === 'readwrite') return;
              finished = true;
              for (const change of changes) change();
              if (tx.oncomplete !== null) tx.oncomplete({ target: tx });
            });
          });
          return handle;
        },
      }),
      abort() {
        if (finished) return;
        finished = true;
        tx.error = new Error('transaction aborted');
        queueMicrotask(() => { if (tx.onabort !== null) tx.onabort({ target: tx }); });
      },
    };
    return tx;
  }
  return {
    open() {
      attempts += 1;
      if (openThrows) throw new Error('storage open refused');
      const handle = newRequest();
      queueMicrotask(() => {
        const fresh = database === null;
        if (fresh) database = { stores: new Map() };
        handle.result = connect(database);
        if (fresh && handle.onupgradeneeded !== null) handle.onupgradeneeded({ target: handle });
        if (handle.onsuccess !== null) handle.onsuccess({ target: handle });
      });
      return handle;
    },
    opens() {
      return attempts;
    },
    rows(storeName) {
      return database === null || !database.stores.has(storeName) ? 0 : database.stores.get(storeName).rows.size;
    },
  };
}

function storeOver(idb) {
  return createSessionStore({ indexedDB: idb, subtle: globalThis.crypto.subtle });
}

function keeperOver(store) {
  return createKeep({ store, wantKeep: () => true }, host());
}

test('a store whose indexedDB.open throws answers persist false', async () => {
  const idb = fakeIdb({ openThrows: true });
  assert.equal(await storeOver(idb).persist(record()), false);
  // The store attempts the open once; the refused open creates no database, so no payload row can be written.
  assert.equal(idb.opens(), 1);
});

test('a session whose store cannot open is not kept', async () => {
  const made = session();
  const keeper = keeperOver(storeOver(fakeIdb({ openThrows: true })));
  assert.equal(await keeper.persist(made), false);
  assert.equal(made.kept, false);
});

test('a payload write that never settles answers persist false after the bound and the session is not kept', async () => {
  const idb = fakeIdb({ hangPayloadWrite: true });
  const store = storeOver(idb);
  assert.equal(await store.persist(record()), false);
  assert.equal(idb.rows('payloads'), 0);
  const made = session();
  assert.equal(await keeperOver(storeOver(fakeIdb({ hangPayloadWrite: true }))).persist(made), false);
  assert.equal(made.kept, false);
});

test('a good store answers persist true and the session is kept', async () => {
  const idb = fakeIdb();
  assert.equal(await storeOver(idb).persist(record()), true);
  assert.equal(idb.rows('payloads'), 1);
  const made = session();
  assert.equal(await keeperOver(storeOver(fakeIdb())).persist(made), true);
  assert.equal(made.kept, true);
});

test('a malformed record answers persist false and the session is not kept', async () => {
  const idb = fakeIdb();
  const store = storeOver(idb);
  assert.equal(await store.persist({}), false);
  assert.equal(await store.persist(record({ token: '' })), false);
  assert.equal(idb.rows('payloads'), 0);
  const made = session({ token: '' });
  assert.equal(await keeperOver(storeOver(fakeIdb())).persist(made), false);
  assert.equal(made.kept, false);
});
