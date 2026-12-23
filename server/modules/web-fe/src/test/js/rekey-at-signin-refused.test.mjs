// A good row the server refuses with an answer does not lock the account: it is counted apart, named and tried
// again. The second half holds the key handling of the step: every copy is wiped on every path.
import test from 'node:test';
import assert from 'node:assert/strict';
import * as wrap from '../../main/resources/web/js/password-change-wrap.js';
import { createRecordUpload } from '../../main/resources/web/js/conversion-upload.js';
import { cutShort, historyOf, openText, reply, sessionOn, signIn, stampOf } from './rekey-signin-fixtures.mjs';
import { DEK, OTHER_DEK } from './transcriptions-fixtures.mjs';

const REFUSED_TEXT = 'Could not be moved to the new password. It is not damaged, so do not delete it.';

for (const [status, sends] of [[400, 1], [409, 1], [413, 1], [503, 2], [404, 1], [422, 1], [200, 1]]) {
  test('a good row refused with ' + status + ' every time: signed in, named, warned about, tried again', async () => {
    const server = await cutShort();
    server.fault = (path, body) => (
      path === '/v1/sync' && body.client_id === 'row-b' ? reply(status, {}) : undefined);
    const session = sessionOn(server);
    const result = await signIn(session);
    assert.equal(result.ok, true, result.message);
    assert.deepEqual(result.info.refused, [{ id: 'row-b', storedAt: stampOf(1) }]);
    assert.equal(result.info.unreadable, undefined);
    assert.equal(server.uploads.filter((id) => id === 'row-b').length, sends);
    assert.equal(openText(server.newDek, server.rows.get('row-a')), 'text of row-a');
    assert.equal(openText(server.newDek, server.rows.get('row-c')), 'text of row-c');
    assert.equal(server.rows.get('row-b').deleted, false);
    assert.notEqual(server.account.prev, null);
    assert.equal((await historyOf(server, session)).get('row-b').text, REFUSED_TEXT);
    server.fault = null;
    server.uploads.length = 0;
    const next = await signIn(sessionOn(server));
    assert.equal(next.ok, true, next.message);
    assert.equal(next.info.refused, undefined);
    assert.deepEqual(server.uploads, ['row-b']);
    assert.equal(openText(server.newDek, server.rows.get('row-b')), 'text of row-b');
    assert.equal(server.account.prev, null);
  });
}

test('every row refused: signed in, each one named, none sent twice, the previous key stays held', async () => {
  const server = await cutShort();
  server.fault = (path) => (path === '/v1/sync' ? reply(404, {}) : undefined);
  const session = sessionOn(server);
  const result = await signIn(session);
  assert.equal(result.ok, true, result.message);
  assert.deepEqual(result.info.refused.map((row) => row.id), ['row-a', 'row-b', 'row-c']);
  assert.deepEqual(server.uploads, ['row-a', 'row-b', 'row-c']);
  assert.notEqual(server.account.prev, null);
  for (const row of (await historyOf(server, session)).values()) assert.equal(row.text, REFUSED_TEXT);
});

test('a server error that passes on the second try converts the row', async () => {
  const server = await cutShort();
  let failed = false;
  server.fault = (path) => {
    if (path !== '/v1/sync' || failed) return undefined;
    failed = true;
    return reply(500, {});
  };
  const result = await signIn(sessionOn(server));
  assert.equal(result.info.refused, undefined);
  assert.equal(server.account.prev, null);
});

test('the upload tells refusals apart only when asked', async () => {
  for (const [status, told] of [[400, 'REFUSED'], [409, 'REFUSED'], [413, 'REFUSED'], [404, 'REFUSED'],
    [405, 'REFUSED'], [408, 'REFUSED'], [415, 'REFUSED'], [422, 'REFUSED'], [200, 'REFUSED'], [302, 'REFUSED'],
    [500, 'SERVER_ERROR'], [503, 'SERVER_ERROR'], [401, 'FAILED'], [403, 'FAILED']]) {
    const options = { baseUrl: '', fetchFn: async () => reply(status, {}), getToken: () => 'token' };
    assert.equal(await createRecordUpload(options)('id', 2, 'frame'), 'FAILED');
    assert.equal(await createRecordUpload({ ...options, tellRefusals: true })('id', 2, 'frame'), told);
  }
  const lost = { baseUrl: '', fetchFn: async () => { throw new Error('gone'); }, getToken: () => 'token' };
  assert.equal(await createRecordUpload({ ...lost, tellRefusals: true })('id', 2, 'frame'), 'FAILED');
});

test('the previous key opens only at its version and under its new key', () => {
  const wrapped = wrap.wrapPrevious(OTHER_DEK, DEK, 1);
  assert.deepEqual(wrap.unwrapPrevious(OTHER_DEK, wrapped, 1), DEK);
  assert.equal(wrap.unwrapPrevious(OTHER_DEK, wrapped, 2), null);
  assert.equal(wrap.unwrapPrevious(DEK, wrapped, 1), null);
  assert.equal(wrap.unwrapPrevious(OTHER_DEK, null, 1), null);
  assert.equal(wrap.unwrapPrevious(OTHER_DEK, wrapped, 0), null);
});

const clean = { converted: 0, skipped: 0, failed: 0, listFailed: false, signedOut: false };
const zeroed = (bytes) => bytes.every((byte) => byte === 0);

for (const [name, run, outcome] of [
  ['a clean run', async () => clean, 'ok'],
  ['a list failure', async () => ({ ...clean, listFailed: true }), 'unfinished'],
  ['a signed-out list', async () => ({ ...clean, signedOut: true }), 'signed_out'],
  ['a throw', async () => { throw new Error('x'); }, 'unfinished'],
  ['an unsent row', async ({ onRow }) => { onRow({ done: 1, total: 1, outcome: 'unsent' }); return clean; }, 'unfinished'],
]) {
  test('the step wipes its own key copies and leaves the caller keys alone after ' + name, async () => {
    const dek = Uint8Array.from(OTHER_DEK);
    const seen = [];
    const step = wrap.createRekeyAtSignin({
      createRows: () => ({
        run: async (args) => {
          seen.push(args.oldDek, args.newDek);
          assert.deepEqual(args.oldDek, DEK);
          assert.deepEqual(args.newDek, OTHER_DEK);
          return run(args);
        },
      }),
    });
    const answer = await step.run({ token: 't', dek, keyVersion: 2, wrapped: wrap.wrapPrevious(OTHER_DEK, DEK, 1) });
    assert.equal(answer.outcome, outcome);
    assert.equal(seen.length, 2);
    assert.ok(seen.every(zeroed), 'a key copy is left');
    assert.notEqual(seen[1], dek);
    assert.deepEqual(dek, OTHER_DEK);
  });
}
