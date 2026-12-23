import test from 'node:test';
import assert from 'node:assert/strict';
import { createWebSession } from '../../main/resources/web/js/web-session.js';
import {
  BOX_PUB, DEK, KEK, VERIFIER, bootstrapAnswer, loginAnswer, saltAnswer, sessionText,
} from './signin-fixtures.mjs';

// Lets every pending store answer and the session's own answer chain run to the end.
function flush() {
  return new Promise((resolve) => setImmediate(resolve));
}

function makeDeps(overrides = {}) {
  const rec = { logout: [] };
  const deps = {
    getSalt: async () => saltAnswer(),
    derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }),
    login: async () => loginAnswer({ role: 'admin', reset_at: 'R' }),
    logout: (token) => { rec.logout.push(token); },
    boxPublicKey: async () => new Uint8Array(BOX_PUB),
    bootstrap: async () => bootstrapAnswer(),
    postKeys: async () => ({ ok: true, keyVersion: 1 }),
    convert: async () => ({ status: 'ok', converted: 0, skipped: 0, failed: 0 }),
    ...overrides,
  };
  return { deps, rec };
}

// A Map-backed stand-in for the session store. It keeps its own copy of what persist is handed, records every
// call, and answers wipe from the answers list (true once the list is empty). A true wipe empties the shelf.
function fakeStore({ available = true, record = null } = {}) {
  const calls = { persist: [], wipe: 0, restore: 0 };
  const shelf = { record };
  const store = {
    calls,
    shelf,
    answers: [],
    available: () => available,
    // The store answers whether the write is durable.
    persist: async (handed) => {
      calls.persist.push(handed);
      shelf.record = { ...handed, dek: new Uint8Array(handed.dek) };
      return true;
    },
    restore: async () => {
      calls.restore += 1;
      return shelf.record === null ? null : { ...shelf.record, dek: new Uint8Array(shelf.record.dek) };
    },
    wipe: async () => {
      calls.wipe += 1;
      const answer = store.answers.length > 0 ? store.answers.shift() : true;
      if (answer === true) shelf.record = null;
      return answer;
    },
  };
  return store;
}

test('a ticked box with an available store persists the session record and keeps the session', async () => {
  const store = fakeStore();
  const { deps } = makeDeps({ store, wantKeep: () => true });
  const session = createWebSession(deps);
  const result = await session.signIn('account one', 'typed sample text');
  assert.equal(result.ok, true);
  assert.equal(session.kept(), true);
  assert.equal(store.calls.persist.length, 1);
  assert.equal(store.shelf.record.token, sessionText);
  assert.equal(store.shelf.record.keyVersion, 1);
  assert.equal(store.shelf.record.role, 'admin');
  assert.equal(store.shelf.record.username, 'account one');
  assert.equal(store.shelf.record.resetAt, 'R');
  assert.deepEqual(store.shelf.record.dek, DEK);
  assert.notEqual(store.shelf.record.dek, session.dek());
  assert.notEqual(store.calls.persist[0].dek, session.dek());
});

test('an unticked box persists nothing and the session is not kept', async () => {
  const store = fakeStore();
  const { deps } = makeDeps({ store, wantKeep: () => false });
  const session = createWebSession(deps);
  const result = await session.signIn('account one', 'typed sample text');
  assert.equal(result.ok, true);
  assert.equal(session.signedIn(), true);
  assert.equal(session.kept(), false);
  assert.equal(store.calls.persist.length, 0);
  assert.equal(store.shelf.record, null);
});

test('an unavailable store persists nothing and the session is not kept', async () => {
  const store = fakeStore({ available: false });
  const { deps } = makeDeps({ store, wantKeep: () => true });
  const session = createWebSession(deps);
  const result = await session.signIn('account one', 'typed sample text');
  assert.equal(result.ok, true);
  assert.equal(session.kept(), false);
  assert.equal(store.calls.persist.length, 0);
});

test('with no store dependency a ticked box signs in exactly as before and keeps nothing', async () => {
  const { deps } = makeDeps({ wantKeep: () => true });
  const session = createWebSession(deps);
  const result = await session.signIn('account one', 'typed sample text');
  assert.equal(result.ok, true);
  assert.equal(session.signedIn(), true);
  assert.equal(session.getToken(), sessionText);
  assert.equal(session.kept(), false);
});

test('a store whose persist rejects leaves the sign-in ok and the session not kept', async () => {
  const store = fakeStore();
  store.persist = async () => { throw new Error('persist refused'); };
  const { deps } = makeDeps({ store, wantKeep: () => true });
  const session = createWebSession(deps);
  const result = await session.signIn('account one', 'typed sample text');
  assert.equal(result.ok, true);
  assert.equal(session.signedIn(), true);
  assert.equal(session.kept(), false);
});

test('a store whose persist throws at once leaves the sign-in ok and the session not kept', async () => {
  const store = fakeStore();
  store.persist = () => { throw new Error('persist refused'); };
  const { deps } = makeDeps({ store, wantKeep: () => true });
  const session = createWebSession(deps);
  const result = await session.signIn('account one', 'typed sample text');
  assert.equal(result.ok, true);
  assert.equal(session.signedIn(), true);
  assert.equal(session.kept(), false);
});

test('adopt persists the made session when the box is ticked and the store is available', async () => {
  const store = fakeStore();
  const { deps } = makeDeps({ store, wantKeep: () => true });
  const session = createWebSession(deps);
  const made = { token: 'adopted token sample', dek: new Uint8Array(DEK), keyVersion: 2, role: 'user', username: 'account two' };
  assert.equal(session.adopt(made), true);
  await flush();
  assert.equal(session.kept(), true);
  assert.equal(store.shelf.record.token, 'adopted token sample');
  assert.equal(store.shelf.record.keyVersion, 2);
  assert.equal(store.shelf.record.username, 'account two');
  assert.deepEqual(store.shelf.record.dek, DEK);
});

test('adopt with the box unticked persists nothing and the session is not kept', async () => {
  const store = fakeStore();
  const { deps } = makeDeps({ store, wantKeep: () => false });
  const session = createWebSession(deps);
  const made = { token: 'adopted token sample', dek: new Uint8Array(DEK), keyVersion: 2, role: 'user', username: 'account two' };
  assert.equal(session.adopt(made), true);
  await flush();
  assert.equal(session.signedIn(), true);
  assert.equal(session.kept(), false);
  assert.equal(store.calls.persist.length, 0);
});

test('suspend of a kept session makes no logout call, no store wipe, and signs the memory out', async () => {
  const store = fakeStore();
  const { deps, rec } = makeDeps({ store, wantKeep: () => true });
  const session = createWebSession(deps);
  await session.signIn('account one', 'typed sample text');
  const wipesBefore = store.calls.wipe;
  session.suspend();
  assert.equal(rec.logout.length, 0);
  assert.equal(store.calls.wipe, wipesBefore);
  assert.equal(session.signedIn(), false);
  assert.equal(session.kept(), false);
});

test('suspend of a session that is not kept makes exactly one logout call', async () => {
  const store = fakeStore();
  const { deps, rec } = makeDeps({ store, wantKeep: () => false });
  const session = createWebSession(deps);
  await session.signIn('account one', 'typed sample text');
  session.suspend();
  assert.deepEqual(rec.logout, [sessionText]);
  assert.equal(session.signedIn(), false);
});

test('suspend with no session makes no store wipe and no logout call', async () => {
  const store = fakeStore();
  const { deps, rec } = makeDeps({ store, wantKeep: () => true });
  const session = createWebSession(deps);
  const wipesBefore = store.calls.wipe;
  session.suspend();
  assert.equal(store.calls.wipe, wipesBefore);
  assert.equal(rec.logout.length, 0);
});

test('suspend of an unkept session makes one logout call and no store wipe', async () => {
  const store = fakeStore();
  const { deps, rec } = makeDeps({ store, wantKeep: () => false });
  const session = createWebSession(deps);
  await session.signIn('account one', 'typed sample text');
  const wipesBefore = store.calls.wipe;
  session.suspend();
  assert.equal(store.calls.wipe, wipesBefore);
  assert.deepEqual(rec.logout, [sessionText]);
  assert.equal(session.signedIn(), false);
});

test('a stored record survives a signed-out page that suspends', async () => {
  const record = { token: 'kept token sample', dek: new Uint8Array(DEK), keyVersion: 1, role: 'user', username: 'account two', resetAt: null, rekeyedAt: null };
  const store = fakeStore({ record });
  const { deps } = makeDeps({ store, wantKeep: () => true });
  const session = createWebSession(deps);
  session.suspend();
  assert.equal(store.shelf.record.token, 'kept token sample');
  assert.deepEqual(store.shelf.record.dek, DEK);
});

test('end logs the session out, drops it and wipes the store', async () => {
  const store = fakeStore();
  const { deps, rec } = makeDeps({ store, wantKeep: () => true });
  const session = createWebSession(deps);
  await session.signIn('account one', 'typed sample text');
  const wipesBefore = store.calls.wipe;
  session.end();
  assert.deepEqual(rec.logout, [sessionText]);
  assert.equal(store.calls.wipe, wipesBefore + 1);
  assert.equal(store.shelf.record, null);
  assert.equal(session.signedIn(), false);
  assert.equal(session.kept(), false);
});

test('end on an unkept session also wipes the store', async () => {
  const store = fakeStore({ record: { token: 'other tab token sample', dek: new Uint8Array(DEK), keyVersion: 1, role: 'user', username: 'account three', resetAt: null, rekeyedAt: null } });
  const { deps } = makeDeps({ store, wantKeep: () => false });
  const session = createWebSession(deps);
  await session.signIn('account one', 'typed sample text');
  const wipesBefore = store.calls.wipe;
  session.end();
  assert.equal(store.calls.wipe, wipesBefore + 1);
  assert.equal(store.shelf.record, null);
});

test('drop wipes the store and makes no logout call', async () => {
  const store = fakeStore();
  const { deps, rec } = makeDeps({ store, wantKeep: () => true });
  const session = createWebSession(deps);
  await session.signIn('account one', 'typed sample text');
  const wipesBefore = store.calls.wipe;
  session.drop();
  assert.equal(rec.logout.length, 0);
  assert.equal(store.calls.wipe, wipesBefore + 1);
  assert.equal(store.shelf.record, null);
  assert.equal(session.signedIn(), false);
});

test('end whose wipe answers false sets wipeOwed, and a later wipe that answers true clears it', async () => {
  const store = fakeStore();
  const { deps } = makeDeps({ store, wantKeep: () => true });
  const session = createWebSession(deps);
  await session.signIn('account one', 'typed sample text');
  assert.equal(session.wipeOwed(), false);
  store.answers.push(false);
  session.end();
  await flush();
  assert.equal(session.wipeOwed(), true);
  store.answers.push(true);
  session.end();
  await flush();
  assert.equal(session.wipeOwed(), false);
});

test('a wipe that throws leaves a wipe owed', async () => {
  const store = fakeStore();
  const { deps } = makeDeps({ store, wantKeep: () => true });
  const session = createWebSession(deps);
  await session.signIn('account one', 'typed sample text');
  store.wipe = () => { throw new Error('wipe refused'); };
  session.end();
  await flush();
  assert.equal(session.wipeOwed(), true);
});
