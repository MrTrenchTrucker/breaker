// Flow tests for the outcome of a failed salt call. The salt call comes before any change request, so when it fails
// nothing has been sent, and its outcome is unreachable_before with no change request after it. A change request that
// throws after it was sent stays network. The neighbours are fakes, as in password-change-delta.test.mjs.
import test from 'node:test';
import assert from 'node:assert/strict';
import { createPasswordChange } from '../../main/resources/web/js/password-change.js';
import { checkPassword } from '../../main/resources/web/js/register-policy.js';
import { encodeBase64Padded, wipeBytes } from '../../main/resources/web/js/signin-link.js';

const TOKEN = 'session sample text';
const USER = 'sample.user';
const OLD_TEXT = 'old sample phrase';
const NEW_TEXT = 'new sample phrase';
const OLD_VERSION = 3;
const KDF_WIRE = { memory_kib: 65536, iterations: 3, parallelism: 1 };

// Bytes from a short seed: byte i is (base + i) mod 256.
function ramp(base, size) {
  return Uint8Array.from({ length: size }, (_, i) => (base + i) & 255);
}

function goodSalt() {
  return { status: 200, body: { salt: encodeBase64Padded(ramp(0x30, 16)), kdf_version: 1, kdf_params: KDF_WIRE } };
}

// One run. salt is the answer of the salt call, or 'throw' when the call throws. Every call is pushed to events, in order.
async function runWith({ salt = goodSalt(), changeThrows = false } = {}) {
  const events = [];
  const deps = {
    net: {
      salt: async () => {
        events.push('salt');
        if (salt === 'throw') throw new Error('sample');
        return salt;
      },
      changePassword: async () => {
        events.push('change');
        if (changeThrows) throw new Error('sample');
        return { status: 200, body: { key_version: OLD_VERSION + 1 } };
      },
    },
    rows: {
      preflight: async () => { events.push('preflight'); return { status: 'ok' }; },
      run: async () => { events.push('rows'); return { converted: 0, skipped: 0, failed: 0, listFailed: false, signedOut: false }; },
    },
    derive: async () => { events.push('derive'); return { kek: ramp(0x10, 32), verifier: ramp(0x50, 32) }; },
    bootstrap: async () => ({
      dek: ramp(0x80, 32), boxPrivkey: ramp(0x90, 32), boxPubkey: ramp(0xa0, 32),
      wrappedDek: ramp(0xb0, 60), wrappedBoxPrivkey: ramp(0xf0, 60),
    }),
    randomBytes: () => ramp(0x60, 16),
    checkPassword,
    wrapPrevious: async () => ramp(0xc0, 60),
    wipe: wipeBytes,
  };
  const outcome = await createPasswordChange(deps).run({
    token: TOKEN, username: USER, oldDek: ramp(0x20, 32), oldVersion: OLD_VERSION, oldText: OLD_TEXT, newText: NEW_TEXT,
  });
  return { outcome, events };
}

test('a salt call that throws answers unreachable_before, and no change request or row call follows', async () => {
  const r = await runWith({ salt: 'throw' });
  assert.equal(r.outcome, 'unreachable_before');
  assert.deepEqual(r.events, ['salt'], 'something ran after the salt call that failed');
});

test('a salt call answered as a network failure answers unreachable_before, and no change request follows', async () => {
  const r = await runWith({ salt: { status: 0, code: 'network' } });
  assert.equal(r.outcome, 'unreachable_before');
  assert.deepEqual(r.events, ['salt'], 'something ran after the salt call that failed');
});

test('a salt answer that is not 200 answers unreachable_before, and no change request follows', async () => {
  const r = await runWith({ salt: { status: 500, body: null } });
  assert.equal(r.outcome, 'unreachable_before');
  assert.deepEqual(r.events, ['salt'], 'something ran after the salt call that failed');
});

test('a change request that throws after it was sent answers network, not unreachable_before', async () => {
  const r = await runWith({ changeThrows: true });
  assert.equal(r.outcome, 'network');
  assert.ok(r.events.includes('change'), 'the change request was not sent');
});
