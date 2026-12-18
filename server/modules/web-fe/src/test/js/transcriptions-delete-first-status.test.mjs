import test from 'node:test';
import assert from 'node:assert/strict';
import { createTranscriptions, MESSAGES } from '../../main/resources/web/js/transcriptions.js';
import * as deleteModule from '../../main/resources/web/js/transcriptions-delete.js';
import { DEK } from './transcriptions-fixtures.mjs';

// Delete-all, the first DELETE: which server answer ends the run as a fact with no reload,
// and which answer may have landed on the server, so the list is read again. The flow is the
// real one. The net and render are fakes that log each list read, each DELETE, each drawn row
// count and each message, in order. A 4xx answer other than a sign-out is a fact. A dropped
// request and every 5xx answer may have landed.

// Read as a namespace so a missing export fails only the tests that use it, not the file.
const { DELETE_MESSAGES } = deleteModule;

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

// deletes(n) answers the n-th DELETE with a status number, or with 'network' for a dropped
// request, which the flow reports as status 0.
function runFirst({ lists, deletes }) {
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

function messagesOf(events) {
  return events.filter((event) => event.startsWith('msg:')).map((event) => event.slice(4));
}

// --- a 5xx on the first DELETE may have landed: reload, then the may-or-may-not words -----

const SERVER_ERRORS = [500, 502, 503, 504];

for (const status of SERVER_ERRORS) {
  test(`first DELETE ${status} with the rows gone ends as maybe_deleted, reloads once and shows the may-or-may-not words`, async () => {
    const { flow, events, counts } = runFirst({
      lists: listsOf(IDS, pageOf([])),
      deletes: () => status,
    });
    assert.equal(await flow.deleteAll(), 'maybe_deleted');
    assert.equal(counts.list, 2, 'the list is read, then reloaded once');
    assert.deepEqual(events.slice(-2), ['rows:0', 'msg:' + DELETE_MESSAGES.maybe_deleted]);
    assert.equal(messagesOf(events).includes(MESSAGES.none_deleted), false, 'the none-deleted sentence is not shown');
  });

  test(`first DELETE ${status} with the rows still listed ends as maybe_deleted, reloads once and shows the list-below words`, async () => {
    const { flow, events, counts } = runFirst({
      lists: listsOf(IDS),
      deletes: () => status,
    });
    assert.equal(await flow.deleteAll(), 'maybe_deleted');
    assert.equal(counts.list, 2, 'the list is read, then reloaded once');
    assert.deepEqual(events.slice(-2), ['rows:3', 'msg:' + DELETE_MESSAGES.maybe_deleted]);
    assert.equal(messagesOf(events).includes(MESSAGES.none_deleted), false, 'the none-deleted sentence is not shown');
  });

  test(`first DELETE ${status} with a failing reload ends as maybe_deleted_unlisted, clears the rows and shows the no-list words`, async () => {
    const { flow, events } = runFirst({
      lists: listsOf(IDS, { status: 500, body: null }),
      deletes: () => status,
    });
    assert.equal(await flow.deleteAll(), 'maybe_deleted_unlisted');
    assert.deepEqual(events.slice(-2), ['rows:0', 'msg:' + DELETE_MESSAGES.maybe_deleted_no_list]);
    assert.equal(messagesOf(events).includes(DELETE_MESSAGES.maybe_deleted), false, 'the listed sentence is not shown');
  });
}

// --- a 4xx on the first DELETE is a fact: none_deleted, no reload ----------------------

const CLIENT_ERRORS = [400, 404, 409, 429];

for (const status of CLIENT_ERRORS) {
  test(`first DELETE ${status} ends as none_deleted, shows the none-deleted sentence and makes no reload`, async () => {
    const { flow, events, counts } = runFirst({
      lists: listsOf(IDS),
      deletes: () => status,
    });
    assert.equal(await flow.deleteAll(), 'none_deleted');
    assert.equal(counts.delete, 1, 'the run stops at the first answer: no later DELETE');
    assert.equal(counts.list, 1, 'the initial pull only: no reload');
    assert.deepEqual(messagesOf(events), [MESSAGES.none_deleted]);
  });
}

// --- a status that is neither 4xx nor 5xx: it reloads, as every other answer does ---------------

test('first DELETE 302 ends as maybe_deleted and reloads once', async () => {
  const { flow, events, counts } = runFirst({
    lists: listsOf(IDS),
    deletes: () => 302,
  });
  assert.equal(await flow.deleteAll(), 'maybe_deleted');
  assert.equal(counts.list, 2, 'the list is read, then reloaded once');
  assert.deepEqual(events.slice(-2), ['rows:3', 'msg:' + DELETE_MESSAGES.maybe_deleted]);
});

// --- sign-out controls: unchanged ------------------------------------------------------

for (const status of [401, 403]) {
  test(`first DELETE ${status} signs out, makes no reload and shows no message (control)`, async () => {
    const { flow, events, counts } = runFirst({
      lists: listsOf(IDS),
      deletes: () => status,
    });
    assert.equal(await flow.deleteAll(), 'signed_out');
    assert.equal(counts.list, 1, 'no reload after a sign-out');
    assert.equal(events.includes('signed_out'), true, 'the view signs out');
    assert.deepEqual(messagesOf(events), [], 'no message from the run');
  });
}

// --- a stop after a 204 stays partial (control) ----------------------------------------

test('a 500 on the second DELETE after a 204 stays partial and reloads once (control)', async () => {
  const { flow, events, counts } = runFirst({
    lists: listsOf(IDS),
    deletes: (n) => (n === 2 ? 500 : 204),
  });
  assert.equal(await flow.deleteAll(), 'partial');
  assert.equal(counts.delete, 2, 'the run stops at the 500');
  assert.equal(counts.list, 2, 'the list is read, then reloaded once');
  assert.deepEqual(messagesOf(events), [MESSAGES.partial]);
});
