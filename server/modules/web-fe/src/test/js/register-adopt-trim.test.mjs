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

// Minimal fakes for a keyless registration: the register answer echoes the name it receives, and adopt records its argument.
function setup() {
  const adoptCalls = [];
  const flow = createRegister({
    random: () => new Uint8Array(SALT),
    derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }),
    register: async (members) => ({ ok: true, username: members.username, role: 'admin' }),
    login: async () => KEYLESS_ANSWER,
    bootstrap: async () => ({
      dek: new Uint8Array(DEK),
      boxPrivkey: new Uint8Array(BOX_KEY),
      boxPubkey: new Uint8Array(BOX_PUB),
      wrappedDek: new Uint8Array(WRAPPED_DEK),
      wrappedBoxPrivkey: new Uint8Array(WRAPPED_BOX),
    }),
    postKeys: async () => ({ ok: true, keyVersion: 1 }),
    adopt: (made) => { adoptCalls.push(made); return true; },
  });
  return { flow, adoptCalls };
}

test('adopt receives the trimmed username when the typed name has spaces at both ends', async () => {
  const { flow, adoptCalls } = setup();
  const result = await flow.run({ username: '  SampleName  ', typedText: TYPED });
  assert.equal(adoptCalls.length, 1, 'register: adopt is called once on a keyless registration');
  assert.equal(adoptCalls[0].username, 'SampleName', 'register: adopt gets the trimmed name');
  assert.equal(result.username, 'SampleName', 'register: the ok result carries the name the register answer gives');
});

test('adopt receives the typed username unchanged when it has no spaces', async () => {
  const { flow, adoptCalls } = setup();
  await flow.run({ username: 'SampleName', typedText: TYPED });
  assert.equal(adoptCalls.length, 1, 'register: adopt is called once on a keyless registration');
  assert.equal(adoptCalls[0].username, 'SampleName', 'register: adopt gets the typed name');
});
