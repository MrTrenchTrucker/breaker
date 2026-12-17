import test from 'node:test';
import assert from 'node:assert/strict';
import {
  KDF_RANGES, isBytes, readLoginAnswer, readSaltAnswer, sameBytes, unwrapKeys,
} from '../../main/resources/web/js/login-steps.js';
import { encodeBase64Padded } from '../../main/resources/web/js/signin-link.js';
import {
  BOX_KEY, DEK, KEK, SALT, flipped, isZero, loginAnswer, saltAnswer, sessionText, wrapped,
} from './signin-fixtures.mjs';

test('a good salt answer gives the salt bytes and the key settings with a 32 byte output', () => {
  const read = readSaltAnswer(saltAnswer());
  assert.equal(read.code, undefined);
  assert.deepEqual(read.salt, SALT);
  assert.deepEqual(read.kdf, { memoryKib: 65536, iterations: 3, parallelism: 1, outputLength: 32 });
});

test('a salt answer that is not 200 or has no key settings reads as bad credentials', () => {
  assert.equal(readSaltAnswer({ status: 404, body: null }).code, 'bad_credentials');
  assert.equal(readSaltAnswer(saltAnswer({ kdf_params: null })).code, 'bad_credentials');
  assert.equal(readSaltAnswer(null).code, 'bad_credentials');
});

test('a salt that does not decode to 16 bytes is bad_salt', () => {
  assert.equal(readSaltAnswer(saltAnswer({ salt: 'not base64' })).code, 'bad_salt');
});

test('a key settings version other than 1, or any value out of range, is kdf_refused', () => {
  assert.equal(readSaltAnswer(saltAnswer({ kdf_version: 2 })).code, 'kdf_refused');
  for (const [name, [low, high]] of Object.entries(KDF_RANGES)) {
    const base = { memory_kib: 65536, iterations: 3, parallelism: 1 };
    assert.equal(readSaltAnswer(saltAnswer({ kdf_params: { ...base, [name]: low - 1 } })).code, 'kdf_refused', name);
    assert.equal(readSaltAnswer(saltAnswer({ kdf_params: { ...base, [name]: high + 1 } })).code, 'kdf_refused', name);
    assert.equal(readSaltAnswer(saltAnswer({ kdf_params: { ...base, [name]: high } })).code, undefined, name);
  }
});

test('a 401 and a 423 login answer carry no token', () => {
  assert.deepEqual(readLoginAnswer({ status: 401, body: null }), { code: 'bad_credentials', token: null });
  assert.deepEqual(readLoginAnswer({ status: 423, body: null }), { code: 'locked', token: null });
  assert.deepEqual(readLoginAnswer({ status: 200, body: { token: '' } }), { code: 'network', token: null });
});

test('a stored account answer carries the token, the wrapped keys, the role and the reset dates', () => {
  const read = readLoginAnswer(loginAnswer({ role: 'admin', reset_at: 'R', rekeyed_at: 'K' }));
  assert.equal(read.code, null);
  assert.equal(read.token, sessionText);
  assert.equal(read.keyless, false);
  assert.equal(read.wrappedDek.length, 60);
  assert.equal(read.wrappedBox.length, 60);
  assert.equal(read.role, 'admin');
  assert.equal(read.resetAt, 'R');
  assert.equal(read.rekeyedAt, 'K');
  assert.equal(read.rekeyPending, false);
});

test('any role other than the exact admin text reads as user', () => {
  for (const role of [undefined, 'Admin', 'root', 1, null]) {
    assert.equal(readLoginAnswer(loginAnswer({ role })).role, 'user', String(role));
  }
});

test('a present previous wrapped key marks an unfinished re-key', () => {
  assert.equal(readLoginAnswer(loginAnswer({ prev_wrapped_dek: 'x' })).rekeyPending, true);
});

test('a keyless answer at version 0 is keyless; a keyed answer at version 0 is refused with its token', () => {
  const keyless = readLoginAnswer(loginAnswer({ wrapped_dek: null, wrapped_box_privkey: null, key_version: 0 }));
  assert.equal(keyless.code, null);
  assert.equal(keyless.keyless, true);
  const keyed0 = readLoginAnswer(loginAnswer({ key_version: 0 }));
  assert.deepEqual(keyed0, { code: 'keys_refused', token: sessionText });
});

test('one wrapped key missing, or a bad key version, is keys_refused with the token kept', () => {
  assert.deepEqual(readLoginAnswer(loginAnswer({ wrapped_dek: null })), { code: 'keys_refused', token: sessionText });
  assert.deepEqual(readLoginAnswer(loginAnswer({ key_version: -1 })), { code: 'keys_refused', token: sessionText });
  assert.deepEqual(readLoginAnswer(loginAnswer({ key_version: 1.5 })), { code: 'keys_refused', token: sessionText });
});

test('unwrapKeys opens the stored data key and box key', () => {
  const read = readLoginAnswer(loginAnswer());
  const opened = unwrapKeys(KEK, read.wrappedDek, read.wrappedBox);
  assert.deepEqual(opened.dek, DEK);
  assert.deepEqual(opened.boxKey, BOX_KEY);
});

test('unwrapKeys answers null for a wrong KEK, a tampered box blob or a missing blob', () => {
  const read = readLoginAnswer(loginAnswer());
  assert.equal(unwrapKeys(flipped(KEK), read.wrappedDek, read.wrappedBox), null);
  assert.equal(unwrapKeys(KEK, read.wrappedDek, flipped(read.wrappedBox)), null);
  assert.equal(unwrapKeys(KEK, null, read.wrappedBox), null);
});

test('a box blob wrapped without its purpose is refused', () => {
  const read = readLoginAnswer(loginAnswer({
    wrapped_box_privkey: encodeBase64Padded(wrapped(DEK, BOX_KEY)),
  }));
  assert.equal(unwrapKeys(KEK, read.wrappedDek, read.wrappedBox), null);
});

test('sameBytes compares every byte', () => {
  assert.equal(sameBytes(KEK, new Uint8Array(KEK)), true);
  assert.equal(sameBytes(KEK, flipped(KEK)), false);
  // A second path: a difference in the first byte alone, and one in the middle alone, must each be seen.
  const firstByte = new Uint8Array(KEK);
  firstByte[0] ^= 1;
  const middleByte = new Uint8Array(KEK);
  middleByte[16] ^= 1;
  assert.equal(sameBytes(KEK, firstByte), false);
  assert.equal(sameBytes(KEK, middleByte), false);
  assert.equal(isZero(new Uint8Array(4)), true);
  // isBytes: a typed array of the exact length passes; a plain array of that length, a short one and a long one do not.
  assert.equal(isBytes(new Uint8Array(32), 32), true);
  assert.equal(isBytes(new Array(32).fill(0), 32), false);
  assert.equal(isBytes(new Uint8Array(31), 32), false);
  assert.equal(isBytes(new Uint8Array(33), 32), false);
});
