import test from 'node:test';
import assert from 'node:assert/strict';
import { createSessionStore } from '../../main/resources/web/js/session-store.js';
import { createKeep } from '../../main/resources/web/js/session-keep.js';

// A session the keep refuses must leave no copy behind: the store's memory slot is cleared when the keep
// answers not kept, so a later restore cannot hand the refused session back. These cases run the real store
// and the real keep over an in-memory IndexedDB.

const TOKEN = 'forget-token-sample-0123456789';

function dekBytes() {
  const dek = new Uint8Array(32);
  for (let i = 0; i < dek.length; i += 1) dek[i] = (i * 7 + 3) & 255;
  return dek;
}

function session() {
  return {
    token: TOKEN,
    dek: dekBytes(),
    keyVersion: 1,
    role: 'user',
    username: 'account two',
    resetAt: null,
    rekeyedAt: null,
    kept: undefined,
  };
}

function host() {
  return { busy: () => false, current: () => null, stamp: () => 0, install: () => {} };
}

function newRequest() {
  return { onsuccess: null, onerror: null, onupgradeneeded: null, onblocked: null, result: undefined, error: null };
}

// An in-memory IndexedDB stand-in with the open, transaction, get and put surface the store uses. A readwrite
// transaction lands its puts at its complete event. With hangPayloadWrite, the complete event of a readwrite
// transaction on the payloads store never fires, so the payload write does not settle. With failPayloadReads, a read
// transaction on the payloads store throws when it is opened. openThrows makes open throw.
function fakeIdb({ hangPayloadWrite = false, failPayloadReads = false, openThrows = false } = {}) {
  let database = null;
  function connect(current) {
    return {
      objectStoreNames: { contains: (name) => current.stores.has(name) },
      createObjectStore(name, options) { current.stores.set(name, { keyPath: options.keyPath, rows: new Map() }); },
      transaction: (storeName, mode) => transaction(current, storeName, mode),
      close() {},
    };
  }
  function transaction(current, storeName, mode) {
    if (failPayloadReads && storeName === 'payloads' && mode === undefined) throw new Error('read refused');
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
  };
}

function storeOver(idb) {
  return createSessionStore({ indexedDB: idb, subtle: globalThis.crypto.subtle });
}

function keeperOver(store) {
  return createKeep({ store, wantKeep: () => true }, host());
}

test('a refused keep leaves no memory copy when the store cannot open', async () => {
  const made = session();
  const store = storeOver(fakeIdb({ openThrows: true }));
  assert.equal(await keeperOver(store).persist(made), false);
  assert.equal(made.kept, false);
  assert.equal(await store.restore(), null);
});

test('a refused keep leaves no memory copy when the payload write never settles', async () => {
  const made = session();
  const store = storeOver(fakeIdb({ hangPayloadWrite: true }));
  assert.equal(await keeperOver(store).persist(made), false);
  assert.equal(made.kept, false);
  assert.equal(await store.restore(), null);
});

test('a refused keep leaves no memory copy when the payload write hangs and the payload read fails', async () => {
  const made = session();
  const store = storeOver(fakeIdb({ hangPayloadWrite: true, failPayloadReads: true }));
  assert.equal(await keeperOver(store).persist(made), false);
  assert.equal(made.kept, false);
  assert.equal(await store.restore(), null);
});

test('a good store keeps the session and restore answers the stored record', async () => {
  const store = storeOver(fakeIdb());
  const made = session();
  assert.equal(await keeperOver(store).persist(made), true);
  assert.equal(made.kept, true);
  const back = await store.restore();
  assert.notEqual(back, null);
  assert.equal(back.token, TOKEN);
});

test('forgetMemory on a fresh store does not throw and restore answers null', async () => {
  const store = storeOver(fakeIdb());
  assert.doesNotThrow(() => store.forgetMemory());
  assert.equal(await store.restore(), null);
});
