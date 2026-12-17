import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createAdminUpdates, UPDATES_TEXTS } from '../../main/resources/web/js/admin-updates.js';
import { HEALTH_TEXTS } from '../../main/resources/web/js/admin-health.js';
import { ADMIN_SETTINGS_TEXTS } from '../../main/resources/web/js/admin-settings.js';

// A fake service-calls object that records every call it is given.
function netOf(answers = {}) {
  const calls = [];
  const make = (op) => async (...rest) => {
    calls.push({ op, args: rest });
    return answers[op] ?? { status: 200, body: { version: '1.0.0', version_code: 1, notes: 'Initial release' } };
  };
  return {
    calls,
    getLatest: make('getLatest'),
  };
}

function renderOf() {
  const messages = [];
  const render = {
    showMessage: (text) => { messages.push(text); },
    showBusy: (text) => { messages.push(text); },
    showResult: (versionLine, notes) => {
      messages.push(versionLine);
      if (notes.length > 0) {
        messages.push(UPDATES_TEXTS.result_notes + ' ' + notes);
      }
    },
  };
  return { render, messages };
}

// Token-free signature: createAdminUpdates({ net, render })
function flowOf(net, render) {
  return createAdminUpdates({ net, render });
}

// --- UPDATES_TEXTS frozen and exact words ---
test('UPDATES_TEXTS is frozen and holds the exact words from the ruling', () => {
  assert.equal(Object.isFrozen(UPDATES_TEXTS), true);
  assert.equal(UPDATES_TEXTS.heading, 'App updates');
  assert.equal(UPDATES_TEXTS.button, 'Check now');
  assert.equal(UPDATES_TEXTS.busy, 'Checking for an update.');
  assert.equal(UPDATES_TEXTS.result_version, 'Latest app version: <version> (build <version_code>).');
  assert.equal(UPDATES_TEXTS.result_notes, 'Release notes:');
  assert.equal(UPDATES_TEXTS.not_found, 'No app release is published on this server.');
  assert.equal(UPDATES_TEXTS.unavailable, 'The server is unavailable. Try again in a moment.');
  // network_failed, unknown_status, unreadable reused from admin-settings/admin-service
});

// --- check() flow ---

test('check: busy line first, then result with version and version_code', async () => {
  const net = netOf({ getLatest: { status: 200, body: { version: '1.2.3', version_code: 42, notes: '' } } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).check();
  assert.equal(outcome, 'ok');
  assert.equal(net.calls.length, 1);
  assert.equal(net.calls[0].op, 'getLatest');
  assert.equal(messages[0], UPDATES_TEXTS.busy);
  assert.match(messages[1], /Latest app version: 1\.2\.3 \(build 42\)\./);
});

test('check: when notes exist, shows Release notes: and the notes text', async () => {
  const net = netOf({ getLatest: { status: 200, body: { version: '1.2.3', version_code: 42, notes: 'Bug fixes and improvements' } } });
  const { render, messages } = renderOf();
  await flowOf(net, render).check();
  assert.match(messages[1], /Latest app version: 1\.2\.3 \(build 42\)\./);
  assert.equal(messages[2], UPDATES_TEXTS.result_notes + ' Bug fixes and improvements');
});

test('check: notes empty string shows result line and NO Release notes: line', async () => {
  const net = netOf({ getLatest: { status: 200, body: { version: '1.2.3', version_code: 42, notes: '' } } });
  const { render, messages } = renderOf();
  await flowOf(net, render).check();
  assert.match(messages[1], /Latest app version: 1\.2\.3 \(build 42\)\./);
  // Should NOT have a "Release notes:" line when notes is empty string
  const hasReleaseNotes = messages.some(m => m.startsWith('Release notes:'));
  assert.equal(hasReleaseNotes, false, 'empty notes should not produce a Release notes: line');
});

test('check: hostile string in version is ACCEPTED and drawn as literal text', async () => {
  const HOSTILE = '<img src=x onerror=alert(1)>';
  const net = netOf({ getLatest: { status: 200, body: { version: HOSTILE, version_code: 42, notes: 'x' } } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).check();
  assert.equal(outcome, 'ok', 'hostile version string is a non-empty string -> accepted');
  // The version appears in the result line as literal text
  assert.ok(messages[1].includes(HOSTILE), 'hostile version appears as literal text in result line');
});

test('check: version_code 0 is accepted (whole number >= 0)', async () => {
  const net = netOf({ getLatest: { status: 200, body: { version: '1.0.0', version_code: 0, notes: 'Initial' } } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).check();
  assert.equal(outcome, 'ok', 'version_code 0 should be accepted');
  assert.match(messages[1], /Latest app version: 1\.0\.0 \(build 0\)\./);
});

test('check: version_code -1 is refused as unreadable', async () => {
  const net = netOf({ getLatest: { status: 200, body: { version: '1.0.0', version_code: -1, notes: 'x' } } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).check();
  assert.equal(outcome, 'unreadable', 'version_code -1 should be unreadable');
  assert.equal(messages[1], HEALTH_TEXTS.unreadable);
});

test('check: 404 shows not_found sentence', async () => {
  const net = netOf({ getLatest: { status: 404, body: null } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).check();
  assert.equal(outcome, '404');
  assert.equal(messages[0], UPDATES_TEXTS.busy);
  assert.equal(messages[1], UPDATES_TEXTS.not_found);
});

test('check: 503 shows unavailable sentence', async () => {
  const net = netOf({ getLatest: { status: 503, body: null } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).check();
  assert.equal(outcome, '503');
  assert.equal(messages[0], UPDATES_TEXTS.busy);
  assert.equal(messages[1], UPDATES_TEXTS.unavailable);
});

test('check: other status (e.g., 500) shows unknown_status from admin-settings', async () => {
  const { ADMIN_SETTINGS_TEXTS } = await import('../../main/resources/web/js/admin-settings.js');
  const net = netOf({ getLatest: { status: 500, body: null } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).check();
  assert.equal(outcome, '500');
  assert.equal(messages[0], UPDATES_TEXTS.busy);
  assert.equal(messages[1], ADMIN_SETTINGS_TEXTS.unknown_status);
});

test('check: thrown fetch shows network_failed from admin-settings', async () => {
  const { ADMIN_SETTINGS_TEXTS } = await import('../../main/resources/web/js/admin-settings.js');
  const net = netOf();
  net.getLatest = async () => { throw new Error('down'); };
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).check();
  assert.equal(outcome, 'network');
  assert.equal(messages[0], UPDATES_TEXTS.busy);
  assert.equal(messages[1], ADMIN_SETTINGS_TEXTS.network_failed);
});

test('check: 200 with empty version string is unreadable', async () => {
  const net = netOf({ getLatest: { status: 200, body: { version: '', version_code: 42, notes: 'x' } } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).check();
  assert.equal(outcome, 'unreadable');
  assert.equal(messages[1], HEALTH_TEXTS.unreadable);
});

test('check: 200 with version_code as string is unreadable', async () => {
  const net = netOf({ getLatest: { status: 200, body: { version: '1.0.0', version_code: '42', notes: 'x' } } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).check();
  assert.equal(outcome, 'unreadable');
  assert.equal(messages[1], HEALTH_TEXTS.unreadable);
});

test('check: 200 with version_code as float is unreadable', async () => {
  const net = netOf({ getLatest: { status: 200, body: { version: '1.0.0', version_code: 42.5, notes: 'x' } } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).check();
  assert.equal(outcome, 'unreadable');
  assert.equal(messages[1], HEALTH_TEXTS.unreadable);
});

test('check: 200 with missing notes is unreadable', async () => {
  const net = netOf({ getLatest: { status: 200, body: { version: '1.0.0', version_code: 42 } } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).check();
  assert.equal(outcome, 'unreadable');
  assert.equal(messages[1], HEALTH_TEXTS.unreadable);
});

test('check: 200 with notes as array is unreadable', async () => {
  const net = netOf({ getLatest: { status: 200, body: { version: '1.0.0', version_code: 42, notes: ['x'] } } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).check();
  assert.equal(outcome, 'unreadable');
  assert.equal(messages[1], HEALTH_TEXTS.unreadable);
});

test('check: 200 with notes as null is unreadable', async () => {
  const net = netOf({ getLatest: { status: 200, body: { version: '1.0.0', version_code: 42, notes: null } } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).check();
  assert.equal(outcome, 'unreadable');
  assert.equal(messages[1], HEALTH_TEXTS.unreadable);
});

test('check: 200 with body as array is unreadable', async () => {
  const net = netOf({ getLatest: { status: 200, body: [] } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).check();
  assert.equal(outcome, 'unreadable');
  assert.equal(messages[1], HEALTH_TEXTS.unreadable);
});

test('check: 200 with body as null is unreadable', async () => {
  const net = netOf({ getLatest: { status: 200, body: null } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).check();
  assert.equal(outcome, 'unreadable');
  assert.equal(messages[1], HEALTH_TEXTS.unreadable);
});

test('admin-updates.js contains no DOM or storage tokens', () => {
  const source = readFileSync(new URL('../../main/resources/web/js/admin-updates.js', import.meta.url), 'utf8');
  for (const token of ['innerHTML', 'outerHTML', 'insertAdjacentHTML', 'localStorage', 'sessionStorage', 'document.cookie', 'window.confirm', 'console.']) {
    assert.equal(source.includes(token), false, 'forbidden token present: ' + token);
  }
});
