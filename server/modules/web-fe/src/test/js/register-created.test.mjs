import test from 'node:test';
import assert from 'node:assert/strict';
import { createRegister, MESSAGES } from '../../main/resources/web/js/register.js';

// An accepted register followed by an unreadable login: the page reports the account as created.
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
const USERNAME = 'account-one';
const TYPED = 'typed sample text long enough';
const SENTENCE = 'Account created. Sign in to continue.';
const isZero = (bytes) => bytes instanceof Uint8Array && bytes.every((b) => b === 0);

// Fake dependencies. Each fake records its inputs, and the counters record each call to adopt,
// bootstrap and postKeys.
function makeDeps(overrides = {}) {
  const rec = { refs: [], login: 0, adopt: 0, bootstrap: 0, postKeys: 0 };
  const deps = {
    random: () => new Uint8Array(SALT),
    derive: async (password, salt) => {
      const kek = new Uint8Array(KEK);
      const verifier = new Uint8Array(VERIFIER);
      rec.refs.push(['password', password], ['salt', salt], ['kek', kek], ['verifier', verifier]);
      return { kek, verifier };
    },
    register: async (members) => ({ ok: true, username: members.username, role: 'admin' }),
    login: async () => {
      rec.login += 1;
      return { status: 200, body: { token: TOKEN, wrapped_dek: null, wrapped_box_privkey: null, box_pubkey: null } };
    },
    bootstrap: async () => {
      rec.bootstrap += 1;
      return {
        dek: new Uint8Array(DEK),
        boxPrivkey: new Uint8Array(BOX_KEY),
        boxPubkey: new Uint8Array(BOX_PUB),
        wrappedDek: new Uint8Array(WRAPPED_DEK),
        wrappedBoxPrivkey: new Uint8Array(WRAPPED_BOX),
      };
    },
    postKeys: async () => {
      rec.postKeys += 1;
      return { ok: true, keyVersion: 1 };
    },
    adopt: () => { rec.adopt += 1; },
    ...overrides,
  };
  return { deps, rec };
}

function ready(overrides = {}, input = {}) {
  const { deps, rec } = makeDeps(overrides);
  return { register: createRegister(deps), rec, input: { username: USERNAME, typedText: TYPED, ...input } };
}

const throwingLogin = async () => { throw new Error('held'); };

test('a login that throws after an accepted register gives the account created sentence', async () => {
  const { register, input } = ready({ login: throwingLogin });
  const result = await register.run(input);
  assert.deepEqual(result, { ok: false, code: 'account_created', message: SENTENCE }, 'register: a throwing login must report the account as created');
  assert.notEqual(result.message, MESSAGES.network, 'register: the account created sentence must differ from the network sentence');
});

test('a login answering ok with an empty token gives the account created sentence', async () => {
  const { register, input } = ready({ login: async () => ({ status: 200, body: { token: '', wrapped_dek: null, wrapped_box_privkey: null } }) });
  assert.deepEqual(await register.run(input), { ok: false, code: 'account_created', message: SENTENCE }, 'register: an empty token must report the account as created');
});

test('a login answering status 500 gives the account created sentence', async () => {
  const { register, input } = ready({ login: async () => ({ status: 500, body: null }) });
  assert.deepEqual(await register.run(input), { ok: false, code: 'account_created', message: SENTENCE }, 'register: a status 500 login must report the account as created');
});

test('a login answering status 401 after an accepted register stays bad credentials', async () => {
  const { register, input } = ready({ login: async () => ({ status: 401, body: null }) });
  assert.deepEqual(await register.run(input), { ok: false, code: 'bad_credentials', message: MESSAGES.bad_credentials }, 'register: status 401 must stay bad_credentials');
});

test('a login answering status 423 after an accepted register stays locked', async () => {
  const { register, input } = ready({ login: async () => ({ status: 423, body: null }) });
  assert.deepEqual(await register.run(input), { ok: false, code: 'locked', message: MESSAGES.locked }, 'register: status 423 must stay locked');
});

test('a login answering status 503 after an accepted register stays unavailable', async () => {
  const { register, input } = ready({ login: async () => ({ status: 503, body: null }) });
  assert.deepEqual(await register.run(input), { ok: false, code: 'unavailable', message: MESSAGES.unavailable }, 'register: status 503 must stay unavailable');
});

test('a register call that throws gives network, since no account exists', async () => {
  const { register, rec, input } = ready({ register: async () => { throw new Error('held'); } });
  assert.deepEqual(await register.run(input), { ok: false, code: 'network', message: MESSAGES.network }, 'register: a throwing register call must give network');
  assert.equal(rec.login, 0, 'register: login must not be called after a register call that threw');
});

test('after an accepted register and a throwing login every secret array is zero-filled', async () => {
  const { register, rec, input } = ready({ login: throwingLogin });
  const result = await register.run(input);
  assert.equal(result.code, 'account_created', 'register: the zeroing check needs the account created result first');
  assert.ok(rec.refs.length >= 4, 'register: derive must have received the secret arrays');
  for (const [name, bytes] of rec.refs) {
    assert.equal(isZero(bytes), true, `register: ${name} must be zero-filled after the run`);
  }
});

test('after an accepted register and a throwing login adopt, bootstrap and postKeys are called zero times', async () => {
  const { register, rec, input } = ready({ login: throwingLogin });
  const result = await register.run(input);
  assert.equal(result.code, 'account_created', 'register: the account created result must come first');
  assert.equal(rec.adopt, 0, 'register: adopt must not be called on the account created path');
  assert.equal(rec.bootstrap, 0, 'register: bootstrap must not be called on the account created path');
  assert.equal(rec.postKeys, 0, 'register: postKeys must not be called on the account created path');
});

test('the account created sentence is plain ASCII, ends in a full stop and never says network', () => {
  assert.equal(MESSAGES.account_created, SENTENCE, 'register: MESSAGES.account_created must hold the account created sentence');
  assert.equal(/^[\x20-\x7e]+$/.test(MESSAGES.account_created), true, 'register: the account created sentence must be plain ASCII');
  assert.equal(MESSAGES.account_created.endsWith('.'), true, 'register: the account created sentence must end in a full stop');
  assert.equal(/network/i.test(MESSAGES.account_created), false, 'register: the account created sentence must not mention the network');
});
