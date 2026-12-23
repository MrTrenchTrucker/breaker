// The server's sealed copy through the website's real converter.
//
// The box of the shared vector goes through createPendingSealed with the served unseal, the served record
// encryption and a recording upload. The History row reader then reads the uploaded record. Boxes over other
// forms of the same result, sealed with the served seal module, must upload nothing.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { Buffer } from 'node:buffer';
import { createCipher } from '../../main/resources/web/js/aesgcm.js';
import { createRecordEncrypt, recordAad } from '../../main/resources/web/js/conversion-encrypt.js';
import { createPendingSealed } from '../../main/resources/web/js/pending-sealed.js';
import { seal } from '../../main/resources/web/js/signin-seal.js';
import { decryptRowText } from '../../main/resources/web/js/transcriptions.js';
import { unseal } from '../../main/resources/web/js/unseal.js';

const RECORD_ID = '11111111-2222-3333-4444-555555555555';
const KEY_VERSION = 1;

const fromHex = (text) => new Uint8Array(Buffer.from(text, 'hex'));
const utf8 = (text) => new TextEncoder().encode(text);

// The one row of the vector copy in the temp tree.
function loadRow() {
  return JSON.parse(readFileSync(new URL('../vectors/sealed_copy_vector.json', import.meta.url), 'utf8')).rows[0];
}

// Runs one pending row with the given box through the real converter. It records what unseal gave and what
// upload is asked to send.
async function convert(row, box) {
  const cipher = createCipher(new Uint8Array(32).fill(7));
  const uploads = [];
  const opened = [];
  const conversion = createPendingSealed({
    unseal: (sealed, privateKey) => {
      const plain = unseal(sealed, privateKey);
      opened.push(plain === null ? null : Buffer.from(plain).toString('utf8'));
      return plain;
    },
    encrypt: createRecordEncrypt({ cipher }),
    upload: async (clientId, keyVersion, encrypted) => {
      uploads.push({ clientId, keyVersion, encrypted });
      return 'CONFIRMED';
    },
    fetch: async () => ({
      status: 200,
      body: [{ id: RECORD_ID, sealed_box: Buffer.from(box).toString('base64'), created_at: row.created_at_utf8 }],
    }),
  });
  const render = { showMessage() {}, showSignedOut() {} };
  const result = await conversion.run('token', fromHex(row.recipient_private_hex), KEY_VERSION, render);
  return { result, uploads, opened, cipher };
}

// A box over the given text for the vector's recipient, made by the served seal module.
function boxOver(row, text) {
  const box = seal(utf8(text), fromHex(row.recipient_public_hex));
  assert.ok(box !== null, 'sealed-copy-convert: the served seal module refused the control text');
  return box;
}

async function assertRefused(row, text, what) {
  const run = await convert(row, boxOver(row, text));
  assert.deepEqual(run.opened, [text], 'sealed-copy-convert: ' + what + ': the control box must open to the control text');
  assert.deepEqual(run.result, { status: 'ok', converted: 0, skipped: 1, failed: 0 }, 'sealed-copy-convert: ' + what);
  assert.equal(run.uploads.length, 0, 'sealed-copy-convert: ' + what + ': nothing may be uploaded');
}

test('the vector box converts, uploads exactly the plaintext bytes and History reads the text', async () => {
  const row = loadRow();
  const run = await convert(row, fromHex(row.box_hex));
  assert.deepEqual(run.result, { status: 'ok', converted: 1, skipped: 0, failed: 0 });
  assert.equal(run.uploads.length, 1);
  const { clientId, keyVersion, encrypted } = run.uploads[0];
  assert.equal(clientId, RECORD_ID);
  assert.equal(keyVersion, KEY_VERSION);

  const frame = Buffer.from(encrypted, 'base64');
  const record = {
    nonce: new Uint8Array(frame.subarray(0, 12)),
    ciphertext: new Uint8Array(frame.subarray(12, frame.length - 16)),
    tag: new Uint8Array(frame.subarray(frame.length - 16)),
  };
  const plain = run.cipher.open(record, recordAad(clientId, keyVersion));
  assert.equal(Buffer.from(plain).toString('hex'), row.plain_hex, 'sealed-copy-convert: the uploaded record is not the plaintext');

  const shown = decryptRowText({ client_id: clientId, key_version: keyVersion, encrypted }, run.cipher);
  assert.ok(shown !== null, 'sealed-copy-convert: History cannot read the uploaded record');
  assert.equal(shown.text, JSON.parse(row.agent_result_utf8).text);
  assert.equal(shown.createdAtMs, row.created_at_utf8);
  assert.equal(shown.source, 'server');
});

test('a box sealed by the served seal module over the vector plaintext converts, as the control of the refusals', async () => {
  const row = loadRow();
  const run = await convert(row, boxOver(row, row.plain_utf8));
  assert.deepEqual(run.result, { status: 'ok', converted: 1, skipped: 0, failed: 0 });
  assert.equal(run.uploads.length, 1);
});

test('a box over the agent answer itself is refused', async () => {
  const row = loadRow();
  await assertRefused(row, row.agent_result_utf8, 'the raw answer form');
});

test('a box whose body has two fields swapped is refused', async () => {
  const row = loadRow();
  const { v, text, source, model, duration_ms: durationMs, created_at: createdAt } = JSON.parse(row.plain_utf8);
  const swapped = JSON.stringify({ v, text, model, source, duration_ms: durationMs, created_at: createdAt });
  await assertRefused(row, swapped, 'swapped fields');
});

test('a box whose body misses a field is refused', async () => {
  const row = loadRow();
  const body = JSON.parse(row.plain_utf8);
  delete body.duration_ms;
  await assertRefused(row, JSON.stringify(body), 'a missing field');
});

test('a box whose body says source local is refused', async () => {
  const row = loadRow();
  const body = JSON.parse(row.plain_utf8);
  body.source = 'local';
  await assertRefused(row, JSON.stringify(body), 'source local');
});
