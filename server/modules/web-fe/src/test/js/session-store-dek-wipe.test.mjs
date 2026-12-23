import test from 'node:test';
import assert from 'node:assert/strict';
import { parse, serialize } from '../../main/resources/web/js/session-store.js';

// The record codec copies the data key into an intermediate array before it builds the record bytes. Each case
// observes the byte copies made during one serialize call, keeps every array handed over together with its content
// at hand-over time, and reads those arrays back after the call answers. Only the key-carrying copies are checked.
const TOKEN = 'session-token-sample-0123456789';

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

// Runs serialize with the byte copy observed. The observation is removed before the answer is returned.
function serializeObserved(rec) {
  const originalSet = Uint8Array.prototype.set;
  const handed = [];
  Uint8Array.prototype.set = function observedSet(source, offset) {
    if (source instanceof Uint8Array) handed.push({ source, snapshot: Uint8Array.from(source) });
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

test('serialize zero-fills the data key copy it makes once the record bytes are built', () => {
  const rec = record();
  const { out, handed } = serializeObserved(rec);
  assert.ok(out instanceof Uint8Array, 'serialize answers the record bytes');
  const keyCopies = handed.filter((h) => sameBytes(h.snapshot, rec.dek));
  assert.equal(keyCopies.length, 1, 'exactly one intermediate array carries the data key');
  for (const { source } of keyCopies) {
    assert.ok(source.every((b) => b === 0), 'the intermediate data key copy is zero-filled after use');
  }
});

test('serialize leaves the caller data key intact and the record reads back', () => {
  const rec = record();
  const before = Uint8Array.from(rec.dek);
  const { out } = serializeObserved(rec);
  assert.deepEqual(Array.from(rec.dek), Array.from(before), 'the caller keeps its own data key');
  const back = parse(out);
  assert.ok(back !== null, 'the record parses back');
  assert.deepEqual(Array.from(back.dek), Array.from(before), 'the data key reads back from the record');
  assert.equal(back.token, TOKEN);
});
