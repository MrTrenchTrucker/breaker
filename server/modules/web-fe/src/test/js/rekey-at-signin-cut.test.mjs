// The re-seal at sign-in, cut short or raced. Nothing is lost, the previous key stays held, and no upload follows a
// sign-out, another session or a page hide.
import test from 'node:test';
import assert from 'node:assert/strict';
import { MESSAGES } from '../../main/resources/web/js/web-session.js';
import {
  cutShort, openText, reply, sealRow, sessionOn, signIn,
} from './rekey-signin-fixtures.mjs';

function assertNothingLost(server) {
  for (const row of server.rows.values()) {
    if (row.deleted) continue;
    const dek = row.version === 2 ? server.newDek : server.oldDek;
    assert.equal(openText(dek, row), 'text of ' + row.id);
  }
}

async function assertStopped(server, session, result) {
  assert.equal(result.ok, false);
  assert.equal(session.signedIn(), false);
  assert.equal(session.dek(), null);
  assert.notEqual(server.account.prev, null);
  assertNothingLost(server);
}

async function finishesTheRest(server, rest) {
  server.fault = null;
  server.uploads.length = 0;
  const result = await signIn(sessionOn(server));
  assert.equal(result.ok, true, result.message);
  assert.deepEqual(server.uploads, rest);
  assert.equal(server.account.prev, null);
  assertNothingLost(server);
}

test('the network goes after one row: sign-in stops with its sentence and the next one does only the rest', async () => {
  const server = await cutShort();
  server.fault = (path, body) => {
    if (path === '/v1/sync' && body.client_id !== 'row-a') throw new Error('gone');
    return undefined;
  };
  const session = sessionOn(server);
  const result = await signIn(session);
  assert.equal(result.code, 'rekey_unfinished');
  assert.equal(result.message, MESSAGES.rekey_unfinished);
  assert.deepEqual(server.uploads, ['row-a', 'row-b'], 'no further row waits for a network that is gone');
  await assertStopped(server, session, result);
  await finishesTheRest(server, ['row-b', 'row-c']);
});

for (const [name, answer] of [
  ['a 401', () => reply(401, {})], ['a 403', () => reply(403, {})],
  ['a 429 whose waits are used up', () => reply(429, {}, { 'Retry-After': '1' })],
]) {
  test(name + ' on one upload stops the sign-in', async () => {
    const server = await cutShort();
    server.fault = (path, body) => (path === '/v1/sync' && body.client_id === 'row-b' ? answer() : undefined);
    const session = sessionOn(server);
    const result = await signIn(session);
    assert.equal(result.code, 'rekey_unfinished');
    await assertStopped(server, session, result);
    await finishesTheRest(server, ['row-b', 'row-c']);
  });
}

test('a list that cannot be read stops the sign-in', async () => {
  const server = await cutShort();
  server.fault = (path) => (path === '/v1/transcriptions' ? reply(503, {}) : undefined);
  const session = sessionOn(server);
  const result = await signIn(session);
  assert.equal(result.code, 'rekey_unfinished');
  await assertStopped(server, session, result);
  assert.deepEqual(server.uploads, []);
});

for (const [name, stop, code] of [
  ['signed out', (s) => s.end(), 'network'], ['hidden', (s) => s.suspend(), 'rekey_unfinished'],
]) {
  test('the page ' + name + ' in the middle: no upload after it, no session, the next sign-in finishes', async () => {
    const server = await cutShort();
    const session = sessionOn(server);
    server.fault = (path, body) => {
      if (path === '/v1/sync' && body.client_id === 'row-a') stop(session);
      return undefined;
    };
    const result = await signIn(session);
    assert.equal(result.code, code);
    assert.deepEqual(server.uploads, ['row-a']);
    await assertStopped(server, session, result);
    assert.ok(server.log.includes('/v1/auth/logout'));
    await finishesTheRest(server, ['row-b', 'row-c']);
  });
}

test('a sign-out while a retry waits: the row is not sent again', async () => {
  const server = await cutShort();
  let session;
  session = sessionOn(server, async () => session.end());
  server.fault = (path) => (path === '/v1/sync' ? reply(429, {}, { 'Retry-After': '1' }) : undefined);
  const result = await signIn(session);
  assert.deepEqual(server.uploads, ['row-a']);
  await assertStopped(server, session, result);
});

test('a sign-out in a long wait ends the wait within its first second', async () => {
  const server = await cutShort();
  const waits = [];
  const session = sessionOn(server, async (ms) => { waits.push(ms); session.end(); });
  server.fault = (path) => (path === '/v1/sync' ? reply(429, {}, { 'Retry-After': '60' }) : undefined);
  await signIn(session);
  assert.deepEqual(waits, [1000]);
  assert.deepEqual(server.uploads, ['row-a']);
});

// The most pages one sign-in reads.
const PAGE_CAP = 1000;

// Lists one row on each page, the ones at the lower version first, because a re-sealed row moves to the end. The
// order of a list is the one of its first page. Answers the function that starts a new list.
function onePageForEachRow(server) {
  let order = [];
  let page = 0;
  server.fault = (path) => {
    if (path !== '/v1/transcriptions') return undefined;
    if (page === 0) order = [...server.rows.values()].sort((a, b) => a.version - b.version);
    const row = order[page];
    page += 1;
    return reply(200, {
      items: [{ client_id: row.id, change: page, deleted: false, stored_at: row.storedAt, key_version: row.version, encrypted: row.encrypted }],
      more: page < order.length,
      next: '1-' + page + '-9',
    });
  };
  return () => { page = 0; server.uploads.length = 0; };
}

test('a list longer than the page cap: each sign-in moves the rows it can read, and the account is not locked', async () => {
  const ids = Array.from({ length: PAGE_CAP + 2 }, (_, i) => 'row-' + i);
  const server = await cutShort({ ids });
  const again = onePageForEachRow(server);
  const first = await signIn(sessionOn(server));
  assert.equal(first.code, 'rekey_unfinished');
  assert.equal(server.uploads.length, PAGE_CAP);
  assert.notEqual(server.account.prev, null);
  assertNothingLost(server);
  again();
  await signIn(sessionOn(server));
  assert.deepEqual(server.uploads, ids.slice(PAGE_CAP));
  assert.equal(server.account.prev, null);
  assertNothingLost(server);
  again();
  const last = await signIn(sessionOn(server));
  assert.equal(last.ok, true, last.message);
});

test('a list longer than the page cap with nothing left to move does not stop the sign-in', async () => {
  const ids = Array.from({ length: PAGE_CAP + 2 }, (_, i) => 'row-' + i);
  const server = await cutShort({ ids, broken: ids });
  onePageForEachRow(server);
  const session = sessionOn(server);
  const result = await signIn(session);
  assert.equal(result.ok, true, result.message);
  assert.equal(result.info.unreadable, PAGE_CAP);
  assert.deepEqual(server.uploads, []);
});

test('a previous key that does not open, and a list longer than the page cap: signed in, the rows it read are counted', async () => {
  const ids = Array.from({ length: PAGE_CAP + 2 }, (_, i) => 'row-' + i);
  const server = await cutShort({ ids });
  server.account.prev = Uint8Array.from(server.account.prev, (byte) => byte ^ 1);
  onePageForEachRow(server);
  const result = await signIn(sessionOn(server));
  assert.equal(result.ok, true, result.message);
  assert.equal(result.info.unreadable, PAGE_CAP);
  assert.deepEqual(server.uploads, []);
  assert.notEqual(server.account.prev, null);
});

test('a sign-out while the list is read: no upload at all', async () => {
  const server = await cutShort();
  const session = sessionOn(server);
  server.fault = (path) => {
    if (path === '/v1/transcriptions') session.end();
    return undefined;
  };
  const result = await signIn(session);
  assert.deepEqual(server.uploads, []);
  await assertStopped(server, session, result);
});

test('a phone re-seals and deletes between the list and the upload: nothing is written again or brought back', async () => {
  const server = await cutShort();
  let raced = false;
  server.fault = (path) => {
    if (path !== '/v1/sync' || raced) return undefined;
    raced = true;
    const row = server.rows.get('row-a');
    Object.assign(row, { version: 2, encrypted: sealRow(server.newDek, 'row-a', 2, 'text of row-a'), writes: 1 });
    server.rows.get('row-b').deleted = true;
    return undefined;
  };
  const result = await signIn(sessionOn(server));
  assert.equal(result.ok, true, result.message);
  assert.equal(server.rows.get('row-a').writes, 1);
  assert.equal(server.rows.get('row-b').writes, 0);
  assert.equal(server.rows.get('row-b').deleted, true);
  assert.equal(server.rows.get('row-c').writes, 1);
  assertNothingLost(server);
  assert.equal(server.account.prev, null);
});
