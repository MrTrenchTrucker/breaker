// Password change, previous-key wrap (ADR-006, ADR-018): the OLD data key, wrapped under the NEW one, so
// the account keeps the previous key until its rows are re-encrypted. Pure: no page, no network, no
// storage, no state. The optional fourth argument is the test hook of createCipher (its random option):
// page code must never pass it.
import { createCipher } from './aesgcm.js';

// The purpose of a previous-key blob, built from parts (the same shape bootstrap-crypto.js uses).
const PREV_PURPOSE = ['breaker', 'prev', 'dek', 'v2'].join('-');

// One refusal for an old version that is not a whole number of at least 1. Key refusals come from aesgcm.js.
export class WrapRefused extends Error {
  constructor() {
    super('previous-key wrap refused');
    this.name = 'WrapRefused';
  }
}

// The old version is written into the associated data in decimal, so it must be a safe whole number of
// at least 1: a larger value would not print as plain decimal digits.
function requireVersion(oldVersion) {
  if (!Number.isSafeInteger(oldVersion) || oldVersion < 1) throw new WrapRefused();
}

// The associated data of a previous-key blob: the ASCII purpose, one LF byte, then the decimal old version.
export function prevAad(oldVersion) {
  requireVersion(oldVersion);
  return new TextEncoder().encode(PREV_PURPOSE + '\n' + String(oldVersion));
}

// Wraps the old data key under the new one, with the previous-key associated data. The answer is 60 bytes:
// nonce(12) | ciphertext(32) | tag(16). Both keys must be 32-byte Uint8Arrays; aesgcm.js refuses others.
export function wrapPrevious(newDek, oldDek, oldVersion, options = {}) {
  const aad = prevAad(oldVersion);
  return createCipher(newDek, options).wrapDek(oldDek, aad);
}
