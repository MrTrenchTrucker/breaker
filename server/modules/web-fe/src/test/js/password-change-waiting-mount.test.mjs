// The password change on the settings page with waiting agent results: the mounted form, the real modules, real
// keys and sealed boxes, and a fake server that holds the copies and the rows. Each copy that can be saved becomes a
// history row, and a fault that can pass stops the change.
import test from 'node:test';
import assert from 'node:assert/strict';
import { MESSAGES as WORDS } from '../../main/resources/web/js/password-change-words.js';
import {
  TOKEN, UNSAVED_SENTENCE, WRONG_TEXT, createServer, idOf,
} from './password-change-waiting-fixtures.mjs';
import { ANYWAY, bodyOfBytes, changeThroughForm, otherKey, refusedWith } from './password-change-waiting-form.mjs';

function assertNothingChanged(server, ui, copies) {
  assert.equal(server.changes.length, 0, 'a change request went out');
  assert.equal(server.pending.size, copies, 'the server does not hold the waiting copies');
  assert.equal(ui.status, UNSAVED_SENTENCE);
  assert.equal(ui.lost.length, 0);
}

test('a waiting copy survives a password change as a history row that opens under the new key', async () => {
  const server = await createServer();
  const id = server.addCopy(1, { text: 'kept words' });
  const ui = await changeThroughForm(server);
  assert.equal(server.changes.length, 1);
  assert.ok(server.rows.has(id), 'the waiting copy is gone and no history row holds it');
  assert.equal(await server.textUnderNewKey(id), 'kept words');
  assert.equal(server.pending.size, 0);
  assert.deepEqual(ui.lost, [0]);
});

for (const [name, set] of [
  ['the list answers unavailable', (s) => { s.listStatus = 503; }],
  ['the list request throws', (s) => { s.listThrows = true; }],
  ['the list is not an array', (s) => { s.listBody = { items: [] }; }],
]) {
  test('when ' + name + ' no change request is sent and the copy stays', async () => {
    const server = await createServer();
    server.addCopy(1);
    set(server);
    const ui = await changeThroughForm(server);
    assertNothingChanged(server, ui, 1);
  });
}

test('with no waiting copy the only extra request is the list, and there is no second sign-in', async () => {
  const server = await createServer();
  await changeThroughForm(server);
  assert.deepEqual(server.events, ['list', 'change']);
});

test('a body of exactly the size limit is saved, with no question', async () => {
  const server = await createServer();
  const id = server.addCopy(1, { body: bodyOfBytes(524288) });
  const ui = await changeThroughForm(server);
  assert.equal(server.changes.length, 1);
  assert.ok(server.rows.has(id));
  assert.deepEqual(ui.lost, [0]);
});

for (const status of [401, 403, 404, 409, 422, 429, 500, 502, 503]) {
  test('an upload answered ' + status + ' stops the change with no question', async () => {
    const server = await createServer();
    server.addCopy(1);
    refusedWith(status)(server);
    const ui = await changeThroughForm(server);
    assert.equal(server.changes.length, 0, 'a change request went out');
    assert.ok(server.pending.has(idOf(2)), 'the refused copy is gone');
    assert.equal(ui.status, UNSAVED_SENTENCE);
    assert.equal(ui.find(ANYWAY), undefined);
  });
}

test('a stopping fault wins over a copy that can never be saved', async () => {
  const server = await createServer();
  otherKey(server);
  server.refuseUpload.add(server.addCopy(3));
  const ui = await changeThroughForm(server);
  assertNothingChanged(server, ui, 2);
});

test('many waiting copies are all converted', async () => {
  const server = await createServer();
  for (let n = 1; n <= 60; n += 1) server.addCopy(n);
  const ui = await changeThroughForm(server);
  assert.equal(server.changes.length, 1);
  assert.equal(server.rows.size, 60);
  assert.equal(await server.textUnderNewKey(idOf(60)), 'agent result 60');
  assert.deepEqual(ui.lost, [0]);
});

test('the order is list, sign-in, sign-out of the extra session, upload, change', async () => {
  const server = await createServer();
  server.addCopy(1);
  await changeThroughForm(server);
  // The row step after the change uploads again, so only the events up to the change are compared.
  assert.deepEqual(server.events.slice(0, server.events.indexOf('change') + 1),
    ['list', 'login', 'logout extra session text', 'upload ' + TOKEN, 'change']);
  assert.deepEqual(server.loggedOut, ['extra session text']);
});

test('the list, the extra sign-in and its sign-out each end at the request timeout', async () => {
  const server = await createServer();
  server.addCopy(1);
  const signals = new Map();
  const inner = server.fetch;
  server.fetch = (url, init) => {
    const path = new URL(url, 'https://breaker.example').pathname;
    if (!signals.has(path)) signals.set(path, init.signal instanceof AbortSignal);
    return inner(url, init);
  };
  await changeThroughForm(server);
  for (const path of ['/v1/sync/pending-sealed', '/v1/auth/login', '/v1/auth/logout']) {
    assert.equal(signals.get(path), true, path + ' has no timeout');
  }
});

test('a copy that arrives after the list and before the change is deleted by the change', async () => {
  const server = await createServer();
  server.addCopy(1);
  server.onUpload = () => {
    server.onUpload = null;
    server.addCopy(2);
  };
  await changeThroughForm(server);
  assert.equal(server.changes.length, 1);
  assert.equal(server.rows.has(idOf(2)), false, 'the late copy has a row');
  assert.equal(server.pending.size, 0, 'the late copy is waiting after the change');
});

test('a wrong password with copies waiting is one wrong try and no change request', async () => {
  const server = await createServer();
  server.addCopy(1);
  const ui = await changeThroughForm(server, { current: WRONG_TEXT });
  assert.equal(ui.status, WORDS.wrong_password);
  assert.equal(server.tries, 1);
  assert.equal(server.changes.length, 0);
  assert.equal(server.pending.size, 1);
});

for (const [status, outcome] of [[423, 'locked'], [429, 'rate_limited']]) {
  test('a sign-in answered ' + status + ' with copies waiting shows ' + outcome, async () => {
    const server = await createServer();
    server.addCopy(1);
    server.loginStatus = status;
    const ui = await changeThroughForm(server);
    assert.equal(ui.status, WORDS[outcome]);
    assert.equal(server.changes.length, 0);
  });
}
