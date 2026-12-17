import test from 'node:test';
import assert from 'node:assert/strict';
import { createPasswordChange } from '../../main/resources/web/js/password-change.js';
import { checkPassword } from '../../main/resources/web/js/register-policy.js';
import { encodeBase64Padded, wipeBytes } from '../../main/resources/web/js/signin-link.js';
import { DEFAULT_KDF_PARAMS } from '../../main/resources/web/js/register.js';

const TOKEN = 'session sample text';
const USER = 'sample.user';
const OLD_TEXT = 'old sample phrase';
const NEW_TEXT = 'new sample phrase';
const OLD_VERSION = 3;
const KDF_WIRE = { memory_kib: 65536, iterations: 3, parallelism: 1 };
const MEMBER_KEYS = ['oldAuthVerifier', 'newSalt', 'newKdfParams', 'newAuthVerifier', 'newWrappedDek',
  'newWrappedBoxPrivkey', 'newBoxPubkey', 'newKeyVersion', 'prevWrappedDek'];
const CLEAN = { converted: 2, skipped: 0, failed: 0, listFailed: false, signedOut: false };

function patterned(base, size) {
  return Uint8Array.from({ length: size }, (_, i) => (base + i) & 255);
}
const SERVER_SALT = patterned(0x30, 16);
const NEW_SALT = patterned(0x60, 16);

function saltAnswer(kdfVersion = 1, status = 200) {
  return {
    status,
    body: { salt: encodeBase64Padded(SERVER_SALT), kdf_version: kdfVersion, kdf_params: KDF_WIRE },
  };
}

// Copies every byte member, so a value can be read after the flow has zero-filled the original.
function snapshot(members) {
  return Object.fromEntries(Object.entries(members).map(([k, v]) => [k, v instanceof Uint8Array ? Uint8Array.from(v) : v]));
}

// Fakes for every neighbour. Each call is logged in order; the byte arguments are copied at call time.
function world(opts) {
  const w = {
    log: [], saltUsers: [], derives: [], randoms: [], boots: [], bootCalls: [], wraps: [], wrapOuts: [],
    changes: [], rowCalls: [], wiped: [], preflights: [],
  };
  const deps = {
    net: {
      salt: async (username) => {
        w.log.push('salt');
        w.saltUsers.push(username);
        return opts.salt || saltAnswer();
      },
      changePassword: async (token, members) => {
        w.log.push('changePassword');
        w.changes.push({ token, members: snapshot(members) });
        if (opts.changeThrows) throw new Error('sample');
        return opts.answer || { status: 200, body: { key_version: OLD_VERSION + 1 } };
      },
    },
    rows: {
      preflight: async (args) => { w.preflights.push(args); return opts.preflight || { status: 'ok' }; },
      run: async (args) => {
        w.log.push('rows');
        w.rowCalls.push({ ...args, oldDekSeen: Uint8Array.from(args.oldDek), newDekSeen: Uint8Array.from(args.newDek) });
        if (opts.rowsThrow) throw new Error('sample');
        return opts.rowsResult || CLEAN;
      },
    },
    derive: async (password, salt, params) => {
      w.log.push('derive');
      const n = w.derives.length + 1;
      const made = {
        passwordSeen: new TextDecoder().decode(password), saltSeen: Uint8Array.from(salt), params,
        password, salt, kek: patterned(0x10 + n, 32), verifier: patterned(0x50 + n, 32),
      };
      w.derives.push(made);
      if (opts.failDeriveAt === n) throw new Error('sample');
      return { kek: made.kek, verifier: made.verifier };
    },
    bootstrap: async (kek) => {
      w.log.push('bootstrap');
      w.bootCalls.push(kek);
      if (opts.bootstrapThrows) throw new Error('sample');
      const boot = {
        dek: patterned(0x80, 32), boxPrivkey: patterned(0x90, 32), boxPubkey: patterned(0xa0, 32),
        wrappedDek: patterned(0xb0, 60), wrappedBoxPrivkey: patterned(0xf0, 60),
      };
      w.boots.push(boot);
      return boot;
    },
    randomBytes: (size) => {
      w.log.push('random');
      const out = patterned(0x60, opts.randomSize || 16);
      w.randoms.push(out);
      return out;
    },
    checkPassword,
    wrapPrevious: async (newDek, oldDek, oldVersion) => {
      w.log.push('wrap');
      w.wraps.push({ newDek, oldDek, oldVersion });
      const out = patterned(0xc0, 60);
      w.wrapOuts.push(out);
      return out;
    },
    wipe: (bytes) => {
      w.wiped.push(bytes);
      wipeBytes(bytes);
    },
  };
  return { ...w, deps };
}

async function runWith(opts = {}, change = {}) {
  const w = world(opts);
  const oldDek = patterned(0x20, 32);
  const outcome = await createPasswordChange(w.deps).run({
    token: TOKEN, username: USER, oldDek, oldVersion: OLD_VERSION, oldText: OLD_TEXT, newText: NEW_TEXT, ...change,
  });
  return { ...w, outcome, oldDek };
}

test('no token answers signed_out and makes no call', async () => {
  for (const token of ['', null]) {
    const r = await runWith({}, { token });
    assert.equal(r.outcome, 'signed_out');
    assert.deepEqual(r.log, []);
  }
});

test('a new password of eleven code points answers too_short with no call', async () => {
  const r = await runWith({}, { newText: 'abcdefghijk' });
  assert.equal(r.outcome, 'too_short');
  assert.deepEqual(r.log, []);
});

test('an old key that is not 32 bytes answers signed_out with no call', async () => {
  const r = await runWith({}, { oldDek: new Uint8Array(31) });
  assert.equal(r.outcome, 'signed_out');
  assert.deepEqual(r.log, []);
});

test('the salt is asked for with the username before any change call', async () => {
  const r = await runWith();
  assert.deepEqual(r.saltUsers, [USER]);
  assert.deepEqual(r.log, ['salt', 'derive', 'random', 'derive', 'bootstrap', 'wrap', 'changePassword', 'rows']);
});

test('the old derive takes the server salt and the new derive takes the new 16-byte salt', async () => {
  const r = await runWith();
  assert.deepEqual(r.derives[0].saltSeen, SERVER_SALT);
  assert.deepEqual(r.derives[1].saltSeen, NEW_SALT);
  assert.equal(r.derives[1].saltSeen.length, 16);
  assert.equal(r.derives[0].passwordSeen, OLD_TEXT);
  assert.equal(r.derives[1].passwordSeen, NEW_TEXT);
  assert.deepEqual(r.derives[0].params, { memoryKib: 65536, iterations: 3, parallelism: 1, outputLength: 32 });
  assert.deepEqual(r.derives[1].params, { memoryKib: 65536, iterations: 3, parallelism: 1, outputLength: 32 });
  assert.equal(r.bootCalls[0], r.derives[1].kek);
  assert.equal(r.wraps[0].oldVersion, OLD_VERSION);
  assert.equal(r.wraps[0].newDek, r.boots[0].dek);
});

test('the change call carries the nine members, the new key version one above the old, and the token', async () => {
  const r = await runWith();
  assert.equal(r.changes.length, 1);
  assert.equal(r.changes[0].token, TOKEN);
  assert.deepEqual(Object.keys(r.changes[0].members), MEMBER_KEYS);
  assert.equal(r.changes[0].members.newKeyVersion, OLD_VERSION + 1);
});

test('the new key settings are the registration defaults and the members are raw bytes', async () => {
  const m = (await runWith()).changes[0].members;
  assert.deepEqual(m.newKdfParams, DEFAULT_KDF_PARAMS);
  assert.ok(m.oldAuthVerifier instanceof Uint8Array);
  assert.ok(m.newWrappedDek instanceof Uint8Array);
});

test('each member is the value the flow made', async () => {
  const m = (await runWith()).changes[0].members;
  assert.deepEqual(m.oldAuthVerifier, patterned(0x51, 32));
  assert.deepEqual(m.newAuthVerifier, patterned(0x52, 32));
  assert.deepEqual(m.newSalt, NEW_SALT);
  assert.deepEqual(m.newWrappedDek, patterned(0xb0, 60));
  assert.deepEqual(m.newWrappedBoxPrivkey, patterned(0xf0, 60));
  assert.deepEqual(m.newBoxPubkey, patterned(0xa0, 32));
  assert.deepEqual(m.prevWrappedDek, patterned(0xc0, 60));
});

const ROWS = [
  ['change answer: 401 with the invalid old verifier text answers wrong_password',
    { status: 401, body: { message: 'Invalid old verifier' } }, 'wrong_password'],
  ['change answer: 401 with any other text answers signed_out',
    { status: 401, body: { message: 'Invalid or missing user session token' } }, 'signed_out'],
  ['change answer: 403 answers server_error', { status: 403, body: null }, 'server_error'],
  ['change answer: 409 with the reset text answers reset_pending',
    { status: 409, body: { message: 'The account is waiting for a reset to be completed' } }, 'reset_pending'],
  ['change answer: 409 with the held text answers held',
    { status: 409, body: { message: 'A previous re-key is unfinished' } }, 'held'],
  ['change answer: 409 with any other text answers refused',
    { status: 409, body: { message: 'The account has no keys' } }, 'refused'],
  ['change answer: 423 answers locked', { status: 423, body: null }, 'locked'],
  ['change answer: 429 answers rate_limited', { status: 429, body: null }, 'rate_limited'],
  ['change answer: 503 answers unavailable', { status: 503, body: null }, 'unavailable'],
  ['change answer: 400 answers server_error', { status: 400, body: null }, 'server_error'],
  ['change answer: 413 answers server_error', { status: 413, body: null }, 'server_error'],
  ['change answer: a thrown change call answers network', 'throw', 'network'],
];
for (const [title, answer, expected] of ROWS) {
  test(title, async () => {
    const r = answer === 'throw' ? await runWith({ changeThrows: true }) : await runWith({ answer });
    assert.equal(r.outcome, expected);
    assert.equal(r.changes.length, 1);
    assert.equal(r.log.includes('rows'), false);
  });
}

test('a 200 answer with every row converted answers changed and runs the row step once with both keys', async () => {
  const r = await runWith();
  assert.equal(r.outcome, 'changed');
  assert.equal(r.rowCalls.length, 1);
  const c = r.rowCalls[0];
  assert.equal(c.token, TOKEN);
  assert.deepEqual(c.oldDekSeen, patterned(0x20, 32));
  assert.deepEqual(c.newDekSeen, patterned(0x80, 32));
  assert.equal(c.oldVersion, OLD_VERSION);
  assert.equal(c.newVersion, OLD_VERSION + 1);
  assert.equal(c.wipe, r.deps.wipe);
});

test('a 200 answer with one failed row answers changed_rows_pending', async () => {
  const r = await runWith({ rowsResult: { ...CLEAN, failed: 1 } });
  assert.equal(r.outcome, 'changed_rows_pending');
});

test('a 200 answer whose row listing failed or was signed out answers changed_rows_pending', async () => {
  for (const flag of ['listFailed', 'signedOut']) {
    const r = await runWith({ rowsResult: { ...CLEAN, [flag]: true } });
    assert.equal(r.outcome, 'changed_rows_pending', flag);
  }
});

test('a 200 answer with an unreadable body still runs the row step and answers changed', async () => {
  const r = await runWith({ answer: { status: 200, body: null } });
  assert.equal(r.outcome, 'changed');
  assert.equal(r.rowCalls.length, 1);
});

test('a row step that throws after a 200 answers changed_rows_pending', async () => {
  const r = await runWith({ rowsThrow: true });
  assert.equal(r.outcome, 'changed_rows_pending');
});

test('a key bootstrap refusal answers keys_failed before the change call', async () => {
  const r = await runWith({ bootstrapThrows: true });
  assert.equal(r.outcome, 'keys_failed');
  assert.equal(r.changes.length, 0);
});

test('a refused old derive answers derive_refused with no change call', async () => {
  const r = await runWith({ failDeriveAt: 1 });
  assert.equal(r.outcome, 'derive_refused');
  assert.deepEqual(r.log, ['salt', 'derive']);
});

test('a refused new derive answers derive_refused with no change call', async () => {
  const r = await runWith({ failDeriveAt: 2 });
  assert.equal(r.outcome, 'derive_refused');
  assert.equal(r.changes.length, 0);
});

test('a salt answer with a key settings version other than 1 answers kdf_refused with no derive', async () => {
  const r = await runWith({ salt: saltAnswer(2) });
  assert.equal(r.outcome, 'kdf_refused');
  assert.deepEqual(r.log, ['salt']);
});

test('a salt answer that is not 200 answers unreachable_before with no derive', async () => {
  const r = await runWith({ salt: saltAnswer(1, 500) });
  assert.equal(r.outcome, 'unreachable_before');
  assert.deepEqual(r.log, ['salt']);
});

test('a new salt of the wrong length answers keys_failed with no change call', async () => {
  const r = await runWith({ randomSize: 15 });
  assert.equal(r.outcome, 'keys_failed');
  assert.equal(r.changes.length, 0);
});

test('every derived array, the new box key and the old key copy are zero after each path', async () => {
  const paths = [{}, { answer: { status: 401, body: { message: 'Invalid old verifier' } } }, { changeThrows: true }, { rowsResult: { ...CLEAN, failed: 1 } }];
  for (const opts of paths) {
    const r = await runWith(opts);
    const secrets = [r.derives[0].kek, r.derives[0].verifier, r.derives[1].kek, r.derives[1].verifier,
      r.derives[0].password, r.derives[1].password, r.randoms[0], r.boots[0].dek, r.boots[0].boxPrivkey,
      r.wrapOuts[0], r.wraps[0].oldDek];
    for (const bytes of secrets) {
      assert.ok(r.wiped.includes(bytes), 'not wiped on path ' + JSON.stringify(opts));
      assert.ok(bytes.every((b) => b === 0), 'not zero on path ' + JSON.stringify(opts));
    }
    assert.equal(r.oldDek[0], 0x20);
    assert.equal(r.wiped.includes(r.oldDek), false);
  }
});
