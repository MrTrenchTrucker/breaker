import test from 'node:test';
import assert from 'node:assert/strict';
import { PANEL_MESSAGES, mountAdminPanel } from '../../main/resources/web/js/admin-panel.js';
import { SERVER_DOWN, TRANSCRIPTION_DOWN } from '../../main/resources/web/js/status-banner.js';
import { allText, fakeDocument, fakeElement } from './site-dom-fixtures.mjs';

globalThis.document = fakeDocument();

const TOKEN = 'admin session sample';

function roots() {
  return {
    status: fakeElement('div'), users: fakeElement('div'), tokens: fakeElement('div'),
    store: fakeElement('div'), settings: fakeElement('div'),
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
  return { mounted, mounts: { users: make('users'), tokens: make('tokens'), store: make('store'), settings: make('settings') } };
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
const WHISPER_DOWN = reply(200, { services: [{ name: 'sync-api', up: true }, { name: 'whisper-server', up: false }] });

test('each admin view is mounted into its own root with the token getter', () => {
  const { r, mounted } = panel(UP);
  assert.deepEqual(mounted.map((m) => m.name), ['users', 'tokens', 'store', 'settings']);
  for (const m of mounted) {
    assert.equal(m.root, r[m.name]);
    assert.equal(m.deps.getToken(), TOKEN);
    assert.equal(typeof m.deps.net, 'object');
  }
  assert.equal(typeof mounted.find((m) => m.name === 'tokens').deps.onSignedOut, 'function');
  assert.equal(mounted.find((m) => m.name === 'tokens').deps.format('x'), 'Fx');
  assert.equal(typeof mounted.find((m) => m.name === 'store').deps.onSignedOut, 'function');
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
  for (const name of ['users', 'tokens', 'store', 'settings']) assert.ok(r[name].children.length > 0, name);
});
