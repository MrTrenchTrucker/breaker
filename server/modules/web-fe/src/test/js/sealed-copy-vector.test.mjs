// The shared sealed copy vector, opened by the website opener and by the vendored libsodium oracle.
//
// The row is read from the copy that the runner puts into the temp tree (test/vectors/sealed_copy_vector.json),
// not from the repository, so the website, the seal module and the server open the same bytes. The libsodium
// core is the independent oracle: it is imported by this TEST only and is never served.
import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { Buffer } from 'node:buffer';
import sodium from './libsodium-sumo.mjs';
import { unseal } from '../../main/resources/web/js/unseal.js';

const VECTOR = new URL('../vectors/sealed_copy_vector.json', import.meta.url);

const fromHex = (text) => new Uint8Array(Buffer.from(text, 'hex'));
const hex = (bytes) => Buffer.from(bytes).toString('hex');

// The one row of the vector file. A missing file is a clear failure that names the path.
function loadRow() {
  const path = fileURLToPath(VECTOR);
  assert.ok(existsSync(path), 'sealed-copy-vector: the vector copy is missing from the temp tree test/vectors/ (the assemble step copies it): ' + path);
  const doc = JSON.parse(readFileSync(path, 'utf8'));
  assert.equal(doc.rows.length, 1, 'sealed-copy-vector: exactly one row is expected');
  return doc.rows[0];
}

// The vendored libsodium core, initialised once. Test only, never imported by the shipped module.
const sodiumReady = sodium({
  getRandomValue: () => globalThis.crypto.getRandomValues(new Uint32Array(1))[0] >>> 0,
});

// Open with the vendored libsodium (the oracle). Returns null for a refusal.
const oracleOpen = async (box, recipientPublic, recipientPrivate) => {
  const s = await sodiumReady;
  const pk = s._malloc(32);
  const sk = s._malloc(32);
  const cipher = s._malloc(box.length);
  const out = s._malloc(box.length);
  s.HEAPU8.set(recipientPublic, pk);
  s.HEAPU8.set(recipientPrivate, sk);
  s.HEAPU8.set(box, cipher);
  const rc = s._crypto_box_seal_open(out, cipher, box.length, 0, pk, sk);
  const plain = rc === 0 ? new Uint8Array(s.HEAPU8.subarray(out, out + box.length - 48)) : null;
  s._free(pk);
  s._free(sk);
  s._free(cipher);
  s._free(out);
  return plain;
};

test('the website opener opens the sealed copy vector box to its plain_utf8 bytes', () => {
  const row = loadRow();
  const plain = new TextEncoder().encode(row.plain_utf8);
  assert.equal(hex(plain), row.plain_hex, 'sealed-copy-vector: plain_hex must be the plain_utf8 bytes');
  const opened = unseal(fromHex(row.box_hex), fromHex(row.recipient_private_hex));
  assert.ok(opened !== null, 'sealed-copy-vector: unseal.js refused the vector box');
  assert.equal(hex(opened), hex(plain));
});

test('the vendored libsodium opens the sealed copy vector box to the same bytes as unseal.js', async () => {
  const row = loadRow();
  const box = fromHex(row.box_hex);
  const ours = unseal(box, fromHex(row.recipient_private_hex));
  assert.ok(ours !== null, 'sealed-copy-vector: unseal.js refused the vector box');
  const theirs = await oracleOpen(box, fromHex(row.recipient_public_hex), fromHex(row.recipient_private_hex));
  assert.ok(theirs !== null, 'sealed-copy-vector: libsodium refused the vector box');
  assert.equal(hex(theirs), row.plain_hex);
  assert.equal(hex(ours), hex(theirs));
});

test('the website opener opens the box decoded from the sealed_b64 text of the vector', () => {
  const row = loadRow();
  const box = new Uint8Array(Buffer.from(row.sealed_b64, 'base64'));
  assert.equal(hex(box), row.box_hex, 'sealed-copy-vector: sealed_b64 must decode to box_hex');
  const opened = unseal(box, fromHex(row.recipient_private_hex));
  assert.ok(opened !== null, 'sealed-copy-vector: unseal.js refused the decoded sealed_b64 box');
  assert.equal(hex(opened), row.plain_hex);
});
