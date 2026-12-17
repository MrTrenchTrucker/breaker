import test from 'node:test';
import assert from 'node:assert/strict';
import {
  createRowRekey,
  decodeRowFrame,
  encodeRowFrame,
} from '../../main/resources/web/js/password-change-rows.js';
import { createCipher } from '../../main/resources/web/js/aesgcm.js';
import { isStrictBody } from '../../main/resources/web/js/conversion-encrypt.js';
import {
  DEK,
  OTHER_DEK,
  CLIENT_A,
  CLIENT_B,
  aadFor,
  bodyOf,
  sealFrame,
  rowOf,
} from './transcriptions-fixtures.mjs';

// The old key is the fixture data key and the new key is the other fixture key.
const NEW_DEK = OTHER_DEK;
const CLIENT_C = ['0b7e3c51', '9a2d', '4c10', '8e6f', '5d4a3b2c1f09'].join('-');
const UTF8 = new TextDecoder('utf-8', { fatal: true });

function page(items, more = false, next = null) {
  return { status: 200, body: { items, more, next } };
}

// A tombstone: no encrypted field, the way the list gives a deleted record.
function deletedRow(clientId, keyVersion) {
  return { client_id: clientId, change: 9, deleted: true, key_version: keyVersion, stored_at: '2026-10-11T12:00:06.000Z' };
}

// A live row whose encrypted field is the given frame text.
function rawRow(clientId, keyVersion, encrypted) {
  return { client_id: clientId, change: 7, deleted: false, key_version: keyVersion, encrypted, stored_at: '2026-10-11T12:00:05.000Z' };
}

// A fake list. Pages are keyed by the since value; the first page is keyed 'first'.
function listOf(pages, events) {
  return async (token, since) => {
    events.push({ op: 'list', token, since });
    return pages[since === null ? 'first' : since];
  };
}

// A fake upload. Every call is recorded; it answers CONFIRMED unless a client id is named in answers.
function uploadOf(answers, events) {
  const calls = [];
  const upload = async (clientId, keyVersion, encrypted) => {
    calls.push({ clientId, keyVersion, encrypted });
    events.push({ op: 'upload', clientId });
    return answers[clientId] === undefined ? 'CONFIRMED' : answers[clientId];
  };
  return { upload, calls };
}

function rekeyOf({ pages = {}, answers = {} } = {}) {
  const events = [];
  const { upload, calls } = uploadOf(answers, events);
  const rekey = createRowRekey({
    listPage: listOf(pages, events),
    upload,
    decodeFrame: decodeRowFrame,
    encodeFrame: encodeRowFrame,
    strict: isStrictBody,
  });
  return { rekey, calls, events };
}

function runOf(rekey, overrides = {}) {
  return rekey.run({
    token: 'tok-abc',
    oldDek: DEK,
    newDek: NEW_DEK,
    oldVersion: 1,
    newVersion: 2,
    ...overrides,
  });
}

const EMPTY = { converted: 0, skipped: 0, failed: 0, listFailed: false, signedOut: false };

function resultOf(counts) {
  return { ...EMPTY, ...counts };
}

// The plaintext of an uploaded frame under a key and an AAD, or null when it will not open.
function openedText(encrypted, key, aad) {
  let plain = null;
  try {
    plain = createCipher(key).open(decodeRowFrame(encrypted), aad);
  } catch {
    return null;
  }
  return UTF8.decode(plain);
}

test('an old-version row is converted with one upload at the new version; a new-version row and a deleted row are skipped', async () => {
  const oldRow = rowOf({ clientId: CLIENT_A, keyVersion: 1, text: 'old one' });
  const newRow = rowOf({ clientId: CLIENT_B, keyVersion: 2, text: 'already new' });
  const { rekey, calls } = rekeyOf({ pages: { first: page([oldRow, newRow, deletedRow(CLIENT_C, 1)]) } });
  const result = await runOf(rekey);
  assert.deepEqual(result, resultOf({ converted: 1, skipped: 2 }));
  assert.equal(calls.length, 1, 'one upload, for the old-version row only');
  assert.equal(calls[0].clientId, CLIENT_A);
  assert.equal(calls[0].keyVersion, 2, 'the upload is at the new version');
  assert.equal(
    openedText(calls[0].encrypted, NEW_DEK, aadFor(CLIENT_A, 2)),
    bodyOf('old one'),
    'the uploaded frame opens under the new key and the new-version AAD',
  );
});

test('a row whose frame will not open fails, and the next row is still converted', async () => {
  const bad = rowOf({ clientId: CLIENT_A, keyVersion: 1, text: 'sealed for another id', aad: aadFor(CLIENT_B, 1) });
  const good = rowOf({ clientId: CLIENT_B, keyVersion: 1, text: 'good one' });
  const { rekey, calls } = rekeyOf({ pages: { first: page([bad, good]) } });
  const result = await runOf(rekey);
  assert.deepEqual(result, resultOf({ converted: 1, failed: 1 }));
  assert.deepEqual(calls.map((call) => call.clientId), [CLIENT_B]);
});

test('an upload that is not confirmed fails its row only: one failed, one converted', async () => {
  const first = rowOf({ clientId: CLIENT_A, keyVersion: 1, text: 'first' });
  const second = rowOf({ clientId: CLIENT_B, keyVersion: 1, text: 'second' });
  const { rekey, calls } = rekeyOf({ pages: { first: page([first, second]) }, answers: { [CLIENT_A]: 'FAILED' } });
  const result = await runOf(rekey);
  assert.deepEqual(result, resultOf({ converted: 1, failed: 1 }));
  assert.equal(calls.length, 2, 'both rows were uploaded, the second after the first failed');
});

test('the second page is requested before the first upload', async () => {
  const first = rowOf({ clientId: CLIENT_A, keyVersion: 1, text: 'page one' });
  const second = rowOf({ clientId: CLIENT_B, keyVersion: 1, text: 'page two' });
  const pages = {
    first: page([first], true, '7-1'),
    '7-1': page([second], false),
  };
  const { rekey, events } = rekeyOf({ pages });
  const result = await runOf(rekey);
  assert.deepEqual(result, resultOf({ converted: 2 }));
  assert.deepEqual(events.map((event) => event.op), ['list', 'list', 'upload', 'upload']);
  assert.equal(events[1].since, '7-1', 'the second page is asked with the next cursor');
});

test('a list answered 401 or 403 signs out and uploads nothing', async () => {
  const cases = [
    { first: { status: 401, body: null } },
    {
      first: page([rowOf({ clientId: CLIENT_A, keyVersion: 1, text: 'first' })], true, '7-1'),
      '7-1': { status: 403, body: null },
    },
  ];
  for (const pages of cases) {
    const { rekey, calls } = rekeyOf({ pages });
    const result = await runOf(rekey);
    assert.deepEqual(result, resultOf({ signedOut: true }));
    assert.equal(calls.length, 0, 'no upload after a signed-out list');
  }
});

test('a list that never ends stops at the page cap as listFailed, with zero uploads', async () => {
  const row = rowOf({ clientId: CLIENT_A, keyVersion: 1, text: 'never reached' });
  let listCalls = 0;
  let uploads = 0;
  const rekey = createRowRekey({
    listPage: async () => {
      listCalls += 1;
      return page([row], true, 'more-' + listCalls);
    },
    upload: async () => {
      uploads += 1;
      return 'CONFIRMED';
    },
    decodeFrame: decodeRowFrame,
    encodeFrame: encodeRowFrame,
    strict: isStrictBody,
  });
  const result = await runOf(rekey);
  assert.deepEqual(result, resultOf({ listFailed: true }));
  assert.equal(uploads, 0, 'no upload before the whole list is read');
  assert.equal(listCalls, 1000, 'the list is read up to the page cap and no further');
});

test('a row below the old version fails with no upload for it', async () => {
  const lower = rowOf({ clientId: CLIENT_A, keyVersion: 1, text: 'too old' });
  const current = rowOf({ clientId: CLIENT_B, keyVersion: 2, text: 'current' });
  const { rekey, calls } = rekeyOf({ pages: { first: page([lower, current]) } });
  const result = await runOf(rekey, { oldVersion: 2, newVersion: 3 });
  assert.deepEqual(result, resultOf({ converted: 1, failed: 1 }));
  assert.deepEqual(calls.map((call) => call.clientId), [CLIENT_B], 'no upload for the row below the old version');
});

test('the plaintext is wiped right after the seal and before the upload', async () => {
  const row = rowOf({ clientId: CLIENT_A, keyVersion: 1, text: 'wiped row' });
  const events = [];
  const wiped = [];
  const wipe = (bytes) => {
    events.push({ op: 'wipe' });
    wiped.push({ bytes, before: UTF8.decode(bytes) });
    bytes.fill(0);
  };
  const rekey = createRowRekey({
    listPage: listOf({ first: page([row]) }, events),
    upload: async (clientId) => {
      events.push({ op: 'upload', clientId });
      return 'CONFIRMED';
    },
    decodeFrame: decodeRowFrame,
    encodeFrame: encodeRowFrame,
    strict: isStrictBody,
  });
  const result = await runOf(rekey, { wipe });
  assert.deepEqual(result, resultOf({ converted: 1 }));
  assert.equal(wiped.length, 1, 'one plaintext, wiped once');
  assert.equal(wiped[0].before, bodyOf('wiped row'), 'the wipe saw the real plaintext, so the seal ran first');
  assert.deepEqual(events.map((event) => event.op), ['list', 'wipe', 'upload']);
  assert.equal(wiped[0].bytes.every((byte) => byte === 0), true, 'the plaintext is zero after the run');
});

test('a plaintext that is not an R1 body fails with no upload, and the next row still converts', async () => {
  const notBody = rawRow(CLIENT_A, 1, sealFrame('this is not a record body', aadFor(CLIENT_A, 1)));
  const good = rowOf({ clientId: CLIENT_B, keyVersion: 1, text: 'good one' });
  const { rekey, calls } = rekeyOf({ pages: { first: page([notBody, good]) } });
  const result = await runOf(rekey);
  assert.deepEqual(result, resultOf({ converted: 1, failed: 1 }));
  assert.deepEqual(calls.map((call) => call.clientId), [CLIENT_B]);
});

// A list of empty pages. endless: every page says there is more. Otherwise only the pages before the thousandth do.
function endlessRekey(endless = true) {
  let listCalls = 0;
  let uploads = 0;
  const rekey = createRowRekey({
    listPage: async () => {
      listCalls += 1;
      return page([], endless || listCalls < 1000, 'more-' + listCalls);
    },
    upload: async () => {
      uploads += 1;
      return 'CONFIRMED';
    },
    decodeFrame: decodeRowFrame,
    encodeFrame: encodeRowFrame,
    strict: isStrictBody,
  });
  return { rekey, listCalls: () => listCalls, uploads: () => uploads };
}

test('preflight answers ok for a short list, reads it with list calls only, and uploads nothing', async () => {
  const row = rowOf({ clientId: CLIENT_A, keyVersion: 1, text: 'listed only' });
  const { rekey, calls, events } = rekeyOf({ pages: { first: page([row], true, '7-1'), '7-1': page([row]) } });
  assert.deepEqual(await rekey.preflight({ token: 'tok-abc' }), { status: 'ok' });
  assert.equal(calls.length, 0, 'no upload from the preflight');
  assert.deepEqual(events.map((event) => event.op), ['list', 'list'], 'both pages are read, as run() reads them');
});

test('preflight answers too_many at the page cap, after exactly 1000 list calls, and uploads nothing', async () => {
  const { rekey, listCalls, uploads } = endlessRekey();
  assert.deepEqual(await rekey.preflight({ token: 'tok-abc' }), { status: 'too_many' });
  assert.equal(listCalls(), 1000, 'the list is read up to the page cap and no further');
  assert.equal(uploads(), 0, 'no upload from the preflight');
});

test('preflight answers ok when the thousandth page says there is no more', async () => {
  const { rekey, listCalls, uploads } = endlessRekey(false);
  assert.deepEqual(await rekey.preflight({ token: 'tok-abc' }), { status: 'ok' });
  assert.equal(listCalls(), 1000);
  assert.equal(uploads(), 0);
});

test('preflight answers signed_out for a list answered 401 and list_failed for a list answered 500, with no upload', async () => {
  const cases = [
    [{ first: { status: 401, body: null } }, 'signed_out'],
    [{ first: { status: 500, body: null } }, 'list_failed'],
  ];
  for (const [pages, status] of cases) {
    const { rekey, calls } = rekeyOf({ pages });
    assert.deepEqual(await rekey.preflight({ token: 'tok-abc' }), { status });
    assert.equal(calls.length, 0, 'no upload after a failed list');
  }
});

test('preflight with no token answers signed_out and makes no list call', async () => {
  const { rekey, events } = rekeyOf({ pages: { first: page([]) } });
  assert.deepEqual(await rekey.preflight({ token: '' }), { status: 'signed_out' });
  assert.equal(events.length, 0, 'no list call without a token');
});
