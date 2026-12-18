import test from 'node:test';
import assert from 'node:assert/strict';
import { createRegister } from '../../main/resources/web/js/register.js';

const patterned = (base, size) => Uint8Array.from({ length: size }, (_, i) => (base + i) & 255);
const SALT = patterned(0x20, 16);
const KEK = patterned(0x30, 32);
const VERIFIER = patterned(0x40, 32);
const BOX_KEY = patterned(0xc0, 32);
const BOX_PUB = patterned(0xe0, 32);
const WRAPPED_DEK = patterned(0x50, 60);
const WRAPPED_BOX = patterned(0x60, 60);
const TOKEN = 'session sample text';
const TYPED = 'typed sample text long enough';
const KEYLESS_ANSWER = { status: 200, body: { token: TOKEN, wrapped_dek: null, wrapped_box_privkey: null, box_pubkey: null } };
const isZero = (bytes) => bytes.every((b) => b === 0);

// Minimal fakes of a keyless registration. The bootstrap hands back a data key array the test keeps a reference to.
// The adopt key is left out when the test passes no adopt function, so the flow takes its no-adopt branch.
function setup(adopt, dek) {
  const adoptCalls = [];
  const flow = createRegister({
    random: () => new Uint8Array(SALT),
    derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }),
    register: async (members) => ({ ok: true, username: members.username, role: 'admin' }),
    login: async () => KEYLESS_ANSWER,
    bootstrap: async () => ({
      dek,
      boxPrivkey: new Uint8Array(BOX_KEY),
      boxPubkey: new Uint8Array(BOX_PUB),
      wrappedDek: new Uint8Array(WRAPPED_DEK),
      wrappedBoxPrivkey: new Uint8Array(WRAPPED_BOX),
    }),
    postKeys: async () => ({ ok: true, keyVersion: 1 }),
    adopt: adopt === undefined ? undefined : (made) => { adoptCalls.push(made); return adopt(made); },
  });
  return { flow, adoptCalls };
}

test('the data key array is zeroed when no adopt function is given', async () => {
  const dek = new Uint8Array(32).fill(7);
  const { flow } = setup(undefined, dek);
  assert.equal(dek.every((b) => b === 7), true, 'register: the caller data key starts as sevens');
  const result = await flow.run({ username: 'SampleName', typedText: TYPED });
  assert.equal(result.ok, true, 'register: the ok result stands without adopt');
  assert.equal(isZero(dek), true, 'register: the caller data key array is zero after the run');
});

test('a data key copy that adopt does not throw on is not zeroed by the flow', async () => {
  const dek = new Uint8Array(32).fill(7);
  const { flow, adoptCalls } = setup(() => true, dek);
  const result = await flow.run({ username: 'SampleName', typedText: TYPED });
  assert.equal(result.ok, true, 'register: the ok result stands with adopt');
  assert.equal(adoptCalls.length, 1, 'register: adopt is called once');
  // The copy that adopt receives is the copy it owns. The caller array is zeroed by the run either way.
  const received = adoptCalls[0].dek;
  assert.equal(received.length, 32, 'register: adopt gets a 32-byte copy');
  assert.equal(isZero(received), false, 'register: adopt keeps the data key bytes of the copy it owns');
});
