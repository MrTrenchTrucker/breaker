import test from 'node:test';
import assert from 'node:assert/strict';
import { createTranscriptions } from '../../main/resources/web/js/transcriptions.js';
import { DEK } from './transcriptions-fixtures.mjs';

// Delete-all paths the main delete-all file does not reach: a 401 or 403 on the first
// DELETE, a 403 on a later DELETE, and a run with no token. The fakes match that file.

// A fake transcriptions-calls object that records every call it is given.
// net methods are plain functions: they are called as (token, ...) with no `this`.
function netOf(answers = {}) {
  const calls = [];
  const answer = (value, arg) => (typeof value === 'function' ? value(arg) : value);
  const net = {
    calls,
    listTranscriptions: async (token, since) => {
      calls.push({ op: 'list', token, since });
      return answer(answers.list, since) ?? { status: 200, body: { items: [], next: null, more: false } };
    },
    deleteTranscription: async (token, clientId) => {
      calls.push({ op: 'delete', token, clientId });
      return answer(answers.delete, clientId) ?? { status: 204, body: null };
    },
  };
  return net;
}

function flowOf({ net, getToken = () => 'tok-abc' }) {
  const messages = [];
  const signedOut = [];
  const render = {
    showRows: () => {},
    showMessage: (text) => { messages.push(text); },
    showSignedOut: () => { signedOut.push(undefined); },
  };
  const flow = createTranscriptions({ getToken, net, dek: DEK, format: (iso) => 'fmt:' + iso, render });
  return { flow, messages, signedOut };
}

// A one-page list of three live rows, ids row-000 to row-002.
function threeRowPage() {
  const items = Array.from({ length: 3 }, (_, i) => ({
    client_id: 'row-' + String(i).padStart(3, '0'),
    change: 1,
    deleted: false,
    key_version: 1,
    encrypted: '',
    stored_at: '2026-10-11T12:00:05.000Z',
  }));
  return { status: 200, body: { items, next: null, more: false } };
}

// The DELETE answers are taken from replies in order (index 0 is the first DELETE);
// any DELETE past the end of replies answers 204. The count of DELETEs is returned too.
function netWithDeletes(replies) {
  let deletesSeen = 0;
  const net = netOf({
    list: threeRowPage(),
    delete: () => {
      deletesSeen += 1;
      return { status: replies[deletesSeen - 1] ?? 204, body: null };
    },
  });
  return { net, deletes: () => deletesSeen };
}

// --- delete all: the answers that sign out --------------------------------------

test('deleteAll with 401 on the first DELETE signs out, shows no none_deleted message and sends no later DELETE', async () => {
  const { net, deletes } = netWithDeletes([401]);
  const { flow, messages, signedOut } = flowOf({ net });
  assert.equal(await flow.deleteAll(), 'signed_out');
  assert.equal(deletes(), 1, 'the 401 stops the run: no second DELETE');
  assert.equal(signedOut.length, 1, 'the view signs out');
  assert.deepEqual(messages, [], 'no none_deleted sentence');
  assert.equal(net.calls.filter((call) => call.op === 'list').length, 1, 'no reload after a sign-out');
});

test('deleteAll with 403 on the first DELETE signs out, shows no none_deleted message and sends no later DELETE', async () => {
  const { net, deletes } = netWithDeletes([403]);
  const { flow, messages, signedOut } = flowOf({ net });
  assert.equal(await flow.deleteAll(), 'signed_out');
  assert.equal(deletes(), 1, 'the 403 stops the run: no second DELETE');
  assert.equal(signedOut.length, 1, 'the view signs out');
  assert.deepEqual(messages, [], 'no none_deleted sentence');
  assert.equal(net.calls.filter((call) => call.op === 'list').length, 1, 'no reload after a sign-out');
});

test('deleteAll with 403 on a later DELETE, after one 204, signs out and does not report partial', async () => {
  const { net, deletes } = netWithDeletes([204, 403]);
  const { flow, messages, signedOut } = flowOf({ net });
  assert.equal(await flow.deleteAll(), 'signed_out');
  assert.equal(deletes(), 2, 'the 403 stops the run: no third DELETE');
  assert.equal(signedOut.length, 1, 'the view signs out');
  assert.deepEqual(messages, [], 'no partial sentence');
  assert.equal(net.calls.filter((call) => call.op === 'list').length, 1, 'no reload after a sign-out');
});

// --- delete all: no token ---------------------------------------------------------

test('deleteAll with no token signs out, reads no list and sends no DELETE', async () => {
  const net = netOf();
  const { flow, signedOut } = flowOf({ net, getToken: () => null });
  assert.equal(await flow.deleteAll(), 'signed_out');
  assert.equal(net.calls.length, 0, 'no list call and no DELETE');
  assert.equal(signedOut.length, 1, 'the view signs out');
});
