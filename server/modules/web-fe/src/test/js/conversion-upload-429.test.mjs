// The record upload adapter, the rate-limited answer.
//
// A 429 answers a frozen object { outcome: 'RATE_LIMITED', retryAfter }. The
// retryAfter value is the Retry-After header as a whole number of seconds of at
// least one, or null when the header is absent or unusable. The body of a 429 is
// never read. Every other status keeps the rules of the upload adapter.

import test from 'node:test';
import assert from 'node:assert/strict';
import { createRecordUpload } from '../../main/resources/web/js/conversion-upload.js';
import { CLIENT_ID, KEY_VERSION } from './conversion-fixtures.mjs';

const BASE_URL = 'https://example.test';
const TOKEN = 'tok-abc';
const ENCRYPTED = 'c29tZS1mcmFtZQ==';

function uploadAnswering(response) {
  const fetchFn = function () {
    return Promise.resolve(response);
  };
  const getToken = function () {
    return TOKEN;
  };
  return createRecordUpload({ baseUrl: BASE_URL, fetchFn, getToken });
}

function headersWith(value) {
  return { get: (name) => (name === 'Retry-After' ? value : null) };
}

function response429(headers, text = async () => '') {
  return { status: 429, headers, text };
}

test('a 429 with Retry-After 7 answers RATE_LIMITED with retryAfter 7', async () => {
  const upload = uploadAnswering(response429(headersWith('7')));
  assert.deepEqual(await upload(CLIENT_ID, KEY_VERSION, ENCRYPTED), {
    outcome: 'RATE_LIMITED',
    retryAfter: 7,
  });
});

test('the Retry-After value is not capped in this adapter', async () => {
  const upload = uploadAnswering(response429(headersWith('3600')));
  assert.deepEqual(await upload(CLIENT_ID, KEY_VERSION, ENCRYPTED), {
    outcome: 'RATE_LIMITED',
    retryAfter: 3600,
  });
});

test('surrounding spaces are trimmed before the digits are read', async () => {
  const upload = uploadAnswering(response429(headersWith(' 12 ')));
  assert.deepEqual(await upload(CLIENT_ID, KEY_VERSION, ENCRYPTED), {
    outcome: 'RATE_LIMITED',
    retryAfter: 12,
  });
});

test('an unusable Retry-After answers RATE_LIMITED with retryAfter null', async () => {
  const cases = [
    ['header absent from get', response429(headersWith(null))],
    ['headers member absent', { status: 429, text: async () => '' }],
    ['headers.get throws', response429({ get: () => { throw new Error('no header access'); } })],
    ['headers object without get', response429({})],
    ['empty value', response429(headersWith(''))],
    ['zero', response429(headersWith('0'))],
    ['negative', response429(headersWith('-3'))],
    ['fractional', response429(headersWith('1.5'))],
    ['non-numeric', response429(headersWith('abc'))],
    ['HTTP date', response429(headersWith('Wed, 21 Oct 2026 07:28:00 GMT'))],
  ];
  for (const [label, response] of cases) {
    const upload = uploadAnswering(response);
    assert.deepEqual(
      await upload(CLIENT_ID, KEY_VERSION, ENCRYPTED),
      { outcome: 'RATE_LIMITED', retryAfter: null },
      label,
    );
  }
});

test('the rate-limited answer is a frozen object', async () => {
  const upload = uploadAnswering(response429(headersWith('7')));
  const answer = await upload(CLIENT_ID, KEY_VERSION, ENCRYPTED);
  // Object.isFrozen is true for any primitive, so the shape is checked first.
  assert.deepEqual(answer, { outcome: 'RATE_LIMITED', retryAfter: 7 });
  assert.equal(Object.isFrozen(answer), true);
});

test('a 429 with a body that is not JSON still answers RATE_LIMITED', async () => {
  const upload = uploadAnswering(response429(headersWith('5'), async () => '<html>busy</html>'));
  assert.deepEqual(await upload(CLIENT_ID, KEY_VERSION, ENCRYPTED), {
    outcome: 'RATE_LIMITED',
    retryAfter: 5,
  });
});

test('a 429 never reads its body', async () => {
  const upload = uploadAnswering(
    response429(headersWith('5'), async () => { throw new Error('body must not be read'); }),
  );
  assert.deepEqual(await upload(CLIENT_ID, KEY_VERSION, ENCRYPTED), {
    outcome: 'RATE_LIMITED',
    retryAfter: 5,
  });
});

test('500 and 503 still answer FAILED, even with a Retry-After header', async () => {
  for (const status of [500, 503]) {
    const upload = uploadAnswering({ status, headers: headersWith('7'), text: async () => '' });
    assert.equal(await upload(CLIENT_ID, KEY_VERSION, ENCRYPTED), 'FAILED', String(status));
  }
});

test('a 204 still answers CONFIRMED, even with a Retry-After header', async () => {
  const upload = uploadAnswering({ status: 204, headers: headersWith('7'), text: async () => '' });
  assert.equal(await upload(CLIENT_ID, KEY_VERSION, ENCRYPTED), 'CONFIRMED');
});
