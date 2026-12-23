import test from 'node:test';
import assert from 'node:assert/strict';
import { createKeep, infoOf, validSession } from '../../main/resources/web/js/session-keep.js';
import { DEK } from './signin-fixtures.mjs';

// A host that reports no sign-in running, no installed session and a stamp that does not move, unless a test overrides a member.
function host(overrides = {}) {
  return { busy: () => false, current: () => null, stamp: () => 0, install: () => {}, ...overrides };
}

function made(overrides = {}) {
  return {
    token: 'made token sample',
    dek: new Uint8Array(DEK),
    keyVersion: 1,
    role: 'user',
    username: 'account one',
    resetAt: null,
    rekeyedAt: null,
    conversion: { converted: 0, skipped: 0, failed: 0 },
    ...overrides,
  };
}

// A Map-backed stand-in for the session store: it keeps its own copy of what persist is handed, records calls and
// answers wipe from the answers list (true once the list is empty). A true wipe empties the shelf.
function fakeStore({ available = true, record = null, wipeAnswers = [] } = {}) {
  const calls = { persist: [], wipe: 0 };
  const shelf = { record };
  const store = {
    calls,
    shelf,
    answers: [...wipeAnswers],
    available: () => available,
    // The store answers whether the write is durable.
    persist: async (handed) => {
      calls.persist.push(handed);
      shelf.record = { ...handed, dek: new Uint8Array(handed.dek) };
      return true;
    },
    restore: async () => (shelf.record === null ? null : { ...shelf.record, dek: new Uint8Array(shelf.record.dek) }),
    wipe: async () => {
      calls.wipe += 1;
      const answer = store.answers.length > 0 ? store.answers.shift() : true;
      if (answer === true) shelf.record = null;
      return answer;
    },
  };
  return store;
}

function storedRecord() {
  return {
    token: 'stored token sample',
    dek: new Uint8Array(DEK),
    keyVersion: 1,
    role: 'admin',
    username: 'account one',
    resetAt: 'R',
    rekeyedAt: null,
  };
}

test('validSession accepts a complete session and refuses each broken field', () => {
  assert.equal(validSession(made()), true);
  assert.equal(validSession(made({ token: '' })), false);
  assert.equal(validSession(made({ dek: new Uint8Array(4) })), false);
  assert.equal(validSession(made({ keyVersion: 0 })), false);
  assert.equal(validSession(made({ role: 7 })), false);
  assert.equal(validSession(made({ username: undefined })), false);
  assert.equal(validSession(null), false);
});

test('infoOf answers the person details and the conversion figures of a session', () => {
  const session = made({ conversion: { converted: 2, skipped: 1, failed: 0 } });
  assert.deepEqual(infoOf(session), {
    username: 'account one', role: 'user', resetAt: null, rekeyedAt: null, conversion: { converted: 2, skipped: 1, failed: 0 },
  });
});

test('persist hands the store a copy, zero-fills that copy once the store answers, and keeps the made key intact', async () => {
  const store = fakeStore();
  const keeper = createKeep({ store, wantKeep: () => true }, host());
  const session = made();
  assert.equal(await keeper.persist(session), true);
  assert.equal(session.kept, true);
  assert.deepEqual(session.dek, DEK);
  const handed = store.calls.persist[0];
  assert.notEqual(handed.dek, session.dek);
  assert.equal(handed.dek.every((byte) => byte === 0), true);
  assert.deepEqual(store.shelf.record.dek, DEK);
});

test('persist with the keep box unticked stores nothing and marks the session not kept', async () => {
  const store = fakeStore();
  const keeper = createKeep({ store, wantKeep: () => false }, host());
  const session = made();
  assert.equal(await keeper.persist(session), false);
  assert.equal(session.kept, false);
  assert.equal(store.calls.persist.length, 0);
});

test('persist whose store throws answers false and leaves the made key intact', async () => {
  const store = fakeStore();
  store.persist = () => { throw new Error('persist refused'); };
  const keeper = createKeep({ store, wantKeep: () => true }, host());
  const session = made();
  assert.equal(await keeper.persist(session), false);
  assert.equal(session.kept, false);
  assert.deepEqual(session.dek, DEK);
});

test('wipe that answers false leaves wipeOwed set, and a later true clears it', async () => {
  const store = fakeStore({ wipeAnswers: [false, true] });
  const keeper = createKeep({ store }, host());
  assert.equal(await keeper.wipe(), false);
  assert.equal(keeper.wipeOwed(), true);
  assert.equal(await keeper.wipe(), true);
  assert.equal(keeper.wipeOwed(), false);
});

test('wipe on a store whose wipe throws answers false and leaves wipeOwed set', async () => {
  const store = fakeStore();
  store.wipe = () => { throw new Error('wipe refused'); };
  const keeper = createKeep({ store }, host());
  assert.equal(await keeper.wipe(), false);
  assert.equal(keeper.wipeOwed(), true);
});

test('restore with no store answers none and never calls the probe', async () => {
  let probed = 0;
  const keeper = createKeep({ probe: async () => { probed += 1; return { status: 200 }; } }, host());
  assert.deepEqual(await keeper.restore(), { ok: false, code: 'none' });
  assert.equal(probed, 0);
});

test('restore hands the stored session to the host once the probe answers a status that does not end it', async () => {
  const store = fakeStore({ record: storedRecord() });
  let installed = null;
  // A good answer is a 200 whose body has the list shape; any other answer installs offline.
  const keeper = createKeep(
    { store, probe: async () => ({ status: 200, shape: true }) },
    host({ install: (session) => { installed = session; } }),
  );
  const result = await keeper.restore();
  assert.equal(result.ok, true);
  assert.equal(result.offline, false);
  assert.equal(installed.token, 'stored token sample');
  assert.equal(installed.kept, true);
  assert.deepEqual(installed.conversion, { converted: 0, skipped: 0, failed: 0 });
});

test('restore installs nothing when the session stamp moves while the probe runs', async () => {
  let stamp = 0;
  const store = fakeStore({ record: storedRecord() });
  let installed = null;
  const keeper = createKeep(
    { store, probe: async () => { stamp += 1; return { status: 200 }; } },
    host({ stamp: () => stamp, install: (session) => { installed = session; } }),
  );
  assert.deepEqual(await keeper.restore(), { ok: false, code: 'none' });
  assert.equal(installed, null);
});
