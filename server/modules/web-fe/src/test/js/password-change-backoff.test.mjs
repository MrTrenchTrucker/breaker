// Tests for the upload backoff. A rate-limited answer is retried after a wait, within a bounded number of
// attempts per row and a bounded total wait per run. The wait is a fake that records its argument, so no test
// waits in real time. Every other answer is returned after one call, unchanged.
import test from 'node:test';
import assert from 'node:assert/strict';
import {
  MAX_ATTEMPTS,
  MAX_WAIT_SECONDS,
  TOTAL_WAIT_BUDGET_SECONDS,
  SCHEDULE_SECONDS,
  createBackoffUpload,
} from '../../main/resources/web/js/password-change-backoff.js';

const CLIENT = 'client-one';
const KEY_VERSION = 2;
const ENCRYPTED = 'c29tZS1mcmFtZQ==';

// The rate-limited answer, in the frozen shape the record upload gives.
function rateLimited(retryAfter) {
  return Object.freeze({ outcome: 'RATE_LIMITED', retryAfter });
}

// A fake wait that records each argument and does not wait.
function recordingWait() {
  const waits = [];
  const wait = async (ms) => { waits.push(ms); };
  return { wait, waits };
}

// A fake upload that answers the given list in order, one answer per call. Once the list is spent it answers CONFIRMED.
function uploadAnswering(answers) {
  const calls = [];
  const upload = async (clientId, keyVersion, encrypted) => {
    calls.push({ clientId, keyVersion, encrypted });
    return calls.length <= answers.length ? answers[calls.length - 1] : 'CONFIRMED';
  };
  return { upload, calls };
}

// A fake upload that is rate-limited on every call. It throws on the call after MAX_ATTEMPTS, so an unbounded
// retry fails the test instead of looping.
function alwaysRateLimited(retryAfter) {
  const calls = [];
  const upload = async (clientId, keyVersion, encrypted) => {
    calls.push({ clientId, keyVersion, encrypted });
    if (calls.length > MAX_ATTEMPTS) throw new Error('more than MAX_ATTEMPTS upload calls for one row');
    return rateLimited(retryAfter);
  };
  return { upload, calls };
}

// The answer list for rows that each need one wait: a rate-limited answer, then a confirmed one.
function rowsAnswering(retryAfters) {
  const answers = [];
  for (const retryAfter of retryAfters) answers.push(rateLimited(retryAfter), 'CONFIRMED');
  return answers;
}

// One row through a fresh backoff, with its own fake upload and wait.
async function oneRow(answers) {
  const { upload, calls } = uploadAnswering(answers);
  const { wait, waits } = recordingWait();
  const result = await createBackoffUpload({ upload, wait })(CLIENT, KEY_VERSION, ENCRYPTED);
  return { result, calls, waits };
}

test('the named constants hold their set values: attempts, wait cap, budget and the schedule', () => {
  assert.equal(MAX_ATTEMPTS, 5);
  assert.equal(MAX_WAIT_SECONDS, 60);
  assert.equal(TOTAL_WAIT_BUDGET_SECONDS, 600);
  assert.deepEqual(SCHEDULE_SECONDS, [2, 4, 8, 16]);
  assert.equal(Object.isFrozen(SCHEDULE_SECONDS), true);
});

test('a 429 with Retry-After 3 waits 3000 ms, and the CONFIRMED answer of the retry is returned', async () => {
  const { result, calls, waits } = await oneRow([rateLimited(3)]);
  assert.equal(result, 'CONFIRMED');
  assert.equal(calls.length, 2);
  assert.deepEqual(waits, [3000]);
});

test('a 429 with no usable Retry-After waits on the schedule: 2000 ms after the first attempt, 4000 ms after the second', async () => {
  const { result, calls, waits } = await oneRow([rateLimited(null), rateLimited(null)]);
  assert.equal(result, 'CONFIRMED');
  assert.equal(calls.length, 3);
  assert.deepEqual(waits, [2000, 4000]);
});

test('a Retry-After of 3600 is cut to the 60 s cap: one wait of 60000 ms', async () => {
  const { result, waits } = await oneRow([rateLimited(3600)]);
  assert.equal(result, 'CONFIRMED');
  assert.deepEqual(waits, [60000]);
});

test('a Retry-After that is null, zero, negative, fractional, not a number or a string falls back to the schedule', async () => {
  for (const bad of [null, 0, -3, 1.5, Number.NaN, '7']) {
    const { result, waits } = await oneRow([rateLimited(bad)]);
    assert.equal(result, 'CONFIRMED', 'retryAfter ' + String(bad));
    assert.deepEqual(waits, [2000], 'retryAfter ' + String(bad));
  }
});

test('a 429 that never clears is tried exactly MAX_ATTEMPTS times, waits MAX_ATTEMPTS - 1 times, and answers FAILED', async () => {
  const { upload, calls } = alwaysRateLimited(null);
  const { wait, waits } = recordingWait();
  const result = await createBackoffUpload({ upload, wait })(CLIENT, KEY_VERSION, ENCRYPTED);
  assert.equal(result, 'FAILED');
  assert.equal(calls.length, MAX_ATTEMPTS);
  assert.equal(waits.length, MAX_ATTEMPTS - 1);
  assert.deepEqual(waits, [2000, 4000, 8000, 16000]);
});

test('a FAILED answer is returned after one call, with no wait', async () => {
  const { result, calls, waits } = await oneRow(['FAILED']);
  assert.equal(result, 'FAILED');
  assert.equal(calls.length, 1);
  assert.deepEqual(waits, []);
});

test('every answer other than a RATE_LIMITED object is returned unchanged after one call and never retried', async () => {
  const other = Object.freeze({ outcome: 'SOMETHING_ELSE', retryAfter: 1 });
  const answers = ['CONFIRMED', 'FAILED', 'ANYTHING', other, null, undefined];
  for (let i = 0; i < answers.length; i += 1) {
    const { result, calls, waits } = await oneRow([answers[i]]);
    assert.equal(result, answers[i], 'answer ' + i + ' is changed');
    assert.equal(calls.length, 1, 'answer ' + i + ' is retried');
    assert.deepEqual(waits, [], 'answer ' + i + ' waited');
  }
});

test('a thrown upload propagates unchanged, and no wait is made', async () => {
  const boom = new Error('upload failed');
  const { wait, waits } = recordingWait();
  const backoff = createBackoffUpload({ upload: async () => { throw boom; }, wait });
  await assert.rejects(backoff(CLIENT, KEY_VERSION, ENCRYPTED), (error) => error === boom);
  assert.deepEqual(waits, []);
});

test('rows that each take one 60 s wait spend the 600 s budget; the next row is refused at its first 429 with no wait', async () => {
  const { upload, calls } = uploadAnswering(rowsAnswering(Array(11).fill(60)));
  const { wait, waits } = recordingWait();
  const backoff = createBackoffUpload({ upload, wait });
  const results = [];
  for (let row = 0; row < 10; row += 1) results.push(await backoff(CLIENT, KEY_VERSION, ENCRYPTED));
  assert.deepEqual(results, Array(10).fill('CONFIRMED'));
  assert.deepEqual(waits, Array(10).fill(60000));
  const before = calls.length;
  assert.equal(await backoff(CLIENT, KEY_VERSION, ENCRYPTED), 'FAILED');
  assert.equal(calls.length - before, 1, 'the refused row made more than one upload call');
  assert.equal(waits.length, 10, 'the refused row waited');
});

test('a wait that lands exactly on the 600 s budget (540 s spent plus 60 s) is allowed', async () => {
  const { upload } = uploadAnswering(rowsAnswering(Array(10).fill(60)));
  const { wait, waits } = recordingWait();
  const backoff = createBackoffUpload({ upload, wait });
  for (let row = 0; row < 9; row += 1) await backoff(CLIENT, KEY_VERSION, ENCRYPTED);
  assert.equal(waits.length, 9);
  assert.equal(await backoff(CLIENT, KEY_VERSION, ENCRYPTED), 'CONFIRMED');
  assert.equal(waits.length, 10);
  assert.equal(waits[9], 60000);
});

test('a wait that passes the 600 s budget by one second (541 s spent plus 60 s) is refused with no wait', async () => {
  const retryAfters = [...Array(9).fill(60), 1, 60];
  const { upload, calls } = uploadAnswering(rowsAnswering(retryAfters));
  const { wait, waits } = recordingWait();
  const backoff = createBackoffUpload({ upload, wait });
  for (let row = 0; row < 10; row += 1) await backoff(CLIENT, KEY_VERSION, ENCRYPTED);
  assert.equal(waits.reduce((sum, ms) => sum + ms, 0), 541000);
  const before = calls.length;
  assert.equal(await backoff(CLIENT, KEY_VERSION, ENCRYPTED), 'FAILED');
  assert.equal(calls.length - before, 1, 'the refused row made more than one upload call');
  assert.equal(waits.length, 10, 'the refused row waited');
});

test('reset() restores the budget: the row refused before now waits its 60 s', async () => {
  const answers = [...rowsAnswering(Array(10).fill(60)), rateLimited(60), rateLimited(60), 'CONFIRMED'];
  const { upload } = uploadAnswering(answers);
  const { wait, waits } = recordingWait();
  const backoff = createBackoffUpload({ upload, wait });
  for (let row = 0; row < 10; row += 1) await backoff(CLIENT, KEY_VERSION, ENCRYPTED);
  assert.equal(await backoff(CLIENT, KEY_VERSION, ENCRYPTED), 'FAILED');
  assert.equal(waits.length, 10);
  backoff.reset();
  assert.equal(await backoff(CLIENT, KEY_VERSION, ENCRYPTED), 'CONFIRMED');
  assert.equal(waits.length, 11);
  assert.equal(waits[10], 60000);
});
