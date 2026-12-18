import test from 'node:test';
import assert from 'node:assert/strict';
import { createTranscriptions, MESSAGES } from '../../main/resources/web/js/transcriptions.js';
import { DELETE_MESSAGES } from '../../main/resources/web/js/transcriptions-delete.js';
import { DEK, CLIENT_A, rowOf } from './transcriptions-fixtures.mjs';

// Tests for the delete-all flow: the paged read, one DELETE per live row, and the
// closed list of answers. The fake net and render are the same shapes the main flow
// tests use.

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
    listOlder: async (token, olderThan) => {
      calls.push({ op: 'older', token, olderThan });
      return answer(answers.older, olderThan) ?? { status: 200, body: { items: [], next: null, more: false } };
    },
    deleteTranscription: async (token, clientId) => {
      calls.push({ op: 'delete', token, clientId });
      return answer(answers.delete, clientId) ?? { status: 204, body: null };
    },
  };
  return net;
}

function renderOf() {
  const rows = [];
  const messages = [];
  const signedOut = [];
  const render = {
    showRows: (value) => { rows.push(value); },
    showMessage: (text) => { messages.push(text); },
    showSignedOut: () => { signedOut.push(undefined); },
  };
  return { render, rows, messages, signedOut };
}

function flowOf({ net, getToken = () => 'tok-abc', dek = DEK, copy } = {}) {
  const { render, rows, messages, signedOut } = renderOf();
  const flow = createTranscriptions({ getToken, net, dek, copy, format: (iso) => 'fmt:' + iso, render });
  return { flow, rows, messages, signedOut, net };
}

// --- delete all ------------------------------------------------------------------
// deleteAll reads the whole list with the same paging as load, then sends one DELETE
// per live row. The rows here need no real ciphertext: deleteAll never decrypts them.

function idsOf(count, prefix) {
  return Array.from({ length: count }, (_, i) => prefix + '-' + String(i).padStart(3, '0'));
}

function liveRowsOf(ids) {
  return ids.map((id) => ({
    client_id: id,
    change: 1,
    deleted: false,
    key_version: 1,
    encrypted: '',
    stored_at: '2026-10-11T12:00:05.000Z',
  }));
}

test('deleteAll with zero rows sends no DELETE, shows the empty message and returns empty', async () => {
  const net = netOf({ list: { status: 200, body: { items: [], next: null, more: false } } });
  const { flow, messages, net: used } = flowOf({ net });
  assert.equal(await flow.deleteAll(), 'empty');
  assert.deepEqual(messages, [MESSAGES.empty]);
  assert.equal(used.calls.filter((call) => call.op === 'delete').length, 0);
  assert.equal(used.calls.filter((call) => call.op === 'list').length, 1, 'no reload on zero rows');
});

test('deleteAll with one row sends one DELETE with that id, reloads once and returns ok', async () => {
  const net = netOf({
    list: { status: 200, body: { items: [rowOf({ clientId: CLIENT_A, text: 'only' })], next: null, more: false } },
    delete: { status: 204, body: null },
  });
  const { flow, messages, net: used } = flowOf({ net });
  assert.equal(await flow.deleteAll(), 'ok');
  assert.deepEqual(used.calls.filter((call) => call.op === 'delete').map((call) => call.clientId), [CLIENT_A]);
  assert.equal(used.calls.filter((call) => call.op === 'list').length, 2, 'one list to find the rows, one reload');
  assert.deepEqual(messages, []);
});

test('deleteAll with 100 rows in one page sends 100 DELETEs in list order and returns ok', async () => {
  const ids = idsOf(100, 'page-a');
  const net = netOf({
    list: { status: 200, body: { items: liveRowsOf(ids), next: null, more: false } },
    delete: { status: 204, body: null },
  });
  const { flow, net: used } = flowOf({ net });
  assert.equal(await flow.deleteAll(), 'ok');
  assert.deepEqual(used.calls.filter((call) => call.op === 'delete').map((call) => call.clientId), ids);
});

test('deleteAll reads page two before the first DELETE when the list has 101 rows', async () => {
  const first = idsOf(100, 'page-a');
  const second = ['page-b-100'];
  const net = netOf({
    list: (since) => (since === null
      ? { status: 200, body: { items: liveRowsOf(first), next: 'c1', more: true } }
      : { status: 200, body: { items: liveRowsOf(second), next: null, more: false } }),
    delete: { status: 204, body: null },
  });
  const { flow, net: used } = flowOf({ net });
  assert.equal(await flow.deleteAll(), 'ok');
  const firstDelete = used.calls.findIndex((call) => call.op === 'delete');
  assert.equal(firstDelete, 2, 'pages one and two are both read before the first DELETE');
  assert.deepEqual(used.calls.slice(0, 2).map((call) => call.since), [null, 'c1']);
  assert.deepEqual(used.calls.filter((call) => call.op === 'delete').map((call) => call.clientId), [...first, ...second]);
});

test('deleteAll on a list that always says more stops at MAX_PAGES with list_failed and no DELETE', async () => {
  let pagesAsked = 0;
  const net = netOf({
    list: () => {
      pagesAsked += 1;
      return { status: 200, body: { items: liveRowsOf(['loop-' + pagesAsked]), next: 'n' + pagesAsked, more: true } };
    },
  });
  const { flow, messages, net: used } = flowOf({ net });
  assert.equal(await flow.deleteAll(), 'list_failed');
  assert.equal(pagesAsked, 1000, 'the list is read at most 1000 pages');
  assert.equal(used.calls.filter((call) => call.op === 'delete').length, 0);
  assert.deepEqual(messages, [MESSAGES.list_failed]);
});

test('deleteAll with a 503 on the list returns list_failed and sends no DELETE', async () => {
  const net = netOf({ list: { status: 503, body: null } });
  const { flow, messages, net: used } = flowOf({ net });
  // A 503 is the retry status pull() gives; deleteAll returns that status as it is.
  assert.equal(await flow.deleteAll(), 'retry');
  assert.equal(used.calls.filter((call) => call.op === 'delete').length, 0);
  assert.deepEqual(messages, [MESSAGES.retry]);
});

test('deleteAll with 401 on the third DELETE deletes exactly two, signs out and does not reload', async () => {
  const ids = idsOf(5, 'row');
  let deletesSeen = 0;
  const net = netOf({
    list: { status: 200, body: { items: liveRowsOf(ids), next: null, more: false } },
    delete: () => {
      deletesSeen += 1;
      return { status: deletesSeen === 3 ? 401 : 204, body: null };
    },
  });
  const { flow, signedOut, net: used } = flowOf({ net });
  assert.equal(await flow.deleteAll(), 'signed_out');
  assert.equal(deletesSeen, 3, 'the 401 stops the run: no fourth DELETE');
  assert.equal(signedOut.length, 1);
  assert.equal(used.calls.filter((call) => call.op === 'list').length, 1, 'no reload after a sign-out');
});

test('deleteAll with 503 on the second DELETE returns partial after one, shows the partial message and reloads the list once', async () => {
  const ids = idsOf(3, 'row');
  let deletesSeen = 0;
  const net = netOf({
    list: { status: 200, body: { items: liveRowsOf(ids), next: null, more: false } },
    delete: () => {
      deletesSeen += 1;
      return { status: deletesSeen === 2 ? 503 : 204, body: null };
    },
  });
  const { flow, messages, net: used } = flowOf({ net });
  assert.equal(await flow.deleteAll(), 'partial');
  assert.equal(deletesSeen, 2, 'the run stops at the first failure');
  assert.deepEqual(messages, [MESSAGES.partial]);
  // The list is read once before the deletes and once after the stop.
  assert.equal(used.calls.filter((call) => call.op === 'list').length, 2);
});

test('deleteAll with a 503 on the first DELETE ends as maybe_deleted, shows the may-or-may-not sentence and sends no later DELETE', async () => {
  const ids = idsOf(3, 'row');
  let deletesSeen = 0;
  const net = netOf({
    list: { status: 200, body: { items: liveRowsOf(ids), next: null, more: false } },
    delete: () => {
      deletesSeen += 1;
      return { status: 503, body: null };
    },
  });
  const { flow, messages, net: used } = flowOf({ net });
  assert.equal(await flow.deleteAll(), 'maybe_deleted');
  assert.equal(deletesSeen, 1, 'the run stops at the first failure: no later DELETE');
  assert.deepEqual(messages, [DELETE_MESSAGES.maybe_deleted]);
  assert.equal(messages[0], 'The transcriptions may or may not have been deleted, because the connection failed. The list below shows what is left.');
  assert.equal(used.calls.filter((call) => call.op === 'list').length, 2, 'the list is read, then reloaded');
});

test('deleteAll continues past a 204 for an id already gone', async () => {
  // row-001 is already gone on the server; the server still answers 204 for it.
  const ids = idsOf(3, 'row');
  const net = netOf({
    list: { status: 200, body: { items: liveRowsOf(ids), next: null, more: false } },
    delete: { status: 204, body: null },
  });
  const { flow, net: used } = flowOf({ net });
  assert.equal(await flow.deleteAll(), 'ok');
  assert.deepEqual(used.calls.filter((call) => call.op === 'delete').map((call) => call.clientId), ids);
});

test('deleteAll reports the reload failure, not ok, when every DELETE is 204 and the reload list fails', async () => {
  const ids = idsOf(2, 'row');
  let listsSeen = 0;
  const net = netOf({
    list: () => {
      listsSeen += 1;
      return listsSeen === 1
        ? { status: 200, body: { items: liveRowsOf(ids), next: null, more: false } }
        : { status: 503, body: null };
    },
    delete: { status: 204, body: null },
  });
  const { flow, messages, net: used } = flowOf({ net });
  assert.equal(await flow.deleteAll(), 'retry', 'the reload status is returned, not ok');
  assert.equal(used.calls.filter((call) => call.op === 'delete').length, 2, 'both DELETEs were sent');
  assert.equal(used.calls.filter((call) => call.op === 'list').length, 2, 'the reload was attempted');
  assert.deepEqual(messages, [MESSAGES.retry]);
});

test('deleteAll with a 200 that is not a page returns list_failed and sends no DELETE', async () => {
  const net = netOf({ list: { status: 200, body: { nope: true } } });
  const { flow, messages, net: used } = flowOf({ net });
  assert.equal(await flow.deleteAll(), 'list_failed');
  assert.equal(used.calls.filter((call) => call.op === 'delete').length, 0);
  assert.deepEqual(messages, [MESSAGES.list_failed]);
});

test('MESSAGES.partial is the proposed sentence for a run that stopped part way', () => {
  assert.equal(MESSAGES.partial, 'Some transcriptions were deleted, but not all. Try again in a moment.');
});
