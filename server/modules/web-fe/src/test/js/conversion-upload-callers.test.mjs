// The callers of the record upload adapter, fed the rate-limited answer.
//
// The rate-limited object comes from the real adapter, fed a 429 answer. Each
// caller that compares the upload outcome must count that object as not
// converted. The page scripts that only pass the upload on must not compare an
// upload outcome to the string CONFIRMED.

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRecordUpload } from '../../main/resources/web/js/conversion-upload.js';
import { createPendingSealed } from '../../main/resources/web/js/pending-sealed.js';
import {
  createRowRekey,
  decodeRowFrame,
  encodeRowFrame,
} from '../../main/resources/web/js/password-change-rows.js';
import { isStrictBody } from '../../main/resources/web/js/conversion-encrypt.js';
import { DEK, OTHER_DEK, CLIENT_A, rowOf } from './transcriptions-fixtures.mjs';

const JS_DIR = new URL('../../main/resources/web/js/', import.meta.url);

// An upload whose every answer is a 429 with Retry-After 7.
function rateLimitedUpload() {
  const fetchFn = async () => ({
    status: 429,
    headers: { get: (name) => (name === 'Retry-After' ? '7' : null) },
    text: async () => '',
  });
  return createRecordUpload({ baseUrl: 'https://example.test', fetchFn, getToken: () => 'tok-abc' });
}

// The control: the real adapter answers the object the callers are fed.
async function controlAnswer() {
  const answer = await rateLimitedUpload()('control-client', 1, 'AA==');
  assert.deepEqual(answer, { outcome: 'RATE_LIMITED', retryAfter: 7 }, 'the adapter answers the rate-limited object');
}

// True when the text compares something to the string CONFIRMED.
function comparesToConfirmed(text) {
  return text.includes("=== 'CONFIRMED'") || text.includes('== "CONFIRMED"');
}

test('pending-sealed counts a rate-limited upload as failed, not converted', async () => {
  await controlAnswer();
  const deps = {
    unseal: async () => new Uint8Array([1, 2, 3]),
    encrypt: async () => ({ nonce: new Uint8Array(12), ciphertext: new Uint8Array(5), tag: new Uint8Array(16) }),
    upload: rateLimitedUpload(),
    fetch: async () => ({ status: 200, body: [{ id: 'rec-1', sealed_box: 'AA==', created_at: '2026-10-11T12:00:00Z' }] }),
  };
  const render = { showMessage: () => {}, showSignedOut: () => {} };
  const result = await createPendingSealed(deps).run('tok', new Uint8Array(32), 2, render);
  assert.equal(result.status, 'ok');
  assert.equal(result.converted, 0);
  assert.equal(result.failed, 1);
});

test('password-change-rows counts a rate-limited upload as failed, not converted', async () => {
  await controlAnswer();
  const row = rowOf({ clientId: CLIENT_A, keyVersion: 1, text: 'old one' });
  const rekey = createRowRekey({
    listPage: async () => ({ status: 200, body: { items: [row], more: false, next: null } }),
    upload: rateLimitedUpload(),
    decodeFrame: decodeRowFrame,
    encodeFrame: encodeRowFrame,
    strict: isStrictBody,
  });
  const result = await rekey.run({
    token: 'tok-abc',
    oldDek: DEK,
    newDek: OTHER_DEK,
    oldVersion: 1,
    newVersion: 2,
  });
  assert.equal(result.listFailed, false);
  assert.equal(result.converted, 0);
  assert.equal(result.failed, 1);
});

test('the source check flags a comparison to CONFIRMED, so a clean result means something', () => {
  assert.equal(comparesToConfirmed("if (outcome === 'CONFIRMED') {"), true);
  assert.equal(comparesToConfirmed('if (outcome == "CONFIRMED") {'), true);
  assert.equal(comparesToConfirmed("if (outcome !== 'FAILED') {"), false);
});

for (const name of ['signin-page.js', 'site-page.js']) {
  test(`${name} does not compare an upload outcome to CONFIRMED`, () => {
    const text = readFileSync(new URL(name, JS_DIR), 'utf8');
    assert.equal(comparesToConfirmed(text), false, name);
  });
}
