// The sign-in page driven through its real submit listener, with the record upload answering 429. The pending list
// answers a pending row that the page's real unseal and encrypt accept, so only the answer to POST /v1/sync changes
// between the cases. The observable is the status line the page writes after the hand-off.
import test from 'node:test';
import assert from 'node:assert/strict';
import { x25519 } from '../../main/resources/web/js/vendor/noble-curves/ed25519.js';
import { encodeBase64Padded } from '../../main/resources/web/js/signin-link.js';
import { seal } from '../../main/resources/web/js/signin-seal.js';
import { CLIENT_ID as PENDING_ID } from './conversion-fixtures.mjs';
import { BOX_KEY, CODE_TEXT } from './signin-fixtures.mjs';
import {
  fillForm, happyRoutes, mountPage, response, submitEvent, submitHandler,
} from './signin-page-fixtures.mjs';

const SIGNED_IN = 'Signed in. Returning to the app.';
const CONVERTED_LINE = SIGNED_IN + ' Pending transcriptions: 1 converted, 0 skipped, 0 failed.';
const NOT_CONFIRMED_LINE = SIGNED_IN + ' Pending transcriptions: 0 converted, 0 skipped, 1 failed.';
const PENDING_ROUTE = '/v1/sync/pending-sealed';
const UPLOAD_ROUTE = '/v1/sync';
const HANDOFF_LINK = 'breaker://handoff?code=' + CODE_TEXT;

const PENDING_BODY = new TextEncoder().encode(JSON.stringify({
  v: 1,
  text: 'a pending transcription',
  source: 'server',
  model: 'whisper',
  duration_ms: 12,
  created_at: '2026-01-02T03:04:05.000Z',
}));

// A pending row sealed to the public key of the stored box key the page unwraps.
function pendingRows() {
  const recipientPublic = x25519.getPublicKey(new Uint8Array(BOX_KEY));
  const sealedBox = seal(PENDING_BODY, recipientPublic, new Uint8Array(BOX_KEY));
  return [{ id: PENDING_ID, sealed_box: encodeBase64Padded(sealedBox), created_at: '2026-01-02T03:04:05.000Z' }];
}

// Runs the real submit with the pending list answering the row and the upload answering the given answer.
async function signInWithUpload(uploadAnswer) {
  const m = mountPage({
    answers: happyRoutes({
      [PENDING_ROUTE]: async () => response(200, pendingRows()),
      [UPLOAD_ROUTE]: uploadAnswer,
    }),
  });
  fillForm(m);
  await submitHandler(m)(submitEvent());
  return m;
}

function uploadCalls(m) {
  return m.calls.filter((call) => call.url === UPLOAD_ROUTE);
}

test('control: a 204 on the upload confirms the pending row and the status line counts it as converted', async () => {
  const m = await signInWithUpload(async () => response(204));
  assert.equal(uploadCalls(m).length, 1);
  assert.equal(uploadCalls(m)[0].body.client_id, PENDING_ID);
  assert.equal(m.els['signin-status'].textContent, CONVERTED_LINE);
  assert.deepEqual(m.loc.replaced, [HANDOFF_LINK]);
});

test('a 429 with Retry-After 7 leaves the pending row unconfirmed and the sign-in still ends normally', async () => {
  const m = await signInWithUpload(async () => response(429, null, '7'));
  assert.equal(uploadCalls(m).length, 1);
  assert.equal(m.els['signin-status'].textContent, NOT_CONFIRMED_LINE);
  assert.equal(/signed out/i.test(m.els['signin-status'].textContent), false);
  assert.deepEqual(m.loc.replaced, [HANDOFF_LINK]);
});

test('a 429 with no Retry-After leaves the pending row unconfirmed and the sign-in still ends normally', async () => {
  const m = await signInWithUpload(async () => response(429));
  assert.equal(uploadCalls(m).length, 1);
  assert.equal(m.els['signin-status'].textContent, NOT_CONFIRMED_LINE);
  assert.equal(/signed out/i.test(m.els['signin-status'].textContent), false);
  assert.deepEqual(m.loc.replaced, [HANDOFF_LINK]);
});
