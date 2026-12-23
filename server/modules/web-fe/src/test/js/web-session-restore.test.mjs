import test from 'node:test';
import assert from 'node:assert/strict';
import { createWebSession } from '../../main/resources/web/js/web-session.js';
import {
  BOX_PUB, DEK, KEK, VERIFIER, bootstrapAnswer, deferred, loginAnswer, saltAnswer, sessionText,
} from './signin-fixtures.mjs';

// Lets every pending store answer and the session's own answer chain run to the end.
function flush() {
  return new Promise((resolve) => setImmediate(resolve));
}

function makeDeps(overrides = {}) {
  const rec = { calls: [], logout: [], probes: [] };
  const deps = {
    getSalt: async () => { rec.calls.push('salt'); return saltAnswer(); },
    derive: async () => { rec.calls.push('derive'); return { kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }; },
    login: async () => { rec.calls.push('login'); return loginAnswer({ role: 'admin', reset_at: 'R' }); },
    logout: (token) => { rec.logout.push(token); },
    boxPublicKey: async () => new Uint8Array(BOX_PUB),
    bootstrap: async () => { rec.calls.push('bootstrap'); return bootstrapAnswer(); },
    postKeys: async () => ({ ok: true, keyVersion: 1 }),
    convert: async () => ({ status: 'ok', converted: 0, skipped: 0, failed: 0 }),
    probe: async (token) => { rec.probes.push(token); return { status: 200, shape: true }; },
    ...overrides,
  };
  return { deps, rec };
}

// A Map-backed stand-in for the session store. It keeps its own copy of what it holds, records every call, and
// answers wipe from the answers list (true once the list is empty). A true wipe empties the shelf.
function fakeStore({ available = true, record = null } = {}) {
  const calls = { persist: [], wipe: 0, restore: 0 };
  const shelf = { record };
  const store = {
    calls,
    shelf,
    answers: [],
    available: () => available,
    persist: async (handed) => {
      calls.persist.push(handed);
      shelf.record = { ...handed, dek: new Uint8Array(handed.dek) };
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

function storedRecord(overrides = {}) {
  return {
    token: 'stored token sample',
    dek: new Uint8Array(DEK),
    keyVersion: 1,
    role: 'admin',
    username: 'account one',
    resetAt: 'R',
    rekeyedAt: null,
    ...overrides,
  };
}

test('restore with nothing stored answers none and probes nothing', async () => {
  const store = fakeStore();
  const { deps, rec } = makeDeps({ store, wantKeep: () => true });
  const session = createWebSession(deps);
  assert.deepEqual(await session.restore(), { ok: false, code: 'none' });
  assert.equal(rec.probes.length, 0);
  assert.equal(session.signedIn(), false);
});

test('restore with no store dependency answers none and probes nothing', async () => {
  const { deps, rec } = makeDeps();
  const session = createWebSession(deps);
  assert.deepEqual(await session.restore(), { ok: false, code: 'none' });
  assert.equal(rec.probes.length, 0);
});

test('restore brings back the token, the data key bytes, the role and the username with no sign-in step run', async () => {
  const store = fakeStore({ record: storedRecord() });
  const { deps, rec } = makeDeps({ store, wantKeep: () => true });
  const session = createWebSession(deps);
  const result = await session.restore();
  assert.deepEqual(result, {
    ok: true,
    offline: false,
    info: { username: 'account one', role: 'admin', resetAt: 'R', rekeyedAt: null, conversion: { converted: 0, skipped: 0, failed: 0 } },
  });
  assert.equal(session.signedIn(), true);
  assert.equal(session.getToken(), 'stored token sample');
  assert.deepEqual(session.dek(), DEK);
  assert.equal(session.keyVersion(), 1);
  assert.equal(session.isAdmin(), true);
  assert.equal(session.kept(), true);
  assert.deepEqual(rec.calls, []);
});

test('restore probes the stored token once, before the session is installed', async () => {
  const store = fakeStore({ record: storedRecord() });
  const seen = [];
  let session = null;
  const { deps } = makeDeps({
    store,
    probe: async (token) => { seen.push({ token, signedIn: session.signedIn() }); return { status: 200 }; },
  });
  session = createWebSession(deps);
  await session.restore();
  assert.deepEqual(seen, [{ token: 'stored token sample', signedIn: false }]);
});

test('a probe that answers 401 ends the restore: the store is wiped and nothing is installed', async () => {
  const store = fakeStore({ record: storedRecord() });
  const { deps } = makeDeps({ store, probe: async () => ({ status: 401 }) });
  const session = createWebSession(deps);
  assert.deepEqual(await session.restore(), { ok: false, code: 'ended' });
  assert.equal(store.calls.wipe, 1);
  assert.equal(store.shelf.record, null);
  assert.equal(session.signedIn(), false);
});

test('a probe that answers 403 ends the restore the same way', async () => {
  const store = fakeStore({ record: storedRecord() });
  const { deps } = makeDeps({ store, probe: async () => ({ status: 403 }) });
  const session = createWebSession(deps);
  assert.deepEqual(await session.restore(), { ok: false, code: 'ended' });
  assert.equal(store.calls.wipe, 1);
  assert.equal(session.signedIn(), false);
});

// A 500 is not a list answer, so the restored session is kept and answers offline.
test('a probe that answers 500 keeps the restored session, because the server did not end it', async () => {
  const store = fakeStore({ record: storedRecord() });
  const { deps } = makeDeps({ store, probe: async () => ({ status: 500 }) });
  const session = createWebSession(deps);
  const result = await session.restore();
  assert.equal(result.ok, true);
  assert.equal(result.offline, true);
  assert.equal(session.signedIn(), true);
  assert.equal(session.kept(), true);
  assert.equal(store.calls.wipe, 0);
});

test('a probe that throws keeps the restored session and answers offline', async () => {
  const store = fakeStore({ record: storedRecord() });
  const { deps } = makeDeps({ store, probe: async () => { throw new Error('network down'); } });
  const session = createWebSession(deps);
  const result = await session.restore();
  assert.equal(result.ok, true);
  assert.equal(result.offline, true);
  assert.equal(result.info.username, 'account one');
  assert.equal(session.signedIn(), true);
  assert.equal(session.getToken(), 'stored token sample');
  assert.equal(session.kept(), true);
  assert.equal(store.calls.wipe, 0);
});

// Runs one restore against a store holding a record, with the given probe, and answers the store, the session and the result.
async function restoreWith(probe) {
  const store = fakeStore({ record: storedRecord() });
  const { deps } = makeDeps({ store, probe });
  const session = createWebSession(deps);
  const result = await session.restore();
  return { store, session, result };
}

// The offline outcome: the restored session is kept and installed, and the stored record is not wiped.
function assertKeptOffline({ store, session, result }) {
  assert.equal(result.ok, true);
  assert.equal(result.offline, true);
  assert.equal(result.info.username, 'account one');
  assert.equal(session.signedIn(), true);
  assert.equal(session.getToken(), 'stored token sample');
  assert.equal(session.kept(), true);
  assert.equal(store.calls.wipe, 0);
  assert.equal(store.shelf.record.token, 'stored token sample');
}

test('a probe that answers 429 keeps the restored session and answers offline', async () => {
  assertKeptOffline(await restoreWith(async () => ({ status: 429, shape: false })));
});

test('a probe that answers 503 keeps the restored session and answers offline', async () => {
  assertKeptOffline(await restoreWith(async () => ({ status: 503, shape: false })));
});

test('a 200 with shape false keeps the restored session and answers offline', async () => {
  assertKeptOffline(await restoreWith(async () => ({ status: 200, shape: false })));
});

test('a 200 with no shape member keeps the restored session and answers offline', async () => {
  assertKeptOffline(await restoreWith(async () => ({ status: 200 })));
});

test('a probe that answers nothing keeps the restored session and answers offline', async () => {
  assertKeptOffline(await restoreWith(async () => undefined));
});

test('a probe whose status is not a whole number keeps the restored session and answers offline', async () => {
  assertKeptOffline(await restoreWith(async () => ({ status: '200', shape: true })));
});

test('a 200 with the list shape answers online and keeps the restored session', async () => {
  const { store, session, result } = await restoreWith(async () => ({ status: 200, shape: true }));
  assert.equal(result.ok, true);
  assert.equal(result.offline, false);
  assert.equal(session.signedIn(), true);
  assert.equal(store.calls.wipe, 0);
});

test('with a wipe owed, restore wipes first and a true answer clears the debt and answers none without reading the store', async () => {
  const store = fakeStore({ record: storedRecord() });
  const { deps } = makeDeps({ store });
  const session = createWebSession(deps);
  store.answers.push(false);
  session.end();
  await flush();
  assert.equal(session.wipeOwed(), true);
  store.answers.push(true);
  const wipesBefore = store.calls.wipe;
  assert.deepEqual(await session.restore(), { ok: false, code: 'none' });
  assert.equal(store.calls.wipe, wipesBefore + 1);
  assert.equal(store.calls.restore, 0);
  assert.equal(session.wipeOwed(), false);
  assert.equal(session.signedIn(), false);
});

test('with a wipe owed, a false answer from the forced wipe answers wipe_failed and installs nothing', async () => {
  const store = fakeStore({ record: storedRecord() });
  const { deps, rec } = makeDeps({ store });
  const session = createWebSession(deps);
  store.answers.push(false);
  session.end();
  await flush();
  store.answers.push(false);
  assert.deepEqual(await session.restore(), { ok: false, code: 'wipe_failed' });
  assert.equal(store.calls.restore, 0);
  assert.equal(rec.probes.length, 0);
  assert.equal(session.wipeOwed(), true);
  assert.equal(session.signedIn(), false);
});

test('restore during a running sign-in installs nothing and does not read the store', async () => {
  const store = fakeStore({ record: storedRecord() });
  const release = deferred();
  const { deps, rec } = makeDeps({ store, getSalt: async () => { await release.promise; return saltAnswer(); } });
  const session = createWebSession(deps);
  const pending = session.signIn('account one', 'typed sample text');
  await flush();
  assert.deepEqual(await session.restore(), { ok: false, code: 'none' });
  assert.equal(store.calls.restore, 0);
  assert.equal(rec.probes.length, 0);
  assert.equal(session.signedIn(), false);
  release.resolve();
  const result = await pending;
  assert.equal(result.ok, true);
  assert.equal(session.getToken(), sessionText);
});

test('two restore calls made together share one probe', async () => {
  const store = fakeStore({ record: storedRecord() });
  const { deps, rec } = makeDeps({ store });
  const session = createWebSession(deps);
  const first = session.restore();
  const second = session.restore();
  assert.equal(first, second);
  const [a, b] = await Promise.all([first, second]);
  assert.equal(a.ok, true);
  assert.equal(b.ok, true);
  assert.equal(rec.probes.length, 1);
});

test('restore after end answers none, because end wiped the stored record', async () => {
  const store = fakeStore({ record: storedRecord() });
  const { deps } = makeDeps({ store });
  const session = createWebSession(deps);
  assert.equal((await session.restore()).ok, true);
  session.end();
  await flush();
  assert.deepEqual(await session.restore(), { ok: false, code: 'none' });
  assert.equal(session.signedIn(), false);
  assert.equal(session.dek(), null);
});
