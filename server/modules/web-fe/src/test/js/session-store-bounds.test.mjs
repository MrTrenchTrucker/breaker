import test from 'node:test';
import assert from 'node:assert/strict';
import { createSessionStore, serialize } from '../../main/resources/web/js/session-store.js';

// Each store call that waits on a row operation or a crypto call is bounded by the open timeout. A case below holds
// one operation open, runs one store call against it, and records the answer, the elapsed time, and the rows and the
// wipe-pending marker before and after the held operation settles late. The cases run in two groups: the marker is
// one process-wide key, so the one case that writes it runs alone, after the others.
const GUARD_MS = 6000;
const BOUND_MS = 3000;
const MARKER = 'breaker-session-wipe-pending';
const TOKEN = 'session-token-sample-0123456789';
const AAD = new TextEncoder().encode(['breaker', 'session', 'keys', 'payloads'].join('-'));

function record() {
  const dek = new Uint8Array(32);
  for (let i = 0; i < dek.length; i += 1) dek[i] = (i * 7 + 3) & 255;
  return { token: TOKEN, dek, keyVersion: 1, role: 'user', username: 'account one', resetAt: null, rekeyedAt: null };
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

// Runs a promise against a wall-clock bound, so a store call that never settles fails the case instead of hanging.
function bounded(promise, ms, label) {
  let timer = null;
  const guard = new Promise((resolve, reject) => {
    timer = setTimeout(() => reject(new Error(label + ' hung past ' + ms + 'ms')), ms);
  });
  return Promise.race([promise, guard]).finally(() => clearTimeout(timer));
}

function fakeLocalStorage({ full = false } = {}) {
  const rows = new Map();
  return {
    getItem: (key) => (rows.has(key) ? rows.get(key) : null),
    setItem: (key, value) => { if (full) throw new Error('quota exceeded'); rows.set(key, String(value)); },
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
// The hang set names operations that stay pending: a read such as 'keys.read' holds its request, and a write or a
// delete such as 'keys.write' or 'payloads.delete' holds the transaction's complete event. lateSettle() runs every
// held settle. refuseOpen makes each open fail. Every deleteDatabase is refused.
function fakeIdb() {
  const databases = new Map();
  const held = [];
  function transaction(db, storeName) {
    const store = db.stores.get(storeName);
    const changes = [];
    let hangName = null;
    let finished = false;
    let commitQueued = false;
    function write(name, change) {
      const handle = newRequest();
      hangName = name;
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
        if (hangName !== null && idb.hang.has(hangName)) { held.push(commit); return; }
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
          if (idb.hang.has(storeName + '.read')) held.push(answer); else queueMicrotask(answer);
          return handle;
        },
        put(value) { return write(storeName + '.write', () => store.rows.set(value[store.keyPath], value)); },
        delete(key) { return write(storeName + '.delete', () => store.rows.delete(key)); },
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
    refuseOpen: false,
    deleteAttempts: 0,
    open(name) {
      const handle = newRequest();
      queueMicrotask(() => {
        if (idb.refuseOpen) { fail(handle, 'storage open refused'); return; }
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
      idb.deleteAttempts += 1;
      const handle = newRequest();
      queueMicrotask(() => fail(handle, 'delete database refused'));
      return handle;
    },
    lateSettle() {
      for (const settle of held.splice(0)) settle();
    },
    seed(storeName, value) {
      databases.get('breaker-session').stores.get(storeName).rows.set(value.id, value);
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
  const sub = fakeSubtle(idb.hang);
  return { idb, sub, make: () => createSessionStore({ indexedDB: idb, subtle: sub }) };
}

function markerValue() {
  try {
    const slot = globalThis.localStorage;
    return slot === undefined || slot === null ? null : slot.getItem(MARKER);
  } catch {
    return 'unreadable';
  }
}

function snapshot(world) {
  return { rows: world.idb.counts(), marker: markerValue() };
}

// Runs one store call, records its answer and elapsed time, settles every held operation late, and records the
// state again. afterLate, when given, runs once the late settle is done.
async function runCase(world, act, afterLate) {
  const started = process.hrtime.bigint();
  let answer = null;
  let error = null;
  try {
    answer = await bounded(Promise.resolve().then(act), GUARD_MS, 'the store call');
  } catch (err) {
    error = err;
  }
  const ms = Number(process.hrtime.bigint() - started) / 1e6;
  const before = snapshot(world);
  world.idb.lateSettle();
  world.sub.lateSettle();
  await sleep(30);
  const after = snapshot(world);
  let extra = null;
  if (afterLate !== undefined && error === null) {
    try {
      extra = await afterLate();
    } catch (err) {
      extra = { error: String(err) };
    }
  }
  return { answer, error, ms, before, after, extra };
}

function caseOf(run) {
  return run().catch((error) => ({ answer: null, error, ms: 0, before: null, after: null, extra: null }));
}

// The store reads the memory slot only when storage cannot be opened, so the refused open shows what the slot holds.
async function memoryRestore(world, store) {
  world.idb.refuseOpen = true;
  const back = await store.restore();
  return { token: back === null ? null : back.token };
}

async function keyRowReadCase() {
  const world = newWorld();
  await world.make().persist(record());
  world.idb.hang.add('keys.read');
  const store = world.make();
  return runCase(world, () => store.restore());
}

async function payloadRowReadCase() {
  const world = newWorld();
  await world.make().persist(record());
  world.idb.hang.add('payloads.read');
  const store = world.make();
  return runCase(world, () => store.restore());
}

async function keyRowWriteCase() {
  const world = newWorld();
  world.idb.hang.add('keys.write');
  const store = world.make();
  return runCase(world, () => store.persist(record()), () => memoryRestore(world, store));
}

async function payloadRowWriteCase() {
  const world = newWorld();
  world.idb.hang.add('payloads.write');
  const store = world.make();
  return runCase(world, () => store.persist(record()), () => memoryRestore(world, store));
}

async function generateKeyCase() {
  const world = newWorld();
  world.idb.hang.add('generateKey');
  const store = world.make();
  return runCase(world, () => store.persist(record()), () => memoryRestore(world, store));
}

async function encryptCase() {
  const world = newWorld();
  world.idb.hang.add('encrypt');
  const store = world.make();
  return runCase(world, () => store.persist(record()), () => memoryRestore(world, store));
}

async function decryptCase() {
  const world = newWorld();
  await world.make().persist(record());
  world.idb.hang.add('decrypt');
  const store = world.make();
  return runCase(world, () => store.restore());
}

async function keyRowDeleteCase() {
  const world = newWorld();
  await world.make().persist(record());
  world.idb.hang.add('keys.delete');
  const store = world.make();
  return runCase(world, () => store.wipe());
}

// The cases that never write the marker run first, with a localStorage that refuses every write. The wipe case
// runs alone afterwards, with a working localStorage.
let outcomes = null;
function allOutcomes() {
  if (outcomes === null) outcomes = runAllCases();
  return outcomes;
}

async function runAllCases() {
  const out = {};
  const group = {
    keyRowRead: keyRowReadCase,
    payloadRowRead: payloadRowReadCase,
    keyRowWrite: keyRowWriteCase,
    payloadRowWrite: payloadRowWriteCase,
    generateKey: generateKeyCase,
    encrypt: encryptCase,
    decrypt: decryptCase,
  };
  try {
    globalThis.localStorage = fakeLocalStorage({ full: true });
    const names = Object.keys(group);
    const results = await Promise.all(names.map((name) => caseOf(group[name])));
    names.forEach((name, index) => { out[name] = results[index]; });
    globalThis.localStorage = fakeLocalStorage();
    out.keyRowDelete = await caseOf(keyRowDeleteCase);
  } finally {
    delete globalThis.localStorage;
  }
  return out;
}

function assertSettled(result, label) {
  assert.equal(result.error, null, label + ': the call did not settle: ' + String(result.error));
}

function assertBounded(result, label) {
  assert.ok(result.ms < BOUND_MS, label + ': the call took longer than the bound');
}

function assertUnchangedByLateSettle(result, label) {
  assert.deepEqual(result.after, result.before, label + ': a late settle changed the rows or the marker');
}

test('a restore whose key row read hangs answers null within the bound, and a late settle changes no row', async () => {
  const result = (await allOutcomes()).keyRowRead;
  assertSettled(result, 'key row read');
  assert.equal(result.answer, null, 'a restore whose key row read hangs must answer null');
  assertBounded(result, 'key row read');
  assertUnchangedByLateSettle(result, 'key row read');
});

test('a restore whose payload row read hangs answers null within the bound, and a late settle changes no row', async () => {
  const result = (await allOutcomes()).payloadRowRead;
  assertSettled(result, 'payload row read');
  assert.equal(result.answer, null, 'a restore whose payload row read hangs must answer null');
  assertBounded(result, 'payload row read');
  assertUnchangedByLateSettle(result, 'payload row read');
});

test('a persist whose key row write hangs falls back to the memory slot within the bound, and a late settle writes no key row', async () => {
  const result = (await allOutcomes()).keyRowWrite;
  assertSettled(result, 'key row write');
  assertBounded(result, 'key row write');
  assertUnchangedByLateSettle(result, 'key row write');
  assert.equal(result.after.rows.keys, 0, 'a held key row write must not store a key row after the bound');
  assert.equal(result.extra.token, TOKEN, 'the memory slot must hold the record after a hung key row write');
});

test('a persist whose payload row write hangs falls back to the memory slot within the bound, and a late settle writes no payload row', async () => {
  const result = (await allOutcomes()).payloadRowWrite;
  assertSettled(result, 'payload row write');
  assertBounded(result, 'payload row write');
  assertUnchangedByLateSettle(result, 'payload row write');
  assert.equal(result.after.rows.payloads, 0, 'a held payload row write must not store a payload row after the bound');
  assert.equal(result.extra.token, TOKEN, 'the memory slot must hold the record after a hung payload row write');
});

test('a wipe whose key row delete hangs answers false, sets the wipe-pending marker within the bound, and a late settle changes nothing', async () => {
  const result = (await allOutcomes()).keyRowDelete;
  assertSettled(result, 'key row delete');
  assert.equal(result.answer, false, 'a wipe whose key row delete hangs must answer false');
  assertBounded(result, 'key row delete');
  assert.equal(result.after.marker, '1', 'a wipe whose key row delete hangs must set the wipe-pending marker');
  assertUnchangedByLateSettle(result, 'key row delete');
});

test('a persist whose key generation hangs falls back to the memory slot within the bound, and a late settle writes no row', async () => {
  const result = (await allOutcomes()).generateKey;
  assertSettled(result, 'key generation');
  assertBounded(result, 'key generation');
  assertUnchangedByLateSettle(result, 'key generation');
  assert.equal(result.after.rows.keys + result.after.rows.payloads, 0, 'a held key generation must not store any row');
  assert.equal(result.extra.token, TOKEN, 'the memory slot must hold the record after a hung key generation');
});

test('a persist whose encrypt hangs falls back to the memory slot within the bound, and a late settle writes no payload row', async () => {
  const result = (await allOutcomes()).encrypt;
  assertSettled(result, 'encrypt');
  assertBounded(result, 'encrypt');
  assertUnchangedByLateSettle(result, 'encrypt');
  assert.equal(result.after.rows.payloads, 0, 'a held encrypt must not store a payload row after the bound');
  assert.equal(result.extra.token, TOKEN, 'the memory slot must hold the record after a hung encrypt');
});

test('a restore whose decrypt hangs answers null within the bound and does not throw', async () => {
  const result = (await allOutcomes()).decrypt;
  assertSettled(result, 'decrypt');
  assert.equal(result.answer, null, 'a restore whose decrypt hangs must answer null');
  assertBounded(result, 'decrypt');
  assertUnchangedByLateSettle(result, 'decrypt');
});

test('a persist zero-fills the serialized record bytes it encrypted', async () => {
  const real = globalThis.crypto.subtle;
  const seen = [];
  const subtle = {
    generateKey: real.generateKey.bind(real),
    encrypt: (alg, key, data) => { seen.push(data); return real.encrypt(alg, key, data); },
    decrypt: real.decrypt.bind(real),
  };
  const store = createSessionStore({ indexedDB: fakeIdb(), subtle });
  await store.persist(record());
  assert.equal(seen.length, 1, 'the persist must encrypt exactly once');
  assert.equal(seen[0].every((byte) => byte === 0), true, 'the serialized plaintext stayed in memory after encrypt');
});

test('a restore zero-fills the plaintext it decrypted', async () => {
  const real = globalThis.crypto.subtle;
  const opened = [];
  const subtle = {
    generateKey: real.generateKey.bind(real),
    encrypt: real.encrypt.bind(real),
    decrypt: async (alg, key, data) => {
      const out = await real.decrypt(alg, key, data);
      opened.push(out);
      return out;
    },
  };
  const idb = fakeIdb();
  await createSessionStore({ indexedDB: idb, subtle }).persist(record());
  const back = await createSessionStore({ indexedDB: idb, subtle }).restore();
  assert.ok(back !== null, 'the restore must return the record');
  assert.equal(opened.length, 1, 'the restore must decrypt exactly once');
  assert.equal(new Uint8Array(opened[0]).every((byte) => byte === 0), true, 'the decrypted plaintext stayed in memory after parse');
});

test('a stored key that is extractable is unusable, so restore answers null and persist replaces the key', async () => {
  const real = globalThis.crypto.subtle;
  const idb = fakeIdb();
  await createSessionStore({ indexedDB: idb, subtle: real }).persist(record());
  const extractable = await real.generateKey({ name: 'AES-GCM', length: 256 }, true, ['encrypt', 'decrypt']);
  const nonce = globalThis.crypto.getRandomValues(new Uint8Array(12));
  const sealed = new Uint8Array(await real.encrypt({ name: 'AES-GCM', iv: nonce, additionalData: AAD }, extractable, serialize(record())));
  const frame = new Uint8Array(nonce.length + sealed.length);
  frame.set(nonce, 0);
  frame.set(sealed, nonce.length);
  idb.seed('keys', { id: 'session', key: extractable });
  idb.seed('payloads', { id: 'session', frame });
  const back = await createSessionStore({ indexedDB: idb, subtle: real }).restore();
  assert.equal(back, null, 'a stored key that can be exported must not restore the session');
  await createSessionStore({ indexedDB: idb, subtle: real }).persist(record());
  const again = await createSessionStore({ indexedDB: idb, subtle: real }).restore();
  assert.ok(again !== null, 'persist must replace the unusable key so the session restores');
  assert.equal(again.token, TOKEN);
});
