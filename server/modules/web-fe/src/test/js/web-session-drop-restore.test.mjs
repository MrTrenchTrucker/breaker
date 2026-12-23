import test from 'node:test';
import assert from 'node:assert/strict';
import { createWebSession } from '../../main/resources/web/js/web-session.js';
import { DEK, deferred } from './signin-fixtures.mjs';

// Lets the restore's own answer chain run to the end.
function flush() {
  return new Promise((resolve) => setImmediate(resolve));
}

function makeDeps(store, probe) {
  return { store, wantKeep: () => true, probe, logout: () => {} };
}

// A Map-backed stand-in for the session store: persist keeps a copy, restore hands back a copy and wipe clears the
// shelf.
function fakeStore(record) {
  const shelf = { record };
  return {
    shelf,
    available: () => true,
    persist: async (handed) => {
      shelf.record = { ...handed, dek: new Uint8Array(handed.dek) };
    },
    restore: async () => (shelf.record === null ? null : { ...shelf.record, dek: new Uint8Array(shelf.record.dek) }),
    wipe: async () => {
      shelf.record = null;
      return true;
    },
  };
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

test('drop during an in-flight restore answers none and installs nothing', async () => {
  const store = fakeStore(storedRecord());
  const release = deferred();
  const session = createWebSession(makeDeps(store, async () => {
    await release.promise;
    return { status: 200, shape: true };
  }));
  const pending = session.restore();
  await flush();
  session.drop();
  release.resolve();
  assert.deepEqual(await pending, { ok: false, code: 'none' });
  assert.equal(session.signedIn(), false);
  assert.equal(session.getToken(), null);
  assert.equal(store.shelf.record, null);
});

test('end during an in-flight restore answers none and installs nothing', async () => {
  const store = fakeStore(storedRecord());
  const release = deferred();
  const session = createWebSession(makeDeps(store, async () => {
    await release.promise;
    return { status: 200, shape: true };
  }));
  const pending = session.restore();
  await flush();
  session.end();
  release.resolve();
  assert.deepEqual(await pending, { ok: false, code: 'none' });
  assert.equal(session.signedIn(), false);
  assert.equal(session.getToken(), null);
  assert.equal(store.shelf.record, null);
});
