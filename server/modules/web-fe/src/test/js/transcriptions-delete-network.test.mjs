import test from 'node:test';
import assert from 'node:assert/strict';
import { createTranscriptions, MESSAGES } from '../../main/resources/web/js/transcriptions.js';
import * as deleteModule from '../../main/resources/web/js/transcriptions-delete.js';
import { DEK } from './transcriptions-fixtures.mjs';

// Read as a namespace so a missing export fails only the tests that use it, not the file.
const { DELETE_MESSAGES } = deleteModule;

// Delete-all when a DELETE is dropped or a server status stops the run. An event log
// records the list reads, the DELETEs, the rows drawn and the messages shown, so the
// order of those events can be asserted. A dropped request is a DELETE that throws,
// which the flow reports as status 0.

const STAMP = '2026-10-11T12:00:05.000Z';
const IDS = ['row-000', 'row-001', 'row-002'];

function rowFor(id) {
  return { client_id: id, change: 1, deleted: false, key_version: 1, encrypted: '', stored_at: STAMP };
}

function pageOf(ids) {
  return { status: 200, body: { items: ids.map(rowFor), next: null, more: false } };
}

// The first list call gives the rows; every later list call gives the later answer.
function listsOf(ids, later = pageOf(ids)) {
  return (call) => (call === 1 ? pageOf(ids) : later);
}

// deletes(n) answers the n-th DELETE with a status number, or with 'network' for a
// dropped request.
function runOf({ lists, deletes }) {
  const events = [];
  const counts = { list: 0, delete: 0 };
  const net = {
    listTranscriptions: async () => {
      counts.list += 1;
      events.push('list');
      return lists(counts.list);
    },
    listOlder: async () => ({ status: 200, body: { items: [], next: null, more: false } }),
    deleteTranscription: async (token, clientId) => {
      counts.delete += 1;
      events.push('delete:' + clientId);
      const answer = deletes(counts.delete);
      if (answer === 'network') throw new Error('connection dropped');
      return { status: answer, body: null };
    },
  };
  const render = {
    showRows: () => { events.push('rows'); },
    showMessage: (text) => { events.push('msg:' + text); },
    showSignedOut: () => { events.push('signed_out'); },
  };
  const flow = createTranscriptions({
    getToken: () => 'tok-abc',
    net,
    dek: DEK,
    format: (iso) => 'fmt:' + iso,
    render,
  });
  return { flow, events, counts };
}

function messagesOf(events) {
  return events.filter((event) => event.startsWith('msg:')).map((event) => event.slice(4));
}

// --- a dropped first DELETE ---------------------------------------------------------

test('deleteAll with a dropped first DELETE reloads the list, draws the rows, then shows the maybe-deleted words', async () => {
  const { flow, events, counts } = runOf({
    lists: listsOf(IDS),
    deletes: () => 'network',
  });
  assert.equal(await flow.deleteAll(), 'maybe_deleted');
  assert.equal(counts.delete, 1, 'only the first DELETE is sent');
  assert.deepEqual(events, [
    'list',
    'delete:row-000',
    'list',
    'rows',
    'msg:' + DELETE_MESSAGES.maybe_deleted,
  ]);
});

test('deleteAll with a dropped first DELETE and a failed reload shows the no-list words, not the list-below words', async () => {
  const { flow, events } = runOfCounting({
    lists: listsOf(IDS, { status: 500, body: null }),
    deletes: () => 'network',
  });
  assert.equal(await flow.deleteAll(), 'maybe_deleted_unlisted');
  const drawn = events.filter((event) => event.startsWith('rows:'));
  assert.equal(drawn.length > 0, true, 'the clearing draw is made');
  assert.equal(drawn.some((event) => event !== 'rows:0'), false, 'every draw of the run is an empty draw');
  const shown = messagesOf(events);
  assert.equal(shown[shown.length - 1], DELETE_MESSAGES.maybe_deleted_no_list);
  assert.equal(shown.some((text) => text.includes('list below')), false, 'no message says list below');
});

test('deleteAll with a 500 on the first DELETE ends as maybe_deleted and reloads the list', async () => {
  const { flow, events, counts } = runOf({
    lists: listsOf(IDS),
    deletes: () => 500,
  });
  assert.equal(await flow.deleteAll(), 'maybe_deleted');
  assert.equal(counts.list, 2, 'the list is read, then reloaded');
  assert.deepEqual(messagesOf(events), [DELETE_MESSAGES.maybe_deleted]);
});

test('the maybe-deleted words say may or may not and never say could not be deleted', () => {
  for (const text of [DELETE_MESSAGES.maybe_deleted, DELETE_MESSAGES.maybe_deleted_no_list]) {
    assert.equal(text.includes('may or may not'), true, text);
    assert.equal(text.includes('could not be deleted'), false, text);
  }
});

test('deleteAll with a dropped first DELETE and a 401 on the reload signs out with no maybe-deleted words', async () => {
  const { flow, events } = runOf({
    lists: listsOf(IDS, { status: 401, body: null }),
    deletes: () => 'network',
  });
  assert.equal(await flow.deleteAll(), 'signed_out');
  assert.equal(events.includes('signed_out'), true, 'the view signs out');
  assert.deepEqual(messagesOf(events), [], 'no message from the run');
});

// --- a stop after at least one 204 -------------------------------------------------

test('deleteAll with a dropped DELETE after earlier 204 answers reloads the list and shows partial after the rows', async () => {
  const { flow, events, counts } = runOf({
    lists: listsOf(IDS),
    deletes: (n) => (n === 3 ? 'network' : 204),
  });
  assert.equal(await flow.deleteAll(), 'partial');
  assert.equal(counts.delete, 3, 'the DELETE that dropped is the last one sent');
  assert.equal(counts.list, 2, 'the list is read, then reloaded');
  assert.deepEqual(events.slice(-3), ['list', 'rows', 'msg:' + MESSAGES.partial]);
  assert.deepEqual(messagesOf(events), [MESSAGES.partial]);
});

test('deleteAll with a dropped DELETE after earlier 204 answers and a failed reload shows the partial no-list words', async () => {
  const { flow, events } = runOf({
    lists: listsOf(IDS, { status: 500, body: null }),
    deletes: (n) => (n === 3 ? 'network' : 204),
  });
  assert.equal(await flow.deleteAll(), 'partial_unlisted');
  const shown = messagesOf(events);
  assert.equal(shown[shown.length - 1], DELETE_MESSAGES.partial_no_list);
  assert.equal(shown.includes(MESSAGES.partial), false, 'the partial sentence is not shown');
});

test('deleteAll with a 503 on the second DELETE reloads the list and shows partial after the rows are drawn', async () => {
  const { flow, events } = runOf({
    lists: listsOf(IDS),
    deletes: (n) => (n === 2 ? 503 : 204),
  });
  assert.equal(await flow.deleteAll(), 'partial');
  assert.deepEqual(events, [
    'list',
    'delete:row-000',
    'delete:row-001',
    'list',
    'rows',
    'msg:' + MESSAGES.partial,
  ]);
});

test('deleteAll with a 401 on a later DELETE signs out with no reload and no partial words', async () => {
  const { flow, events, counts } = runOf({
    lists: listsOf(IDS),
    deletes: (n) => (n === 3 ? 401 : 204),
  });
  assert.equal(await flow.deleteAll(), 'signed_out');
  assert.equal(counts.list, 1, 'no reload after a sign-out');
  assert.equal(events.includes('signed_out'), true, 'the view signs out');
  assert.deepEqual(messagesOf(events), [], 'no partial sentence');
});

test('deleteAll with a 401 on the reload after a partial stop signs out with no partial words', async () => {
  const { flow, events } = runOf({
    lists: listsOf(IDS, { status: 401, body: null }),
    deletes: (n) => (n === 2 ? 503 : 204),
  });
  assert.equal(await flow.deleteAll(), 'signed_out');
  assert.deepEqual(events, [
    'list',
    'delete:row-000',
    'delete:row-001',
    'list',
    'signed_out',
  ]);
  assert.deepEqual(messagesOf(events), [], 'no partial sentence after a sign-out');
});

// --- the run that deleted every row -------------------------------------------------

test('deleteAll with every DELETE at 204 reloads the list and shows no delete-all words', async () => {
  const { flow, events, counts } = runOf({
    lists: listsOf(IDS),
    deletes: () => 204,
  });
  assert.equal(await flow.deleteAll(), 'ok');
  assert.equal(counts.list, 2, 'the list is read, then reloaded');
  assert.deepEqual(messagesOf(events), []);
});

// --- a stop whose reload does not list the rows -------------------------------------
// Like runOf, but each draw logs how many rows it is given, so the clearing draw and its
// order against the message can be asserted.

function runOfCounting({ lists, deletes }) {
  const events = [];
  const counts = { list: 0, delete: 0 };
  const net = {
    listTranscriptions: async () => {
      counts.list += 1;
      events.push('list');
      return lists(counts.list);
    },
    listOlder: async () => ({ status: 200, body: { items: [], next: null, more: false } }),
    deleteTranscription: async (token, clientId) => {
      counts.delete += 1;
      events.push('delete:' + clientId);
      const answer = deletes(counts.delete);
      if (answer === 'network') throw new Error('connection dropped');
      return { status: answer, body: null };
    },
  };
  const render = {
    showRows: (rows) => { events.push('rows:' + rows.length); },
    showMessage: (text) => { events.push('msg:' + text); },
    showSignedOut: () => { events.push('signed_out'); },
  };
  const flow = createTranscriptions({
    getToken: () => 'tok-abc',
    net,
    dek: DEK,
    format: (iso) => 'fmt:' + iso,
    render,
  });
  return { flow, events, counts };
}

test('deleteAll with a dropped first DELETE and a failed reload answers maybe_deleted_unlisted, clears the rows, then shows the no-list words', async () => {
  const { flow, events } = runOfCounting({
    lists: listsOf(IDS, { status: 500, body: null }),
    deletes: () => 'network',
  });
  assert.equal(await flow.deleteAll(), 'maybe_deleted_unlisted');
  assert.deepEqual(events.slice(-2), ['rows:0', 'msg:' + DELETE_MESSAGES.maybe_deleted_no_list]);
  assert.equal(messagesOf(events).includes(DELETE_MESSAGES.maybe_deleted), false, 'the listed sentence is not shown');
});

test('deleteAll with a 204 then a 503 and a failed reload answers partial_unlisted, clears the rows, then shows the partial no-list words', async () => {
  const { flow, events } = runOfCounting({
    lists: listsOf(IDS, { status: 500, body: null }),
    deletes: (n) => (n === 1 ? 204 : 503),
  });
  assert.equal(await flow.deleteAll(), 'partial_unlisted');
  assert.deepEqual(events.slice(-2), ['rows:0', 'msg:' + DELETE_MESSAGES.partial_no_list]);
  assert.equal(messagesOf(events).includes(MESSAGES.partial), false, 'the listed sentence is not shown');
});
