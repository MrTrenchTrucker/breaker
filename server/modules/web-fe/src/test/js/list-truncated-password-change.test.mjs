import test from 'node:test';
import assert from 'node:assert/strict';
import {
  createRowRekey,
  decodeRowFrame,
  encodeRowFrame,
} from '../../main/resources/web/js/password-change-rows.js';
import { isStrictBody } from '../../main/resources/web/js/conversion-encrypt.js';
import {
  DEK,
  OTHER_DEK,
  CLIENT_A,
  CLIENT_B,
  rowOf,
} from './transcriptions-fixtures.mjs';

// A page that says more is true but gives no usable next cursor is a truncated list. The row walk must
// answer list_failed for it, and it must do so before any row is uploaded.

// The next values that are not a usable cursor: missing, empty, a number and null.
const BROKEN_NEXT = [
  ['missing', undefined],
  ['empty', ''],
  ['a number', 7],
  ['null', null],
];

// A 200 answer whose body says more. The next key is left out of the body when next is undefined.
function truncatedPage(items, next) {
  const body = { items, more: true };
  if (next !== undefined) body.next = next;
  return { status: 200, body };
}

function resultOf(counts) {
  return { converted: 0, skipped: 0, failed: 0, listFailed: false, signedOut: false, ...counts };
}

// A rekey over pages keyed by the since cursor. The first page is keyed 'first'.
function rekeyWith(pages) {
  const events = [];
  const uploads = [];
  const rekey = createRowRekey({
    listPage: async (token, since) => {
      events.push({ op: 'list', since });
      return pages[since === null ? 'first' : since];
    },
    upload: async (clientId, keyVersion, encrypted) => {
      uploads.push({ clientId, keyVersion, encrypted });
      events.push({ op: 'upload', clientId });
      return 'CONFIRMED';
    },
    decodeFrame: decodeRowFrame,
    encodeFrame: encodeRowFrame,
    strict: isStrictBody,
  });
  return { rekey, events, uploads };
}

function runOf(rekey) {
  return rekey.run({
    token: 'tok-abc',
    oldDek: DEK,
    newDek: OTHER_DEK,
    oldVersion: 1,
    newVersion: 2,
  });
}

for (const [label, next] of BROKEN_NEXT) {
  test(`a page that says more with next ${label} is list_failed for run() and for preflight(), with no upload`, async () => {
    const row = rowOf({ clientId: CLIENT_A, keyVersion: 1, text: 'truncated row' });
    // A usable-looking page under the broken cursor's key: a walk that follows the cursor would reach it and upload its row.
    const followed = rowOf({ clientId: CLIENT_B, keyVersion: 1, text: 'followed row' });
    const pages = {
      first: truncatedPage([row], next),
      [String(next)]: { status: 200, body: { items: [followed], more: false } },
    };
    const forRun = rekeyWith(pages);
    assert.deepEqual(await runOf(forRun.rekey), resultOf({ listFailed: true }));
    assert.equal(forRun.uploads.length, 0, 'no upload when the walk fails');
    const forPreflight = rekeyWith(pages);
    assert.deepEqual(await forPreflight.rekey.preflight({ token: 'tok-abc' }), { status: 'list_failed' });
    assert.equal(forPreflight.uploads.length, 0, 'no upload from the preflight');
  });
}

test('a broken next on the second page fails the whole walk, so the row of the first page is not uploaded', async () => {
  const first = rowOf({ clientId: CLIENT_A, keyVersion: 1, text: 'page one' });
  const second = rowOf({ clientId: CLIENT_B, keyVersion: 1, text: 'page two' });
  const { rekey, events, uploads } = rekeyWith({
    first: truncatedPage([first], '7-1'),
    '7-1': truncatedPage([second], undefined),
  });
  assert.deepEqual(await runOf(rekey), resultOf({ listFailed: true }));
  assert.equal(uploads.length, 0, 'the walk ends before the first upload');
  assert.deepEqual(events.map((event) => event.op), ['list', 'list'], 'both pages are read, then the walk fails');
});

test('control: more false with no next is an ok walk, and its row is converted', async () => {
  const row = rowOf({ clientId: CLIENT_A, keyVersion: 1, text: 'whole list' });
  const { rekey, uploads } = rekeyWith({ first: { status: 200, body: { items: [row], more: false } } });
  assert.deepEqual(await runOf(rekey), resultOf({ converted: 1 }));
  assert.equal(uploads.length, 1);
  const again = rekeyWith({ first: { status: 200, body: { items: [row], more: false } } });
  assert.deepEqual(await again.rekey.preflight({ token: 'tok-abc' }), { status: 'ok' });
});

test('control: more true with a usable next follows to the next page, and both rows are converted', async () => {
  const first = rowOf({ clientId: CLIENT_A, keyVersion: 1, text: 'page one' });
  const second = rowOf({ clientId: CLIENT_B, keyVersion: 1, text: 'page two' });
  const { rekey, events } = rekeyWith({
    first: truncatedPage([first], '7-1'),
    '7-1': { status: 200, body: { items: [second], more: false } },
  });
  assert.deepEqual(await runOf(rekey), resultOf({ converted: 2 }));
  assert.deepEqual(events.filter((event) => event.op === 'list').map((event) => event.since), [null, '7-1']);
});

test('control: a list that always says more with a usable next still stops at the page cap as too_many', async () => {
  let listCalls = 0;
  const rekey = createRowRekey({
    listPage: async () => {
      listCalls += 1;
      return { status: 200, body: { items: [], more: true, next: 'more-' + listCalls } };
    },
    upload: async () => 'CONFIRMED',
    decodeFrame: decodeRowFrame,
    encodeFrame: encodeRowFrame,
    strict: isStrictBody,
  });
  assert.deepEqual(await rekey.preflight({ token: 'tok-abc' }), { status: 'too_many' });
  assert.equal(listCalls, 1000, 'the list is read up to the page cap and no further');
});
