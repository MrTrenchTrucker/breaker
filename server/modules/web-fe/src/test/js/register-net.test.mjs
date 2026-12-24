import test from 'node:test';
import assert from 'node:assert/strict';
import { MESSAGES, createRegisterNet } from '../../main/resources/web/js/register-net.js';
import { encodeBase64Padded } from '../../main/resources/web/js/signin-link.js';
import { createSignUp } from '../../main/resources/web/js/register-net.js';

// The wire members are built in code from patterned bytes, so no base64 text is typed here.
// The fake fetch records every call.
const patterned = (base, size) => Uint8Array.from({ length: size }, (_, i) => (base + i) & 255);
const SALT = patterned(0x20, 16);
const VERIFIER = patterned(0x30, 32);
const USERNAME = 'account-one';
const REGISTER_PATH = '/v1/auth/register';
const JSON_TYPE = 'application/json';

const MEMBERS = {
  username: USERNAME,
  salt: SALT,
  kdfParams: { memory_kib: 65536, iterations: 3, parallelism: 1 },
  kdfVersion: 1,
  verifier: VERIFIER,
};

function bodyText(members = MEMBERS) {
  const body = {
    username: members.username,
    salt: encodeBase64Padded(members.salt),
    kdf_params: members.kdfParams,
    kdf_version: members.kdfVersion,
    auth_verifier: encodeBase64Padded(members.verifier),
  };
  return JSON.stringify(body);
}

// A fake response: a status, a headers.get that answers only Retry-After, and a json parser.
function fakeResponse({ status = 200, text = '{}', retryAfter } = {}) {
  return {
    status,
    headers: { get(name) { return name === 'Retry-After' ? (retryAfter ?? null) : null; } },
    json: async () => JSON.parse(text),
  };
}

function recordingFetch(response) {
  const calls = [];
  const fetchFn = function (url, init) {
    calls.push({ url, init, self: this });
    return Promise.resolve(response);
  };
  return { fetchFn, calls };
}

test('register sends the exact POST with the five members', async () => {
  const { fetchFn, calls } = recordingFetch(fakeResponse({ status: 201, text: '{"username":"alice","role":"admin"}' }));
  await createRegisterNet({ baseUrl: '', fetchFn }).register(MEMBERS);
  assert.equal(calls.length, 1);
  assert.equal(calls[0].self, undefined);
  assert.equal(calls[0].url, REGISTER_PATH);
  assert.equal(calls[0].init.method, 'POST');
  assert.deepEqual(calls[0].init.headers, { 'Content-Type': JSON_TYPE });
  assert.equal(calls[0].init.credentials, 'omit');
  assert.equal(calls[0].init.cache, 'no-store');
  assert.equal(calls[0].init.body, bodyText());
});

test('a member the page does not ask for is never sent', async () => {
  const { fetchFn, calls } = recordingFetch(fakeResponse({ status: 201, text: '{"username":"alice","role":"user"}' }));
  await createRegisterNet({ baseUrl: '', fetchFn }).register({ ...MEMBERS, installCode: 'typed sample text', install_code: 'typed sample text' });
  assert.equal(calls.length, 1);
  assert.equal(calls[0].init.body, bodyText());
});

test('a 201 answer gives ok with the server username and role', async () => {
  const { fetchFn } = recordingFetch(fakeResponse({ status: 201, text: '{"username":"alice","role":"admin"}' }));
  assert.deepEqual(await createRegisterNet({ baseUrl: '', fetchFn }).register(MEMBERS),
    { ok: true, username: 'alice', role: 'admin' });
});

const STATUS_CODES = { 400: 'bad_request', 403: 'registration_closed', 409: 'username_taken', 413: 'too_large', 429: 'rate_limited' };

for (const [status, code] of Object.entries(STATUS_CODES)) {
  test('status ' + status + ' gives exactly one fixed sentence (' + code + ')', async () => {
    const { fetchFn } = recordingFetch(fakeResponse({ status: Number(status), text: '{"error":"x"}' }));
    const answer = await createRegisterNet({ baseUrl: '', fetchFn }).register(MEMBERS);
    assert.deepEqual(answer, { ok: false, code, message: MESSAGES[code] });
    assert.equal(typeof answer.message, 'string');
    assert.notEqual(answer.message, '');
  });
}

test('a 429 never surfaces the Retry-After value as a number or as text', async () => {
  const { fetchFn } = recordingFetch(fakeResponse({ status: 429, text: '{"error":"rate_limited"}', retryAfter: '90' }));
  const answer = await createRegisterNet({ baseUrl: '', fetchFn }).register(MEMBERS);
  assert.deepEqual(answer, { ok: false, code: 'rate_limited', message: MESSAGES.rate_limited });
  assert.equal('retryAfter' in answer, false);
  assert.equal(JSON.stringify(answer).includes('90'), false);
  assert.equal(MESSAGES.rate_limited.match(/[0-9]/), null);
});

test('a 429 with no Retry-After header still gives the same fixed sentence', async () => {
  const { fetchFn } = recordingFetch(fakeResponse({ status: 429, text: '{"error":"rate_limited"}' }));
  assert.deepEqual(await createRegisterNet({ baseUrl: '', fetchFn }).register(MEMBERS),
    { ok: false, code: 'rate_limited', message: MESSAGES.rate_limited });
});

test('status 503 gives the unavailable sentence', async () => {
  const { fetchFn } = recordingFetch(fakeResponse({ status: 503, text: '{"error":"unavailable"}' }));
  assert.deepEqual(await createRegisterNet({ baseUrl: '', fetchFn }).register(MEMBERS),
    { ok: false, code: 'unavailable', message: MESSAGES.unavailable });
});

for (const status of [200, 204, 418, 500]) {
  test('status ' + status + ' outside the named set gives the unknown sentence', async () => {
    const { fetchFn } = recordingFetch(fakeResponse({ status, text: '{}' }));
    assert.deepEqual(await createRegisterNet({ baseUrl: '', fetchFn }).register(MEMBERS),
      { ok: false, code: 'unknown', message: MESSAGES.unknown });
  });
}

test('a 201 answer with no usable body gives the unknown sentence', async () => {
  for (const text of ['{}', '{"username":"alice"}', '{"username":"alice","role":3}', 'plain words']) {
    const { fetchFn } = recordingFetch(fakeResponse({ status: 201, text }));
    assert.deepEqual(await createRegisterNet({ baseUrl: '', fetchFn }).register(MEMBERS),
      { ok: false, code: 'unknown', message: MESSAGES.unknown }, 'body ' + text);
  }
});

test('a non-JSON answer still maps its status', async () => {
  const { fetchFn } = recordingFetch(fakeResponse({ status: 400, text: 'plain words' }));
  assert.deepEqual(await createRegisterNet({ baseUrl: '', fetchFn }).register(MEMBERS),
    { ok: false, code: 'bad_request', message: MESSAGES.bad_request });
});

test('a rejecting fetch gives the network sentence', async () => {
  const answer = await createRegisterNet({ baseUrl: '', fetchFn: () => Promise.reject(new Error('offline')) }).register(MEMBERS);
  assert.deepEqual(answer, { ok: false, code: 'network', message: MESSAGES.network });
});

test('a throwing fetch gives the network sentence', async () => {
  const answer = await createRegisterNet({ baseUrl: '', fetchFn: () => { throw new Error('offline'); } }).register(MEMBERS);
  assert.deepEqual(answer, { ok: false, code: 'network', message: MESSAGES.network });
});

const REFUSED = [
  ['a username with a space', { username: 'account one' }],
  ['a username with a bad character', { username: 'account!' }],
  ['a username longer than sixty four characters', { username: 'a'.repeat(65) }],
  ['an empty username', { username: '' }],
  ['a username that is not text', { username: 7 }],
  ['a salt of fifteen bytes', { salt: SALT.subarray(0, 15) }],
  ['a salt of seventeen bytes', { salt: Uint8Array.from([...SALT, 0]) }],
  ['a salt that is an ordinary array', { salt: Array.from(SALT) }],
  ['memory below the floor', { kdfParams: { memory_kib: 65535, iterations: 3, parallelism: 1 } }],
  ['memory above the ceiling', { kdfParams: { memory_kib: 262145, iterations: 3, parallelism: 1 } }],
  ['iterations below the floor', { kdfParams: { memory_kib: 65536, iterations: 2, parallelism: 1 } }],
  ['iterations above the ceiling', { kdfParams: { memory_kib: 65536, iterations: 11, parallelism: 1 } }],
  ['parallelism below the floor', { kdfParams: { memory_kib: 65536, iterations: 3, parallelism: 0 } }],
  ['parallelism above the ceiling', { kdfParams: { memory_kib: 65536, iterations: 3, parallelism: 5 } }],
  ['kdf params that are missing a field', { kdfParams: { memory_kib: 65536, iterations: 3 } }],
  ['kdf version two', { kdfVersion: 2 }],
  ['kdf version given as text', { kdfVersion: '1' }],
  ['a verifier of thirty one bytes', { verifier: VERIFIER.subarray(0, 31) }],
  ['a verifier of thirty three bytes', { verifier: Uint8Array.from([...VERIFIER, 0]) }],
  ['a verifier that is not bytes', { verifier: 'verifier sample text' }],
];

for (const [name, change] of REFUSED) {
  test('refuses before any call: ' + name, async () => {
    const { fetchFn, calls } = recordingFetch(fakeResponse({ status: 201, text: '{"username":"alice","role":"admin"}' }));
    const answer = await createRegisterNet({ baseUrl: '', fetchFn }).register({ ...MEMBERS, ...change });
    assert.deepEqual(answer, { ok: false, code: 'bad_request', message: MESSAGES.bad_request });
    assert.equal(calls.length, 0);
  });
}

test('a member set that is not an object is refused before any call', async () => {
  const { fetchFn, calls } = recordingFetch(fakeResponse({ status: 201, text: '{"username":"alice","role":"admin"}' }));
  assert.deepEqual(await createRegisterNet({ baseUrl: '', fetchFn }).register(null),
    { ok: false, code: 'bad_request', message: MESSAGES.bad_request });
  assert.equal(calls.length, 0);
});

test('the net exports the register call and the frozen sentences', async () => {
  const m = await import('../../main/resources/web/js/register-net.js');
  assert.equal(typeof m.createRegisterNet, 'function');
  assert.equal(typeof m.MESSAGES, 'object');
  assert.equal(Object.isFrozen(m.MESSAGES), true);
  assert.equal(typeof m.createRegisterNet({ baseUrl: '', fetchFn: () => new Promise(() => {}) }).register, 'function');
});

test('a 400 that names a field gives bad_request', async () => {
  const { fetchFn } = recordingFetch(fakeResponse({ status: 400, text: '{"error":"invalid_field","message":"invalid field"}' }));
  const answer = await createRegisterNet({ baseUrl: '', fetchFn }).register(MEMBERS);
  assert.deepEqual(answer, { ok: false, code: 'bad_request', message: MESSAGES.bad_request }, 'register-net: a 400 that names a field is not bad_request');
  // The server names the field after a colon, so that form must read the same.
  const named = recordingFetch(fakeResponse({ status: 400, text: '{"error":"invalid_field","message":"invalid field: salt"}' }));
  const second = await createRegisterNet({ baseUrl: '', fetchFn: named.fetchFn }).register(MEMBERS);
  assert.deepEqual(second, { ok: false, code: 'bad_request', message: MESSAGES.bad_request }, 'register-net: a 400 that names the salt is not bad_request');
});

test('a 400 with a body that is not JSON gives bad_request', async () => {
  const { fetchFn } = recordingFetch(fakeResponse({ status: 400, text: 'plain words' }));
  const answer = await createRegisterNet({ baseUrl: '', fetchFn }).register(MEMBERS);
  assert.deepEqual(answer, { ok: false, code: 'bad_request', message: MESSAGES.bad_request }, 'register-net: a 400 without JSON');
});

// -- who may sign up --

const setupText = (first, open) => JSON.stringify({ needs_first_account: first, registration_open: open });
const asked = (response) => createRegisterNet({ baseUrl: '', fetchFn: recordingFetch(response).fetchFn }).setup();
const turn = () => new Promise((resolve) => { setTimeout(resolve, 0); });

test('the sign-up question is one plain call', async () => {
  const { fetchFn, calls } = recordingFetch(fakeResponse({ text: setupText(false, false) }));
  await createRegisterNet({ baseUrl: '', fetchFn }).setup();
  assert.equal(calls.length, 1);
  assert.equal(calls[0].self, undefined);
  assert.equal(calls[0].url, '/v1/auth/setup');
  assert.deepEqual(calls[0].init, { method: 'GET', credentials: 'omit', cache: 'no-store' });
});

test('the answers about sign-up give first, open and closed', async () => {
  assert.equal(await asked(fakeResponse({ text: setupText(true, false) })), 'first');
  assert.equal(await asked(fakeResponse({ text: setupText(true, true) })), 'first');
  assert.equal(await asked(fakeResponse({ text: setupText(false, true) })), 'open');
  assert.equal(await asked(fakeResponse({ text: setupText(false, false) })), 'closed');
});

test('any other answer about sign-up is unknown', async () => {
  for (const status of [204, 400, 429, 500, 503]) {
    assert.equal(await asked(fakeResponse({ status, text: setupText(true, false) })), 'unknown', 'status ' + status);
  }
  for (const text of ['plain words', 'null', '7', '[]', '{}', '{"needs_first_account":true}', '{"registration_open":true}',
    '{"needs_first_account":"true","registration_open":false}', '{"needs_first_account":false,"registration_open":"true"}',
    '{"needs_first_account":1,"registration_open":0}', '{"needs_first_account":false,"registration_open":null}']) {
    assert.equal(await asked(fakeResponse({ text })), 'unknown', text);
  }
  assert.equal(await asked(undefined), 'unknown');
  assert.equal(await createRegisterNet({ baseUrl: '', fetchFn: () => Promise.reject(new Error('refused')) }).setup(), 'unknown');
  assert.equal(await createRegisterNet({ baseUrl: '', fetchFn: () => { throw new Error('refused'); } }).setup(), 'unknown');
});

test('only the newest sign-up question counts, and an unusable answer changes nothing', async () => {
  const questions = []; const drawn = [];
  const signUp = createSignUp({
    net: { setup: () => new Promise((resolve) => { questions.push(resolve); }) },
    changed: (after) => { drawn.push([signUp.state(), after]); },
  });
  assert.equal(signUp.state(), 'unknown');
  signUp.ask(); signUp.ask();
  questions[1]('open');
  await turn();
  questions[0]('first');
  await turn();
  assert.equal(signUp.state(), 'open', 'an answer to an earlier question counts');
  signUp.ask();
  questions[2]('unknown');
  await turn();
  assert.equal(signUp.state(), 'open', 'an unusable answer changes what is known');
  assert.deepEqual(drawn, [['open', false]]);
});

test('each usable answer comes with what the server said before it', async () => {
  const says = ['first', 'unknown', 'first', 'closed', 'open']; const drawn = [];
  const signUp = createSignUp({ net: { setup: async () => says.shift() }, changed: (after, was) => { drawn.push([was, signUp.state()]); } });
  for (let i = 0; i < 5; i += 1) await signUp.ask();
  assert.deepEqual(drawn, [['unknown', 'first'], ['first', 'first'], ['first', 'closed'], ['closed', 'open']]);
});

test('a refused registration on a server with an account asks again and forgets nothing until the answer', async () => {
  for (const code of ['registration_closed', 'username_taken']) {
    const says = ['open', 'unknown', 'closed']; let questions = 0;
    const signUp = createSignUp({
      net: { setup: async () => { questions += 1; return says.shift(); }, register: async () => ({ ok: false, code }) }, changed: () => {},
    });
    await signUp.ask();
    await signUp.register(MEMBERS); await turn();
    assert.deepEqual([signUp.state(), questions], ['open', 2], code + ': what the server said is forgotten, or nothing is asked');
    await signUp.register(MEMBERS); await turn();
    assert.deepEqual([signUp.state(), questions], ['closed', 3], code);
  }
});

test('a registration answered ok, closed or taken asks again and ends the first sign-up, and no other answer does', async () => {
  async function registerOn(answer) {
    const drawn = []; const says = ['first', 'unknown']; let questions = 0;
    const signUp = createSignUp({
      net: { setup: async () => { questions += 1; return says.shift(); }, register: async (members) => ({ ...answer, members }) },
      changed: (after) => { drawn.push(after); },
    });
    await signUp.ask();
    assert.equal(signUp.state(), 'first');
    assert.deepEqual(await signUp.register(MEMBERS), { ...answer, members: MEMBERS }, 'the answer does not come back as it is');
    await turn();
    return { state: signUp.state(), questions, drawn };
  }
  for (const answer of [{ ok: true }, { ok: false, code: 'registration_closed' }, { ok: false, code: 'username_taken' }]) {
    assert.deepEqual(await registerOn(answer), { state: 'unknown', questions: 2, drawn: [false] }, JSON.stringify(answer));
  }
  for (const code of ['bad_request', 'too_large', 'rate_limited', 'unavailable', 'unknown', 'network']) {
    assert.deepEqual(await registerOn({ ok: false, code }), { state: 'first', questions: 1, drawn: [false] }, code);
  }
  const drawn = [];
  const signUp = createSignUp({ net: { setup: async () => 'closed', register: async () => ({ ok: true }) }, changed: (after) => { drawn.push(after); } });
  await signUp.register(MEMBERS);
  await turn();
  assert.equal(signUp.state(), 'closed');
  assert.deepEqual(drawn, [true], 'the page is not told that a registration asked');
});
