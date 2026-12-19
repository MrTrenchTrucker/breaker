import test from 'node:test';
import assert from 'node:assert/strict';
import { PANEL_MESSAGES, mountAdminPanel } from '../../main/resources/web/js/admin-panel.js';
import { mountAdminUsers } from '../../main/resources/web/js/admin-users-view.js';
import { mountAdminSettings } from '../../main/resources/web/js/admin-settings-view.js';
import { mountAdminService } from '../../main/resources/web/js/admin-service-view.js';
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
  const make = (name) => (root, deps) => { mounted.push({ name, root, deps }); return { setState() {} }; };
  return { mounted, mounts: { users: make('users'), tokens: make('tokens'), store: make('store'), settings: make('settings'), service: make('service'), updates: make('updates') } };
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

test('the users view receives the own-name getter the page gave the panel', () => {
  const { mounted } = panel(UP, { ownUsername: () => 'root' });
  const users = mounted.find((m) => m.name === 'users');
  assert.ok(users, 'no users view mount found');
  assert.equal(typeof users.deps.ownUsername, 'function', 'the users view gets the own-name getter');
  assert.equal(users.deps.ownUsername(), 'root');
});

const WHISPER_DOWN = reply(200, { services: [{ name: 'sync-api', up: true }, { name: 'whisper-server', up: false }] });

test('each admin view is mounted into its own root with the token getter', () => {
  const { r, mounted } = panel(UP);
  assert.deepEqual(mounted.map((m) => m.name), ['users', 'tokens', 'store', 'settings', 'service', 'updates']);
  for (const m of mounted) {
    assert.equal(m.root, r[m.name]);
    // The service view makes no call, so the panel gives it no net.
    if (m.name !== 'service') assert.equal(typeof m.deps.net, 'object');
  }
  // Updates mount does not get a token getter (public manifest, no token)
  const updatesMount = mounted.find((m) => m.name === 'updates');
  assert.ok(updatesMount);
  assert.equal('getToken' in updatesMount.deps, false, 'updates mount should not receive a token getter');
  // Other mounts get token getter
  for (const name of ['users', 'tokens', 'store', 'settings', 'service']) {
    const m = mounted.find((mm) => mm.name === name);
    assert.ok(m, name);
    assert.equal(m.deps.getToken(), TOKEN, name);
    assert.equal(typeof m.deps.onSignedOut, 'function', name);
  }
  assert.equal(mounted.find((m) => m.name === 'tokens').deps.format('x'), 'Fx');
});

test('every service up draws the all-up line', async () => {
  const { r, view, calls } = panel(UP);
  assert.equal(await view.refreshStatus(), 'up');
  assert.equal(allText(r.status), PANEL_MESSAGES.all_up);
  assert.equal(calls[0].url, '/v1/status');
  assert.equal(calls[0].init.headers.Authorization, 'Bearer ' + TOKEN);
});

test('a service down draws its line and hands the memory back', async () => {
  const { r, view, rec } = panel(WHISPER_DOWN);
  assert.equal(await view.refreshStatus(), 'down');
  assert.match(allText(r.status), new RegExp('^' + TRANSCRIPTION_DOWN + ' \\d\\d:\\d\\d\\.$'));
  assert.equal(rec.memory.length, 1);
  assert.equal(rec.memory[0].has('whisper-server'), true);
});

test('the memory passed in keeps the first time this browser saw the outage', async () => {
  const first = Date.UTC(2026, 11, 6, 8, 0);
  const { view, rec } = panel(WHISPER_DOWN, { memory: new Map([['whisper-server', first]]) });
  await view.refreshStatus();
  assert.equal(rec.memory[0].get('whisper-server'), first);
});

test('the server-down sentence is used for sync-api', async () => {
  const { r, view } = panel(reply(200, { services: [{ name: 'sync-api', up: false }] }));
  await view.refreshStatus();
  assert.ok(allText(r.status).startsWith(SERVER_DOWN));
});

test('a second refresh replaces the lines rather than adding to them', async () => {
  const { r, view } = panel(UP);
  await view.refreshStatus();
  await view.refreshStatus();
  assert.equal(r.status.children.length, 1);
});

test('a 401 or 403 is a dead session and draws nothing', async () => {
  for (const status of [401, 403]) {
    const { r, view, rec } = panel(reply(status, null));
    assert.equal(await view.refreshStatus(), 'signed_out');
    assert.equal(rec.signedOut, 1);
    assert.equal(r.status.children.length, 0);
  }
});

test('an answer that is not understood, or a rejected call, draws the unknown line', async () => {
  for (const answer of [reply(503, null), reply(200, { services: [] }), new Error('offline')]) {
    const { r, view, rec } = panel(answer);
    assert.equal(await view.refreshStatus(), 'unknown');
    assert.equal(allText(r.status), PANEL_MESSAGES.unknown);
    assert.equal(rec.memory.length, 0);
  }
});

test('with no token there is no call', async () => {
  const { view, calls } = panel(UP, { getToken: () => null });
  assert.equal(await view.refreshStatus(), 'signed_out');
  assert.equal(calls.length, 0);
});

test('a hostile service name is drawn as literal text', async () => {
  const name = 'x-onerror-alert';
  const { r, view } = panel(reply(200, { services: [{ name, up: false }] }));
  await view.refreshStatus();
  assert.ok(allText(r.status).startsWith(name + ' is down since'));
});

test('the real admin views mount into the panel without a throw', () => {
  const r = roots();
  const fetchFn = async () => reply(200, {});
  mountAdminPanel(r, { getToken: () => TOKEN, onSignedOut() {}, fetchFn, format: (x) => String(x), now: () => 0 });
  for (const name of ['users', 'tokens', 'store', 'settings', 'gitTag', 'service', 'updates']) assert.ok(r[name].children.length > 0, name);
});

test('the service mount is called with its root and a net built on the same fetch', () => {
  const { r, mounted } = panel(UP);
  const serviceMount = mounted.find((m) => m.name === 'service');
  assert.ok(serviceMount);
  assert.equal(serviceMount.root, r.service);
  // The service view reads settings and makes calls: the mount gets a net with getService, saveService, testService.
  assert.ok('net' in serviceMount.deps, 'service mount must receive a net');
  const net = serviceMount.deps.net;
  assert.ok(typeof net.getService === 'function');
  assert.ok(typeof net.saveService === 'function');
  assert.ok(typeof net.testService === 'function');
});

// The panel hands onSignedOut to the users and settings mounts, so a
// 401 inside either view drops the session. These drive a real 401 through the real
// view and assert the hand-over fired; removing the hand-over at admin-panel.js :31
// or :34 turns the matching test RED.

test('a 401 in the users view drops the session through the panel hand-over', async () => {
  const r = roots();
  // The mount-time loadUsers (GET) succeeds; the setRole (POST) answers 401.
  const fetchFn = async (url, init) => {
    if (url.includes('/v1/admin/users')) return reply(200, { users: [{ username: 'alice' }], truncated: false });
    if (init && init.method === 'POST' && url.includes('/v1/admin/roles')) return reply(401, null);
    return reply(200, {});
  };
  const rec = { signedOut: 0 };
  mountAdminPanel(r, {
    getToken: () => TOKEN,
    onSignedOut: () => { rec.signedOut += 1; },
    fetchFn,
    format: (x) => String(x),
    now: () => 0,
    mounts: { users: mountAdminUsers, tokens: () => {}, store: () => {}, settings: () => {}, service: () => {}, updates: () => {} },
  });
  // Wait for the mount-time loadUsers to complete.
  for (let i = 0; i < 30; i += 1) await Promise.resolve();
  r.users.children[0].value = 'alice';
  await r.users.children[1].click();              // make admin: opens the confirm
  await r.users.children[4].children[1].click();  // confirm: setRole answers 401
  assert.equal(rec.signedOut, 1);
});

test('a 401 in the settings view drops the session through the panel hand-over', async () => {
  const r = roots();
  // The mount-time load (GET) succeeds; a toggle (PUT) answers 401, so the sign-out
  // is driven by an awaited control change, not by the background load.
  const fetchFn = async (url, init) => {
    if (init && init.method === 'PUT') return reply(401, null);
    return reply(200, { enabled: true });
  };
  const rec = { signedOut: 0 };
  mountAdminPanel(r, {
    getToken: () => TOKEN,
    onSignedOut: () => { rec.signedOut += 1; },
    fetchFn,
    format: (x) => String(x),
    now: () => 0,
    mounts: { users: () => {}, tokens: () => {}, store: () => {}, settings: mountAdminSettings, service: () => {}, updates: () => {} },
  });
  for (let i = 0; i < 30; i += 1) await Promise.resolve();  // let the mount-time load finish
  // The row control is a toggle button, so a click replaces the checkbox change event.
  const control = r.settings.children[0].children[1];
  await control.click();  // toggle: setWrongPwLimit answers 401
  assert.equal(rec.signedOut, 1);
});
