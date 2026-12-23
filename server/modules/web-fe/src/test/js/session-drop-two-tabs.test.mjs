import test from 'node:test';
import assert from 'node:assert/strict';
import { createSessionStore } from '../../main/resources/web/js/session-store.js';
import { createWebSession } from '../../main/resources/web/js/web-session.js';
import {
  BOX_PUB, KEK, VERIFIER, bootstrapAnswer, loginAnswer, saltAnswer,
} from './signin-fixtures.mjs';

// Tabs share one in-memory IndexedDB. Each tab has its own session store and web session, as two browser tabs
// do. A drop in one tab must leave a kept sign-in that another tab stored in the shared copy.

const FIRST = 'token-sample-first';
const SECOND = 'token-sample-second';
const TYPED = 'typed sample text';

function flush() {
  return new Promise((resolve) => setImmediate(resolve));
}

// Lets the pending store work run to the end. The fake storage answers in microtasks, and a drop reads the record
// before it deletes the rows, so one macrotask turn is not enough.
async function settle() {
  for (let i = 0; i < 20; i += 1) await flush();
}

function newRequest() {
  return { onsuccess: null, onerror: null, onupgradeneeded: null, onblocked: null, result: undefined, error: null };
}

// An in-memory IndexedDB stand-in with the open, transaction, get and put surface the store uses. A readwrite
// transaction lands its puts at its complete event.
function fakeIdb() {
  let database = null;
  function connect(current) {
    return {
      objectStoreNames: { contains: (name) => current.stores.has(name) },
      createObjectStore(name, options) { current.stores.set(name, { keyPath: options.keyPath, rows: new Map() }); },
      transaction: (storeName, mode) => transaction(current, storeName, mode),
      close() {},
    };
  }
  function transaction(current, storeName) {
    const store = current.stores.get(storeName);
    const changes = [];
    let finished = false;
    // A write request: its change lands when the transaction completes.
    const write = (change) => {
      const handle = newRequest();
      changes.push(change);
      queueMicrotask(() => {
        if (handle.onsuccess !== null) handle.onsuccess({ target: handle });
        queueMicrotask(() => {
          if (finished) return;
          finished = true;
          for (const apply of changes) apply();
          if (tx.oncomplete !== null) tx.oncomplete({ target: tx });
        });
      });
      return handle;
    };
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
        put: (value) => write(() => store.rows.set(value[store.keyPath], value)),
        delete: (key) => write(() => store.rows.delete(key)),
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
    rows(storeName) {
      return database === null || !database.stores.has(storeName) ? 0 : database.stores.get(storeName).rows.size;
    },
  };
}

// The store wipes each tab asked for, so a test waits for the wipe itself and not for a count of turns.
const wipesOf = new WeakMap();
async function wiped(session) { await Promise.all(wipesOf.get(session)); }

// A SubtleCrypto stand-in whose decrypt never settles while hold.on is true, so a token check on that tab times out.
function slowDecryptSubtle(hold) {
  const real = globalThis.crypto.subtle;
  return {
    generateKey: (...args) => real.generateKey(...args),
    encrypt: (...args) => real.encrypt(...args),
    decrypt: (...args) => (hold.on ? new Promise(() => {}) : real.decrypt(...args)),
  };
}

// One browser tab over the shared database. The sign-in answers the given token, and keep decides the keep box.
function tab(idb, token, keep, subtle = globalThis.crypto.subtle) {
  const inner = createSessionStore({ indexedDB: idb, subtle });
  const wipes = [];
  const track = (promise) => { wipes.push(promise); return promise; };
  const store = { ...inner, wipe: () => track(inner.wipe()), wipeIfToken: (held) => track(inner.wipeIfToken(held)) };
  const session = createWebSession({
    getSalt: async () => saltAnswer(),
    derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }),
    login: async () => loginAnswer({ token, role: 'admin', reset_at: 'R' }),
    logout: () => {},
    boxPublicKey: async () => new Uint8Array(BOX_PUB),
    bootstrap: async () => bootstrapAnswer(),
    postKeys: async () => ({ ok: true, keyVersion: 1 }),
    convert: async () => ({ status: 'ok', converted: 0, skipped: 0, failed: 0 }),
    probe: async () => ({ status: 200, shape: true }),
    store,
    wantKeep: () => keep,
  });
  wipesOf.set(session, wipes);
  return session;
}

test('a drop in one tab keeps the kept sign-in that another tab stored after it', async () => {
  const idb = fakeIdb();
  const tabA = tab(idb, FIRST, true);
  const tabB = tab(idb, SECOND, true);
  assert.equal((await tabA.signIn('account one', TYPED)).ok, true);
  assert.equal((await tabB.signIn('account two', TYPED)).ok, true);
  tabA.drop();
  await wiped(tabA);
  assert.equal(idb.rows('payloads'), 1, 'the stored copy of the other tab is missing');
  const answer = await tab(idb, 'unused', true).restore();
  assert.equal(answer.ok, true);
  assert.equal(answer.info.username, 'account two');
});

test('a drop in a tab that is not kept leaves the kept sign-in of another tab in the store', async () => {
  const idb = fakeIdb();
  const memoryTab = tab(idb, FIRST, false);
  const keptTab = tab(idb, SECOND, true);
  assert.equal((await memoryTab.signIn('account one', TYPED)).ok, true);
  assert.equal((await keptTab.signIn('account two', TYPED)).ok, true);
  memoryTab.drop();
  await wiped(memoryTab);
  assert.equal(idb.rows('payloads'), 1, 'the stored copy of the other tab is missing');
  const answer = await tab(idb, 'unused', true).restore();
  assert.equal(answer.ok, true);
  assert.equal(answer.info.username, 'account two');
});

test('a drop in the only kept tab wipes the stored copy', async () => {
  const idb = fakeIdb();
  const keptTab = tab(idb, FIRST, true);
  assert.equal((await keptTab.signIn('account one', TYPED)).ok, true);
  assert.equal(idb.rows('payloads'), 1);
  keptTab.drop();
  await wiped(keptTab);
  assert.equal(idb.rows('payloads'), 0, 'the stored copy of the only kept tab is in place');
  const answer = await tab(idb, 'unused', true).restore();
  assert.equal(answer.ok, false);
});

test('a drop with no session held wipes the stored copy', async () => {
  const idb = fakeIdb();
  const keptTab = tab(idb, FIRST, true);
  assert.equal((await keptTab.signIn('account one', TYPED)).ok, true);
  assert.equal(idb.rows('payloads'), 1);
  keptTab.suspend();
  keptTab.drop();
  await wiped(keptTab);
  assert.equal(idb.rows('payloads'), 0, 'a drop with no session held must wipe the stored copy');
  const answer = await tab(idb, 'unused', true).restore();
  assert.equal(answer.ok, false);
});

test('a drop whose token check does not settle keeps the kept sign-in of another tab', async () => {
  const idb = fakeIdb();
  const hold = { on: false };
  const tabA = tab(idb, FIRST, true, slowDecryptSubtle(hold));
  const tabB = tab(idb, SECOND, true);
  assert.equal((await tabA.signIn('account one', TYPED)).ok, true);
  assert.equal((await tabB.signIn('account two', TYPED)).ok, true);
  hold.on = true;
  tabA.drop();
  await wiped(tabA);
  assert.equal(idb.rows('payloads'), 1, 'a token check that times out must keep the stored copy of the other tab');
  hold.on = false;
  const answer = await tab(idb, 'unused', true).restore();
  assert.equal(answer.ok, true);
  assert.equal(answer.info.username, 'account two');
});

test('a token-checked wipe that fails leaves an owed wipe that keeps the kept sign-in of another tab', async () => {
  const idb = fakeIdb();
  const hold = { on: false };
  const tabA = tab(idb, FIRST, true, slowDecryptSubtle(hold));
  const tabB = tab(idb, SECOND, true);
  assert.equal((await tabA.signIn('account one', TYPED)).ok, true);
  assert.equal((await tabB.signIn('account two', TYPED)).ok, true);
  hold.on = true;
  tabA.drop();
  await wiped(tabA);
  hold.on = false;
  await tabA.restore();
  assert.equal(idb.rows('payloads'), 1, 'the owed wipe must check the token and keep the copy of the other tab');
  const answer = await tab(idb, 'unused', true).restore();
  assert.equal(answer.ok, true);
  assert.equal(answer.info.username, 'account two');
});

test('a token check whose storage read throws keeps the stored copy and answers false', async () => {
  const idb = fakeIdb();
  const keptTab = tab(idb, FIRST, true);
  assert.equal((await keptTab.signIn('account one', TYPED)).ok, true);
  assert.equal(idb.rows('payloads'), 1);
  const reader = createSessionStore({ indexedDB: refusingReads(idb), subtle: globalThis.crypto.subtle });
  assert.equal(await reader.wipeIfToken(FIRST), false, 'a token check whose storage read throws must answer false');
  assert.equal(idb.rows('payloads'), 1, 'a token check whose storage read throws must keep the stored copy');
});

test('an owed token-checked wipe that keeps the other tab record restores that record on the same load', async () => {
  const idb = fakeIdb();
  const hold = { on: false };
  const tabA = tab(idb, FIRST, true, slowDecryptSubtle(hold));
  const tabB = tab(idb, SECOND, true);
  assert.equal((await tabA.signIn('account one', TYPED)).ok, true);
  assert.equal((await tabB.signIn('account two', TYPED)).ok, true);
  hold.on = true;
  tabA.drop();
  await wiped(tabA);
  hold.on = false;
  const answer = await tabA.restore();
  assert.equal(answer.ok, true, 'the other tab sign-in must be restored on the load that clears the owed check');
  assert.equal(answer.info.username, 'account two');
});

test('an owed token check that does not settle answers none and keeps the owed check for the next load', async () => {
  const idb = fakeIdb();
  const hold = { on: false };
  const tabA = tab(idb, FIRST, true, slowDecryptSubtle(hold));
  const tabB = tab(idb, SECOND, true);
  assert.equal((await tabA.signIn('account one', TYPED)).ok, true);
  assert.equal((await tabB.signIn('account two', TYPED)).ok, true);
  hold.on = true;
  tabA.drop();
  await wiped(tabA);
  assert.deepEqual(await tabA.restore(), { ok: false, code: 'none' }, 'an owed token check that does not settle must answer none');
  assert.equal(tabA.wipeOwed(), true, 'an owed token check that does not settle must stay owed');
  hold.on = false;
  const answer = await tabA.restore();
  assert.equal(answer.ok, true);
  assert.equal(answer.info.username, 'account two');
});

test('a 401 after the probe keeps a record that another tab stored during the probe round trip', async () => {
  const idb = fakeIdb();
  const tabA = tab(idb, FIRST, true);
  const tabB = tab(idb, SECOND, true);
  assert.equal((await tabA.signIn('account one', TYPED)).ok, true);
  const rejected = restoringTab(idb, async () => {
    await tabB.signIn('account two', TYPED);
    return { status: 401, shape: false };
  });
  assert.deepEqual(await rejected.restore(), { ok: false, code: 'ended' });
  assert.equal(idb.rows('payloads'), 1, 'a 401 for the probed token must keep the record that another tab stored');
  const answer = await tab(idb, 'unused', true).restore();
  assert.equal(answer.ok, true);
  assert.equal(answer.info.username, 'account two');
});

// One browser tab over the shared database whose probe is the given function.
function restoringTab(idb, probe) {
  return createWebSession({
    getSalt: async () => saltAnswer(),
    derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }),
    login: async () => loginAnswer({ token: 'unused', role: 'admin', reset_at: 'R' }),
    logout: () => {},
    boxPublicKey: async () => new Uint8Array(BOX_PUB),
    bootstrap: async () => bootstrapAnswer(),
    postKeys: async () => ({ ok: true, keyVersion: 1 }),
    convert: async () => ({ status: 'ok', converted: 0, skipped: 0, failed: 0 }),
    probe,
    store: createSessionStore({ indexedDB: idb, subtle: globalThis.crypto.subtle }),
    wantKeep: () => true,
  });
}

// The shared database with every read transaction refused, as storage is when a read step throws. Writes and
// deletes pass through, so a wipe that wrongly runs would remove the rows.
function refusingReads(idb) {
  return {
    open() {
      const handle = idb.open();
      let onsuccess = null;
      Object.defineProperty(handle, 'onsuccess', {
        get: () => onsuccess,
        set: (fn) => {
          onsuccess = fn === null ? null : (event) => {
            const db = handle.result;
            handle.result = Object.create(db, {
              transaction: {
                value: (name, mode) => {
                  if (mode !== 'readwrite') throw new Error('reads refused');
                  return db.transaction(name, mode);
                },
              },
            });
            fn(event);
          };
        },
      });
      return handle;
    },
  };
}
