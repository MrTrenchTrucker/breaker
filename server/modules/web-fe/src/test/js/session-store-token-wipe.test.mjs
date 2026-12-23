import test from 'node:test';
import assert from 'node:assert/strict';
import { parse, serialize } from '../../main/resources/web/js/session-store.js';

// The record codec encodes the token into an intermediate array and copies it into the record bytes, through a
// second array that carries the length prefix. Each case observes the byte copies made during one serialize call,
// keeps every array handed over together with its content at hand-over time and the array that received it, and
// reads those arrays back after the call answers. Only the token-carrying copies are checked.
const TOKEN = 'session-token-sample-0123456789';
const TOKEN_BYTES = new TextEncoder().encode(TOKEN);
// The two-byte length prefix comes before the token bytes in the record piece.
const TOKEN_OFFSET = 2;

function record() {
  const dek = new Uint8Array(32);
  for (let i = 0; i < dek.length; i += 1) dek[i] = (i * 7 + 3) & 255;
  return { token: TOKEN, dek, keyVersion: 1, role: 'user', username: 'account one', resetAt: null, rekeyedAt: null };
}

function sameBytes(a, b) {
  if (a.length !== b.length) return false;
  for (let i = 0; i < a.length; i += 1) if (a[i] !== b[i]) return false;
  return true;
}

// Runs serialize with the byte copies observed. Each entry keeps the source, the target, the offset and the source
// content at hand-over. The observation is removed before the answer is returned.
function serializeObserved(rec) {
  const originalSet = Uint8Array.prototype.set;
  const handed = [];
  Uint8Array.prototype.set = function observedSet(source, offset) {
    if (source instanceof Uint8Array) handed.push({ source, target: this, offset, snapshot: Uint8Array.from(source) });
    return originalSet.call(this, source, offset);
  };
  let out = null;
  try {
    out = serialize(rec);
  } finally {
    Uint8Array.prototype.set = originalSet;
  }
  return { out, handed };
}

test('serialize zero-fills the encoded token copy it makes once the record bytes are built', () => {
  const { out, handed } = serializeObserved(record());
  assert.ok(out instanceof Uint8Array, 'serialize answers the record bytes');
  const tokenCopies = handed.filter((h) => sameBytes(h.snapshot, TOKEN_BYTES));
  assert.equal(tokenCopies.length, 1, 'exactly one intermediate array carries the encoded token');
  for (const { source } of tokenCopies) {
    assert.ok(source.every((b) => b === 0), 'the intermediate token copy is zero-filled after use');
  }
});

test('serialize zero-fills the length-prefixed token copy that goes into the record piece', () => {
  const { out, handed } = serializeObserved(record());
  assert.ok(out instanceof Uint8Array, 'serialize answers the record bytes');
  const prefixed = handed.filter((h) => h.offset === TOKEN_OFFSET && sameBytes(h.snapshot, TOKEN_BYTES));
  assert.equal(prefixed.length, 1, 'exactly one intermediate array takes the encoded token after its length prefix');
  for (const { target } of prefixed) {
    assert.ok(target.every((b) => b === 0), 'the length-prefixed token copy is zero-filled after use');
  }
});

test('serialize answers a record that reads back with its token', () => {
  const { out } = serializeObserved(record());
  const back = parse(out);
  assert.ok(back !== null, 'the record parses back');
  assert.equal(back.token, TOKEN, 'the token reads back from the record');
});
