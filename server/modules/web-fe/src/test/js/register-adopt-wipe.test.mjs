import test from 'node:test';
import assert from 'node:assert/strict';
import { createRegister } from '../../main/resources/web/js/register.js';

const patterned = (base, size) => Uint8Array.from({ length: size }, (_, i) => (base + i) & 255);
const SALT = patterned(0x20, 16);
const KEK = patterned(0x30, 32);
const VERIFIER = patterned(0x40, 32);
const DEK = patterned(0xa0, 32);
const BOX_KEY = patterned(0xc0, 32);
const BOX_PUB = patterned(0xe0, 32);
const WRAPPED_DEK = patterned(0x50, 60);
const WRAPPED_BOX = patterned(0x60, 60);
const TOKEN = 'session sample text';
const TYPED = 'typed sample text long enough';
const KEYLESS_ANSWER = { status: 200, body: { token: TOKEN, wrapped_dek: null, wrapped_box_privkey: null, box_pubkey: null } };

// Minimal fakes of a keyless registration, as in register-adopt.test.mjs. The bootstrap keeps the data key array
// it returned, so a test can read it after the run. Passing no adopt leaves the optional dependency out.
function setup(adopt) {
  const held = { dek: null };
  const flow = createRegister({
    random: () => new Uint8Array(SALT),
    derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }),
    register: async (members) => ({ ok: true, username: members.username, role: 'admin' }),
    login: async () => KEYLESS_ANSWER,
    bootstrap: async () => {
      held.dek = new Uint8Array(DEK);
      return {
        dek: held.dek,
        boxPrivkey: new Uint8Array(BOX_KEY),
        boxPubkey: new Uint8Array(BOX_PUB),
        wrappedDek: new Uint8Array(WRAPPED_DEK),
        wrappedBoxPrivkey: new Uint8Array(WRAPPED_BOX),
      };
    },
    postKeys: async () => ({ ok: true, keyVersion: 1 }),
    adopt,
  });
  return { flow, held };
}

test('the data key copy is zeroed when adopt throws', async () => {
  let received = null;
  let seen = null;
  const { flow } = setup((made) => {
    received = made.dek;
    seen = Array.from(made.dek);
    throw new Error('held');
  });
  const result = await flow.run({ username: 'SampleName', typedText: TYPED });
  assert.equal(result.ok, true, 'register: a throwing adopt keeps the ok result');
  assert.notEqual(received, null, 'register: adopt receives the data key copy');
  assert.equal(received.length, 32, 'register: the copy handed to adopt is 32 bytes');
  assert.equal(seen.some((b) => b !== 0), true, 'register: the copy is not zero when adopt receives it');
  assert.equal(Array.from(received).every((b) => b === 0), true, 'register: the copy is zeroed after adopt throws');
});

test('the bootstrap data key is zeroed when no adopt function is given', async () => {
  const { flow, held } = setup(undefined);
  const result = await flow.run({ username: 'SampleName', typedText: TYPED });
  assert.equal(result.ok, true, 'register: the ok result stands without adopt');
  // The flow's own copy of the data key is not exposed when no adopt is given, so only the bootstrap array is observable.
  assert.notEqual(held.dek, null, 'register: bootstrap returned a data key');
  assert.equal(held.dek.every((b) => b === 0), true, 'register: the bootstrap data key is zeroed after the run');
});

test('a data key copy that adopt does not throw on is kept by adopt and not zeroed by the flow', async () => {
  let received = null;
  const { flow } = setup((made) => { received = made.dek; return true; });
  await flow.run({ username: 'SampleName', typedText: TYPED });
  assert.notEqual(received, null, 'register: adopt receives the data key copy');
  assert.deepEqual(Array.from(received), Array.from(DEK), 'register: adopt keeps the bytes of the copy it owns');
});
