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
const USERNAME = 'account.one';
const TYPED = 'typed sample text long enough';
const KEYLESS_ANSWER = { status: 200, body: { token: TOKEN, wrapped_dek: null, wrapped_box_privkey: null, box_pubkey: null } };
const KEYED_ANSWER = { status: 200, body: { token: TOKEN, wrapped_dek: 'AAAA', wrapped_box_privkey: 'AAAA', box_pubkey: 'AAAA' } };
const OK_SHAPE = { ok: true, username: USERNAME, role: 'admin', keyVersion: 1 };
const isZero = (bytes) => bytes.every((b) => b === 0);

// The flow with fake dependencies. adopt is recorded unless the test gives its own; the bootstrap answer is kept
// so a test can see the arrays the flow zero-fills.
function setup(options = {}) {
  const adoptCalls = [];
  const held = { made: null };
  const flow = createRegister({
    random: () => new Uint8Array(SALT),
    derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }),
    register: async (members) => ({ ok: true, username: members.username, role: 'admin' }),
    login: async () => options.login ?? KEYLESS_ANSWER,
    bootstrap: options.bootstrap ?? (async () => {
      held.made = {
        dek: new Uint8Array(DEK),
        boxPrivkey: new Uint8Array(BOX_KEY),
        boxPubkey: new Uint8Array(BOX_PUB),
        wrappedDek: new Uint8Array(WRAPPED_DEK),
        wrappedBoxPrivkey: new Uint8Array(WRAPPED_BOX),
      };
      return held.made;
    }),
    postKeys: async () => options.postKeys ?? { ok: true, keyVersion: 1 },
    adopt: options.adopt ?? ((made) => { adoptCalls.push(made); return true; }),
  });
  return { flow, adoptCalls, held };
}

test('adopt is called once on a keyless registration with the token, a data key, the key version, role and name', async () => {
  const { flow, adoptCalls } = setup();
  await flow.run({ username: USERNAME, typedText: TYPED });
  assert.equal(adoptCalls.length, 1, 'register: adopt is called once on a keyless registration');
  const [made] = adoptCalls;
  assert.equal(made.token, TOKEN, 'register: adopt gets the login token');
  assert.equal(made.dek instanceof Uint8Array, true, 'register: adopt gets the data key as bytes');
  assert.equal(made.dek.length, 32, 'register: adopt gets a 32-byte data key');
  assert.equal(made.keyVersion, 1, 'register: adopt gets the uploaded key version');
  assert.equal(made.role, 'admin', 'register: adopt gets the role of the answer');
  assert.equal(made.username, USERNAME, 'register: adopt gets the typed name');
});

test('the data key handed to adopt is a copy that keeps its bytes after the run, while the bootstrap array is zeroed', async () => {
  const { flow, adoptCalls, held } = setup();
  await flow.run({ username: USERNAME, typedText: TYPED });
  assert.notEqual(adoptCalls[0].dek, held.made.dek, 'register: the adopted data key is not the bootstrap array');
  assert.deepEqual(Array.from(adoptCalls[0].dek), Array.from(DEK), 'register: the adopted data key keeps its bytes');
  assert.equal(isZero(held.made.dek), true, 'register: the bootstrap data key is zeroed');
  assert.equal(isZero(held.made.boxPrivkey), true, 'register: the bootstrap box key is zeroed');
});

test('a keyless registration answers the ok shape with no data key in it', async () => {
  const { flow } = setup();
  const result = await flow.run({ username: USERNAME, typedText: TYPED });
  assert.deepEqual(result, OK_SHAPE, 'register: the ok result keeps its shape');
});

test('adopt is not called when the keys upload is refused', async () => {
  const { flow, adoptCalls } = setup({ postKeys: { ok: false } });
  const result = await flow.run({ username: USERNAME, typedText: TYPED });
  assert.equal(result.code, 'upload_refused', 'register: the refused upload gives its code');
  assert.equal(adoptCalls.length, 0, 'register: adopt is not called after a refused upload');
});

test('adopt is not called when the bootstrap throws', async () => {
  const { flow, adoptCalls } = setup({ bootstrap: async () => { throw new Error('held'); } });
  const result = await flow.run({ username: USERNAME, typedText: TYPED });
  assert.equal(result.code, 'keys_refused', 'register: the throwing bootstrap gives its code');
  assert.equal(adoptCalls.length, 0, 'register: adopt is not called after a throwing bootstrap');
});

test('adopt is not called when the first login answers 401', async () => {
  const { flow, adoptCalls } = setup({ login: { status: 401, body: null } });
  const result = await flow.run({ username: USERNAME, typedText: TYPED });
  assert.equal(result.code, 'bad_credentials', 'register: the 401 login gives its code');
  assert.equal(adoptCalls.length, 0, 'register: adopt is not called after a 401 login');
});

test('adopt is not called for an account that has its keys', async () => {
  const { flow, adoptCalls } = setup({ login: KEYED_ANSWER });
  const result = await flow.run({ username: USERNAME, typedText: TYPED });
  assert.deepEqual(result, { ok: true, username: USERNAME, role: 'admin' }, 'register: the keyed account keeps its shape');
  assert.equal(adoptCalls.length, 0, 'register: adopt is not called for a keyed account');
});

test('a throwing adopt does not change the ok result', async () => {
  const { flow } = setup({ adopt: () => { throw new Error('held'); } });
  const result = await flow.run({ username: USERNAME, typedText: TYPED });
  assert.deepEqual(result, OK_SHAPE, 'register: a throwing adopt leaves the ok result unchanged');
});
