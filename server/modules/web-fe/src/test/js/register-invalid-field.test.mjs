import test from 'node:test';
import assert from 'node:assert/strict';
import { createRegister, MESSAGES } from '../../main/resources/web/js/register.js';
import { encodeBase64Padded } from '../../main/resources/web/js/signin-link.js';

const patterned = (base, size) => Uint8Array.from({ length: size }, (_, i) => (base + i) & 255);
// A real install code: 43 URL-safe characters.
const CODE = encodeBase64Padded(patterned(0x40, 32)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const TYPED = 'typed sample text long enough';
const REFUSAL = 'The registration was not accepted, so no account was created.';

// The flow with the register answer given by the test. Every later step is a fake that must not be reached.
function flowWith(register) {
  return createRegister({
    random: () => patterned(0x20, 16),
    derive: async () => ({ kek: patterned(0x30, 32), verifier: patterned(0x40, 32) }),
    register,
    login: async () => { throw new Error('login is not reached on a refused registration'); },
    bootstrap: async () => { throw new Error('bootstrap is not reached on a refused registration'); },
    postKeys: async () => { throw new Error('postKeys is not reached on a refused registration'); },
  });
}

test('a blank install code and a refusal of the install code give install_code_needed and its sentence', async () => {
  const flow = flowWith(async () => ({ ok: false, code: 'invalid_field', message: REFUSAL }));
  const result = await flow.run({ username: 'account.one', typedText: TYPED });
  assert.deepEqual(result, { ok: false, code: 'install_code_needed', message: MESSAGES.install_code_needed },
    'register: a blank box that the server refuses asks for the install code');
  assert.equal(MESSAGES.install_code_needed, 'This server needs its install code for the first account.',
    'register: the install code sentence is the expected text');
});

test('a typed install code and a refusal of the install code keep the code and the neutral sentence', async () => {
  const flow = flowWith(async () => ({ ok: false, code: 'invalid_field', message: REFUSAL }));
  const result = await flow.run({ username: 'account.one', typedText: TYPED, installCode: CODE });
  assert.deepEqual(result, { ok: false, code: 'invalid_field', message: REFUSAL },
    'register: a typed code passes its refusal through unchanged');
  assert.equal(result.message.includes('install code'), false,
    'register: a typed code never gets a sentence about the code');
});
