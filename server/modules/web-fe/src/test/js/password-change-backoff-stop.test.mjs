// Tests for the budget stop of the upload backoff. Once one wait would pass the total budget of a run, every later
// row answers FAILED at once, with no upload call, until reset. A row that uses up its attempts does not stop the
// run. The fake upload answers a script in call order and CONFIRMED after it, and records the client id of every
// call. The wait is a fake that records its argument, so no test waits in real time.
import test from 'node:test';
import assert from 'node:assert/strict';
import { createBackoffUpload, MAX_ATTEMPTS } from '../../main/resources/web/js/password-change-backoff.js';
import { createRowRekey, decodeRowFrame, encodeRowFrame } from '../../main/resources/web/js/password-change-rows.js';
import { isStrictBody } from '../../main/resources/web/js/conversion-encrypt.js';
import { DEK, OTHER_DEK, rowOf } from './transcriptions-fixtures.mjs';

const ENCRYPTED = 'c29tZS1mcmFtZQ==';
const KEY_VERSION = 2;
// Ten row client ids, the first row first.
const ROWS = Array.from({ length: 10 }, (_, i) => '5d1f0a7e-0000-4000-8000-' + String(i + 1).padStart(12, '0'));

// The rate-limited answer, in the frozen shape the record upload gives.
function rateLimited(retryAfter) {
  return Object.freeze({ outcome: 'RATE_LIMITED', retryAfter });
}

// A fake upload that answers the script in call order, then CONFIRMED.
function scriptedUpload(script) {
  const calls = [];
  let next = 0;
  const upload = async (clientId) => {
    calls.push(clientId);
    const answer = next < script.length ? script[next] : 'CONFIRMED';
    next += 1;
    return answer;
  };
  return { upload, calls };
}

// A fake wait that records each argument and does not wait.
function recordingWait() {
  const waits = [];
  const wait = async (ms) => { waits.push(ms); };
  return { wait, waits };
}

function callsFor(calls, clientId) {
  return calls.filter((id) => id === clientId).length;
}

// The first two rows each take four one-minute waits and then CONFIRMED, which spends eight minutes. The third row
// takes two more one-minute waits, which spends the whole ten-minute budget. Its next rate-limited answer would pass the budget, so
// the third row is refused there, and the stop begins.
const REFUSED_AT_THIRD_ROW = [
  ...Array(4).fill(rateLimited(60)), 'CONFIRMED',
  ...Array(4).fill(rateLimited(60)), 'CONFIRMED',
  rateLimited(60), rateLimited(60), rateLimited(60),
];

// Runs the given rows, in order, through one backoff, and answers the results in order.
async function runRows(backoff, ids) {
  const results = [];
  for (const id of ids) results.push(await backoff(id, KEY_VERSION, ENCRYPTED));
  return results;
}

test('after the budget is refused at the third row, the upload is not called for the fourth and fifth rows, which answer FAILED', async () => {
  const { upload, calls } = scriptedUpload(REFUSED_AT_THIRD_ROW);
  const { wait } = recordingWait();
  const backoff = createBackoffUpload({ upload, wait });
  const results = await runRows(backoff, ROWS.slice(0, 5));
  assert.deepEqual(results.slice(2), ['FAILED', 'FAILED', 'FAILED']);
  assert.equal(callsFor(calls, ROWS[2]), 3, 'the third row did not make its three calls');
  assert.equal(callsFor(calls, ROWS[3]), 0, 'the fourth row reached the upload');
  assert.equal(callsFor(calls, ROWS[4]), 0, 'the fifth row reached the upload');
});

test('rows before the refused row are unaffected: the first two rows are confirmed, each after four one-minute waits', async () => {
  const { upload, calls } = scriptedUpload(REFUSED_AT_THIRD_ROW);
  const { wait, waits } = recordingWait();
  const backoff = createBackoffUpload({ upload, wait });
  const results = await runRows(backoff, ROWS.slice(0, 2));
  assert.deepEqual(results, ['CONFIRMED', 'CONFIRMED']);
  assert.equal(callsFor(calls, ROWS[0]), 5);
  assert.equal(callsFor(calls, ROWS[1]), 5);
  assert.deepEqual(waits, Array(8).fill(60000));
  assert.deepEqual(await runRows(backoff, ROWS.slice(2, 3)), ['FAILED']);
  assert.equal(waits.length, 10, 'the third row did not wait its two one-minute waits before the refusal');
});

test('a row that uses up its attempts does not stop the run: the next row is still sent', async () => {
  const { upload, calls } = scriptedUpload([...Array(MAX_ATTEMPTS).fill(rateLimited(null)), 'CONFIRMED']);
  const { wait, waits } = recordingWait();
  const backoff = createBackoffUpload({ upload, wait });
  const results = await runRows(backoff, ROWS.slice(0, 2));
  assert.deepEqual(results, ['FAILED', 'CONFIRMED']);
  assert.equal(callsFor(calls, ROWS[0]), MAX_ATTEMPTS);
  assert.equal(callsFor(calls, ROWS[1]), 1, 'the row after the exhausted one is sent');
  assert.deepEqual(waits, [2000, 4000, 8000, 16000]);
});

test('reset() clears the stop: the row after a reset is sent again and is confirmed', async () => {
  const { upload, calls } = scriptedUpload(REFUSED_AT_THIRD_ROW);
  const { wait, waits } = recordingWait();
  const backoff = createBackoffUpload({ upload, wait });
  await runRows(backoff, ROWS.slice(0, 4));
  assert.equal(callsFor(calls, ROWS[3]), 0, 'the fourth row is not sent before the reset');
  backoff.reset();
  assert.equal(await backoff(ROWS[4], KEY_VERSION, ENCRYPTED), 'CONFIRMED');
  assert.equal(callsFor(calls, ROWS[4]), 1, 'the fifth row is sent after the reset');
  assert.equal(waits.length, 10, 'the row after the reset waited');
});

test('end to end through the row step: the budget spent at the third row sends nothing for the rest, which count as failed', async () => {
  const items = ROWS.map((clientId) => rowOf({ clientId, keyVersion: 1, text: 'sample row text' }));
  const { upload, calls } = scriptedUpload(REFUSED_AT_THIRD_ROW);
  const { wait, waits } = recordingWait();
  const rekey = createRowRekey({
    listPage: async () => ({ status: 200, body: { items, more: false, next: null } }),
    upload: createBackoffUpload({ upload, wait }),
    decodeFrame: decodeRowFrame,
    encodeFrame: encodeRowFrame,
    strict: isStrictBody,
  });
  const result = await rekey.run({ token: 'tok-abc', oldDek: DEK, newDek: OTHER_DEK, oldVersion: 1, newVersion: 2 });
  assert.equal(result.listFailed, false);
  assert.equal(result.converted, 2);
  assert.equal(result.failed, 8);
  assert.equal(calls.length, 13, 'no call is made for a row after the refusal');
  for (const clientId of ROWS.slice(3)) assert.equal(callsFor(calls, clientId), 0, clientId + ' reached the upload');
  assert.equal(waits.reduce((sum, ms) => sum + ms, 0), 600000);
});
