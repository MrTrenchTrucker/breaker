import test from 'node:test';
import assert from 'node:assert/strict';
import { createTranscriptions, MESSAGES } from '../../main/resources/web/js/transcriptions.js';
import { DEK, CLIENT_A, CLIENT_B, rowOf } from './transcriptions-fixtures.mjs';

// A page that says more is true but gives no usable next cursor is a truncated list. The list must
// answer list_failed for it: load() shows the list-failure words and draws no rows, and deleteAll()
// sends no DELETE.

// The next values that are not a usable cursor: missing, empty, a number and null.
const BROKEN_NEXT = [
  ['missing', undefined],
  ['empty', ''],
  ['a number', 7],
  ['null', null],
];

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

function textsOf(rows) {
  return rows[rows.length - 1].map((row) => row.text);
}

// A 200 answer with one row whose body says more. The next key is left out of the body when next is undefined.
function truncatedPage(text, next) {
  const body = { items: [rowOf({ clientId: CLIENT_A, text })], more: true };
  if (next !== undefined) body.next = next;
  return { status: 200, body };
}

for (const [label, next] of BROKEN_NEXT) {
  test(`load() on a page that says more with next ${label} answers list_failed, shows the list_failed words and draws no rows`, async () => {
    const net = netOf({ list: truncatedPage('truncated row', next) });
    const { flow, rows, messages } = flowOf({ net });
    assert.equal(await flow.load(), 'list_failed');
    assert.deepEqual(messages, [MESSAGES.list_failed]);
    assert.equal(rows.length, 0, 'no rows are drawn from a truncated list');
  });

  test(`deleteAll() on a page that says more with next ${label} answers list_failed and sends no DELETE`, async () => {
    const net = netOf({ list: truncatedPage('doomed row', next) });
    const { flow, messages, net: used } = flowOf({ net });
    assert.equal(await flow.deleteAll(), 'list_failed');
    assert.equal(used.calls.filter((call) => call.op === 'delete').length, 0, 'no DELETE from a truncated list');
    assert.deepEqual(messages, [MESSAGES.list_failed]);
  });
}

test('control: more false with no next stays ok and draws the row', async () => {
  const net = netOf({
    list: { status: 200, body: { items: [rowOf({ clientId: CLIENT_A, text: 'whole list' })], more: false } },
  });
  const { flow, rows, messages } = flowOf({ net });
  assert.equal(await flow.load(), 'ok');
  assert.deepEqual(textsOf(rows), ['whole list']);
  assert.deepEqual(messages, []);
});

test('control: more true with a usable next follows to the next page and draws both pages', async () => {
  const sinceSeen = [];
  const pages = {
    null: { status: 200, body: { items: [rowOf({ clientId: CLIENT_A, text: 'page one' })], more: true, next: '7-1' } },
    '7-1': { status: 200, body: { items: [rowOf({ clientId: CLIENT_B, text: 'page two' })], more: false } },
  };
  const net = netOf({});
  net.listTranscriptions = async (_token, since) => {
    sinceSeen.push(since);
    return pages[String(since)];
  };
  const { flow, rows } = flowOf({ net });
  assert.equal(await flow.load(), 'ok');
  assert.deepEqual(sinceSeen, [null, '7-1']);
  assert.deepEqual(textsOf(rows), ['page one', 'page two']);
});
