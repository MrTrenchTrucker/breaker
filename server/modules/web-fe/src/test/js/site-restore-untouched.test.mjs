import test from 'node:test';
import assert from 'node:assert/strict';
import { createKeep } from '../../main/resources/web/js/session-keep.js';

// A host with no sign-in running and no installed session. install records each session a restore puts in place.
function host() {
  const installed = [];
  return {
    busy: () => false,
    current: () => null,
    stamp: () => 0,
    install: (session) => installed.push(session),
    installed,
  };
}

// A store whose restore answers what the test gives it, and counts each read. Persist and wipe are inert.
function emptyStore(answer) {
  const reads = { count: 0 };
  const store = {
    available: () => true,
    restore: () => { reads.count += 1; return answer(); },
    persist: async () => true,
    wipe: async () => true,
  };
  return { store, reads };
}

const probe = async () => ({ status: 200, shape: true });

test('restore with nothing stored answers none and reads the store once', async () => {
  const { store, reads } = emptyStore(() => Promise.resolve(null));
  const h = host();
  const keep = createKeep({ store, probe, wantKeep: () => false }, h);
  assert.deepEqual(await keep.restore(), { ok: false, code: 'none' });
  assert.equal(reads.count, 1);
  assert.deepEqual(h.installed, []);
});

test('a store that answers undefined on restore also answers none', async () => {
  const { store } = emptyStore(() => Promise.resolve(undefined));
  const h = host();
  const keep = createKeep({ store, probe, wantKeep: () => false }, h);
  assert.deepEqual(await keep.restore(), { ok: false, code: 'none' });
  assert.deepEqual(h.installed, []);
});
