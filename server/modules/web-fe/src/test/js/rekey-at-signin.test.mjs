// A password change can leave rows sealed with the previous data key. The website sign-in re-seals them, then signs in.
import test from 'node:test';
import assert from 'node:assert/strict';
import { UNREADABLE } from '../../main/resources/web/js/transcriptions.js';
import { createTranscriptionsNet } from '../../main/resources/web/js/transcriptions-net.js';
import {
  NEW_TEXT, THIRD_TEXT, changePassword, cutShort, historyOf, makeServer, openText, sessionOn, signIn,
} from './rekey-signin-fixtures.mjs';

test('a change cut short before the rows: the next sign-in re-seals every row and the previous key is released', async () => {
  const server = await cutShort();
  const session = sessionOn(server);
  const result = await signIn(session);
  assert.equal(result.ok, true, result.message);
  assert.equal(result.info.unreadable, undefined);
  assert.equal(result.info.refused, undefined);
  for (const row of server.rows.values()) {
    assert.equal(row.version, 2);
    assert.equal(openText(server.newDek, row), 'text of ' + row.id);
  }
  assert.equal(server.account.prev, null);
});

test('a row that opens with no key does not block: the others are re-sealed, the number is told, History says so', async () => {
  const server = await cutShort({ broken: ['row-b'] });
  const session = sessionOn(server);
  const result = await signIn(session);
  assert.equal(result.ok, true, result.message);
  assert.equal(result.info.unreadable, 1);
  assert.equal(result.info.refused, undefined);
  assert.deepEqual(server.uploads, ['row-a', 'row-c']);
  assert.notEqual(server.account.prev, null);
  const history = await historyOf(server, session);
  assert.equal(history.get('row-b').text, UNREADABLE);
  assert.equal(history.get('row-a').text, 'text of row-a');
});

test('after the unreadable row is deleted the previous key is released and a second change goes through', async () => {
  const server = await cutShort({ broken: ['row-b'] });
  const session = sessionOn(server);
  await signIn(session);
  assert.equal(await changePassword(server, NEW_TEXT, THIRD_TEXT), 'held');
  await createTranscriptionsNet({ baseUrl: 'https://breaker.example', fetchFn: server.fetch })
    .deleteTranscription(session.getToken(), 'row-b');
  assert.equal(server.account.prev, null);
  assert.equal(await changePassword(server, NEW_TEXT, THIRD_TEXT), 'changed');
});

test('a previous key that does not open: signed in with no upload, every older row counted as unreadable', async () => {
  const server = await cutShort();
  server.account.prev = server.account.prev.map((byte, index) => (index === 40 ? byte ^ 1 : byte));
  const result = await signIn(sessionOn(server));
  assert.equal(result.ok, true, result.message);
  assert.equal(result.info.unreadable, 3);
  assert.deepEqual(server.uploads, []);
});

test('no previous key held: the sign-in makes exactly the requests of a plain sign-in', async () => {
  const server = await makeServer();
  server.account.prev = null;
  const session = sessionOn(server);
  const result = await session.signIn('sample.user', 'old sample phrase');
  assert.equal(result.ok, true, result.message);
  assert.deepEqual(server.log, ['/v1/auth/salt', '/v1/auth/login', '/v1/sync/pending-sealed']);
});
