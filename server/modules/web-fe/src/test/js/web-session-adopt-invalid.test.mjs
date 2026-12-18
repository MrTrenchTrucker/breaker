import test from 'node:test';
import assert from 'node:assert/strict';
import { createWebSession } from '../../main/resources/web/js/web-session.js';

const patterned = (base, size) => Uint8Array.from({ length: size }, (_, i) => (base + i) & 255);

// The empty token is the argument used here: it fails the token check, and the data key is a 32-byte array,
// so the refusal path reaches the wipe of the caller's data key copy.
test('adopt zeroes the caller key copy when the arguments are invalid', () => {
  const session = createWebSession({ logout: () => {} });
  const dek = patterned(0xa0, 32);
  assert.equal(dek.every((b) => b !== 0), true, 'web-session: the caller data key starts with no zero byte');
  const made = { token: '', dek, keyVersion: 1, role: 'admin', username: 'SampleName' };
  assert.equal(session.adopt(made), false, 'web-session: adopt refuses an empty token');
  assert.equal(session.signedIn(), false, 'web-session: a refused adopt signs nothing in');
  assert.equal(dek.every((b) => b === 0), true, 'web-session: the caller data key array is zero after a refused adopt');
});
