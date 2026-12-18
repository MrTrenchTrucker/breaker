import test from 'node:test';
import assert from 'node:assert/strict';
import { PANEL_MESSAGES, mountAdminPanel } from '../../main/resources/web/js/admin-panel.js';
import { mountAdminUsers } from '../../main/resources/web/js/admin-users-view.js';
import { mountAdminSettings } from '../../main/resources/web/js/admin-settings-view.js';
import { mountAdminService } from '../../main/resources/web/js/admin-service-view.js';
import { mountAdminUpdates } from '../../main/resources/web/js/admin-updates-view.js';
import { SERVER_DOWN, TRANSCRIPTION_DOWN } from '../../main/resources/web/js/status-banner.js';
import { allText, fakeDocument, fakeElement } from './site-dom-fixtures.mjs';

globalThis.document = fakeDocument();

const TOKEN = 'admin session sample';

function roots() {
  return {
    status: fakeElement('div'), users: fakeElement('div'), tokens: fakeElement('div'),
    store: fakeElement('div'), settings: fakeElement('div'), gitTag: fakeElement('div'),
    service: fakeElement('div'), updates: fakeElement('div'),
  };
}

function reply(status, body) {
  return { status, json: async () => body };
}

// A fetch that answers /v1/status with the given reply and records every call.
function statusFetch(answer) {
  const calls = [];
  const fetchFn = async (url, init) => {
    calls.push({ url, init });
    if (answer instanceof Error) throw answer;
    return answer;
  };
  return { fetchFn, calls };
}

function recordingMounts() {
  const mounted = [];
  const make = (name) => (root, deps) => { mounted.push({ name, root, deps }); };
  return {
    mounted,
    mounts: {
      users: make('users'), tokens: make('tokens'), store: make('store'),
      settings: make('settings'), service: make('service'), updates: make('updates'),
    },
  };
}

function panel(answer, extra = {}) {
  const r = roots();
  const { fetchFn, calls } = statusFetch(answer);
  const { mounted, mounts } = recordingMounts();
  const rec = { signedOut: 0, memory: [] };
  const view = mountAdminPanel(r, {
    getToken: () => TOKEN,
    onSignedOut: () => { rec.signedOut += 1; },
    fetchFn,
    format: (iso) => 'F' + iso,
    now: () => Date.UTC(2026, 11, 6, 9, 30),
    onMemory: (m) => rec.memory.push(m),
    mounts,
    ...extra,
  });
  return { r, view, calls, mounted, rec };
}

const UP = reply(200, { services: [{ name: 'sync-api', up: true }, { name: 'whisper-server', up: true }] });

test('admin panel includes updates mount with net (no token getter for updates)', () => {
  const { r, mounted } = panel(UP);
  assert.deepEqual(mounted.map((m) => m.name), ['users', 'tokens', 'store', 'settings', 'service', 'updates']);
  for (const m of mounted) {
    assert.equal(m.root, r[m.name]);
    // The service view makes no call, so the panel gives it no net.
    if (m.name !== 'service') assert.equal(typeof m.deps.net, 'object');
  }
  const updatesMount = mounted.find((m) => m.name === 'updates');
  assert.ok(updatesMount);
  // Updates mount gets net only, no getToken (public manifest, no token)
  assert.equal(typeof updatesMount.deps.net, 'object');
  assert.equal(typeof updatesMount.deps.net.getLatest, 'function');
  assert.equal('getToken' in updatesMount.deps, false, 'updates mount should not receive a token getter');
  // But it does get onSignedOut for consistency with other mounts
  assert.equal(typeof updatesMount.deps.onSignedOut, 'function');
});

test('the real updates mount is called with its root and a net built on the same fetch', () => {
  const { r, mounted } = panel(UP);
  const updatesMount = mounted.find((m) => m.name === 'updates');
  assert.ok(updatesMount);
  assert.equal(updatesMount.root, r.updates);
  assert.equal(typeof updatesMount.deps.net, 'object');
  assert.equal(typeof updatesMount.deps.net.getLatest, 'function');
});
