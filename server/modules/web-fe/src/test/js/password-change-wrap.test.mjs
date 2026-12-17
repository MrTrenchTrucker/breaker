import test from 'node:test';
import assert from 'node:assert/strict';
import { prevAad, wrapPrevious, WrapRefused } from '../../main/resources/web/js/password-change-wrap.js';
import { createCipher, AesGcmRefused } from '../../main/resources/web/js/aesgcm.js';

const fromHex = (text) => Uint8Array.from(text.match(/../g) ?? [], (pair) => parseInt(pair, 16));
const hex = (bytes) => Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
// The bytes from a short seed: byte i is (base + i) mod 256.
const ramp = (base, size) => Uint8Array.from({ length: size }, (_, i) => (base + i) & 255);

// The keys are built from their seeds: the new key runs c0 to df, the old key a0 to bf.
const NEW_DEK = ramp(0xc0, 32);
const OLD_DEK = ramp(0xa0, 32);
const OLD_DEK_HEX = hex(OLD_DEK);
const BOX_AAD = new TextEncoder().encode(['breaker', 'box', 'privkey', 'v1'].join('-'));

// Copied from shared/modules/api-contracts/examples/crypto_vectors.json, the entries
// "previous-dek-under-new-dek" (key_version 3) and the row after it (key_version 12). The test tree does
// not carry that JSON file, so each hex value is built here from parts of under 36 characters. The lengths are
// checked in the test whose name begins with "the built shared vectors".
const VECTORS = Object.freeze([
  Object.freeze({
    version: 3,
    nonce: '808182838485868788898a8b',
    aad: ['627265616b65722d707265762d6465', '6b2d76320a33'].join(''),
    wrapped: ['808182838485868788898a8ba5017f', '7ec6bab010191ca75989c30cc7cb4a',
      '4bc4cd019a718a1b9e9e11a81e1924', '0c42ca3580e41ab52eb10c9491a4b9'].join(''),
  }),
  Object.freeze({
    version: 12,
    nonce: '909192939495969798999a9b',
    aad: ['627265616b65722d707265762d6465', '6b2d76320a3132'].join(''),
    wrapped: ['909192939495969798999a9bf23892', '4f926cd172882e66439459b6b8430e',
      '89452ba8e41ea17047455fae6f5cbb', '3c148e003201a28b7ef85f1242f8df'].join(''),
  }),
]);

// The random option of createCipher, answered with the vector's nonce: a test hook, never page code.
const fixedNonce = (nonceHex) => ({ random: () => fromHex(nonceHex) });

const wrapRefused = (err) => err instanceof WrapRefused
  && err.name === 'WrapRefused'
  && err.message === 'previous-key wrap refused';
const aesRefused = (err) => err instanceof AesGcmRefused
  && err.name === 'AesGcmRefused'
  && err.message === 'AES-GCM refused';

// Checks one vector: the associated data, then the 60 wrapped bytes, byte for byte.
function checkVector(vector) {
  assert.equal(hex(prevAad(vector.version)), vector.aad, 'the associated data is the purpose, one LF, then the decimal version');
  const blob = wrapPrevious(NEW_DEK, OLD_DEK, vector.version, fixedNonce(vector.nonce));
  assert.equal(blob.length, 60, 'the previous-key blob is 60 bytes');
  assert.equal(hex(blob), vector.wrapped, `version ${vector.version} must wrap to the shared vector`);
}

test('the built shared vectors have the lengths the shared file gives them', () => {
  assert.equal(hex(NEW_DEK).length, 64, 'the new key is 32 bytes');
  assert.equal(hex(OLD_DEK).length, 64, 'the old key is 32 bytes');
  assert.equal(NEW_DEK[0], 0xc0);
  assert.equal(NEW_DEK[31], 0xdf);
  assert.equal(VECTORS[0].aad.length, 42, 'version 3 associated data is 21 bytes');
  assert.equal(VECTORS[1].aad.length, 44, 'version 12 associated data is 22 bytes');
  assert.equal(VECTORS[0].wrapped.length, 120, 'version 3 blob is 60 bytes');
  assert.equal(VECTORS[1].wrapped.length, 120, 'version 12 blob is 60 bytes');
  assert.equal(VECTORS[0].nonce.length, 24);
  assert.equal(VECTORS[1].nonce.length, 24);
});

test('the version 3 previous-key blob equals the shared vector byte for byte', () => {
  checkVector(VECTORS[0]);
});

test('the version 12 previous-key blob equals the shared vector byte for byte', () => {
  checkVector(VECTORS[1]);
});

test('the version 3 blob opens under version 3 and does not open under version 4', () => {
  const blob = wrapPrevious(NEW_DEK, OLD_DEK, 3, fixedNonce(VECTORS[0].nonce));
  const cipher = createCipher(NEW_DEK);
  assert.equal(hex(cipher.unwrapDek(blob, prevAad(3))), OLD_DEK_HEX, 'control: the blob opens under its own version');
  assert.throws(() => cipher.unwrapDek(blob, prevAad(4)), aesRefused, 'the blob must not open under version 4');
});

test('the version 3 blob does not open with the box key purpose as associated data', () => {
  const blob = wrapPrevious(NEW_DEK, OLD_DEK, 3, fixedNonce(VECTORS[0].nonce));
  const cipher = createCipher(NEW_DEK);
  assert.equal(hex(cipher.unwrapDek(blob, prevAad(3))), OLD_DEK_HEX, 'control: the blob opens under its own version');
  assert.throws(() => cipher.unwrapDek(blob, BOX_AAD), aesRefused, 'the box purpose must not open a previous-key blob');
});

test('an old version that is not a whole number of at least 1 is refused', () => {
  for (const bad of [0, -1, 1.5, '3']) {
    assert.throws(() => prevAad(bad), wrapRefused, `prevAad(${String(bad)}) must refuse`);
    assert.throws(() => wrapPrevious(NEW_DEK, OLD_DEK, bad), wrapRefused, `wrapPrevious with ${String(bad)} must refuse`);
  }
  assert.equal(hex(prevAad(1)), hex(new TextEncoder().encode('breaker-prev-dek-v2\n1')), 'control: version 1 is accepted');
});
