// The save of a take spoken on the website: what is recorded, how it is sealed and how often it is sent. The
// cipher and the record encryption are the real ones, and History's own module opens what was sent. The session,
// the upload, the clock, the random bytes and the wait are fakes, so nothing waits in real time.
import test from 'node:test';
import assert from 'node:assert/strict';
import { createCipher } from '../../main/resources/web/js/aesgcm.js';
import { createRecordEncrypt } from '../../main/resources/web/js/conversion-encrypt.js';
import { createTranscriptions } from '../../main/resources/web/js/transcriptions.js';
import { SAVE_WORDS, createMicSave } from '../../main/resources/web/js/mic-save.js';
import { patterned } from './signin-fixtures.mjs';

const KEY = patterned(0xa0, 32);
const SPOKEN_AT = Date.UTC(2024, 0, 2, 12, 35, 7, 45);
const LATER = SPOKEN_AT + 60000;
const TAKE = Object.freeze({ text: 'the spoken words', durationMs: 2000, takenAt: SPOKEN_AT });

// One save function on fakes. answers is what the upload gives in turn; CONFIRMED when the list is spent.
function harness({ answers = [], random, encrypt, key = new Uint8Array(KEY) } = {}) {
  // Other bytes at every draw, so a second draw would show as a second client id.
  let draws = 0;
  const drawn = (size) => { draws += 1; return patterned(draws, size); };
  const session = { token: 'token one', key, version: 3, reads: { dek: 0, keyVersion: 0 } };
  const seen = { uploads: [], waits: [], plain: [] };
  const real = (dek, bytes, clientId, keyVersion) => createRecordEncrypt({ cipher: createCipher(dek) })(bytes, clientId, keyVersion);
  const save = createMicSave({
    session: {
      dek: () => { session.reads.dek += 1; return session.key; },
      keyVersion: () => { session.reads.keyVersion += 1; return session.version; },
      getToken: () => session.token,
    },
    encrypt: (dek, bytes, clientId, keyVersion) => { seen.plain.push(bytes); return (encrypt ?? real)(dek, bytes, clientId, keyVersion); },
    upload: async (token, clientId, keyVersion, encrypted) => {
      seen.uploads.push({ token, clientId, keyVersion, encrypted });
      const answer = seen.uploads.length <= answers.length ? answers[seen.uploads.length - 1] : 'CONFIRMED';
      return typeof answer === 'function' ? answer(session) : answer;
    },
    now: () => LATER,
    random: random ?? drawn,
    wait: async (ms) => { seen.waits.push(ms); await session.onWait?.(); },
  });
  return { save, session, seen };
}

const rowOf = ({ clientId, keyVersion, encrypted }) => ({
  client_id: clientId, key_version: keyVersion, encrypted, change: 1, deleted: false, stored_at: new Date(LATER).toISOString(),
});
const open = ({ clientId, keyVersion, encrypted }, key = KEY) => {
  const frame = Buffer.from(encrypted, 'base64');
  const record = { nonce: new Uint8Array(frame.subarray(0, 12)), ciphertext: new Uint8Array(frame.subarray(12, -16)), tag: new Uint8Array(frame.subarray(-16)) };
  return new TextDecoder().decode(createCipher(key).open(record, new TextEncoder().encode(clientId + '\n' + keyVersion)));
};

test('mic-save: the sealed record opens with the same key, and History shows its text and the time it was spoken', async () => {
  const { save, seen } = harness();
  assert.equal(await save(TAKE), 'SAVED');
  assert.equal(seen.uploads.length, 1);
  assert.equal(seen.uploads[0].token, 'token one');
  assert.equal(seen.uploads[0].keyVersion, 3);
  let rows = [];
  const history = createTranscriptions({
    getToken: () => 'token one', dek: new Uint8Array(KEY), keyVersion: 3, format: (iso) => 'at ' + iso,
    net: { listTranscriptions: async () => ({ status: 200, body: { items: [rowOf(seen.uploads[0])], more: false } }) },
    render: { showRows: (next) => { rows = next; }, showMessage: () => {}, showSignedOut: () => {} },
  });
  assert.equal(await history.load(), 'ok');
  assert.deepEqual(rows.map((row) => [row.text, row.unreadable, row.source, row.created_at_text]),
    [['the spoken words', false, 'server', 'at 2024-01-02T12:35:07.045Z']]);
});

test('mic-save: the record holds its six members in their order', async () => {
  const { save, seen } = harness();
  await save(TAKE);
  assert.equal(open(seen.uploads[0]),
    '{"v":1,"text":"the spoken words","source":"server","model":"server","duration_ms":2000,"created_at":"2024-01-02T12:35:07.045Z"}');
});

test('mic-save: the length is a whole number of 0 or more, and a take without its time is stamped with the clock', async () => {
  for (const [given, kept] of [[1999.6, 2000], [0, 0], [-5, 0], [NaN, 0], [Infinity, 0], [undefined, 0], ['7', 0]]) {
    const { save, seen } = harness();
    assert.equal(await save({ ...TAKE, durationMs: given }), 'SAVED', String(given));
    assert.equal(JSON.parse(open(seen.uploads[0])).duration_ms, kept, String(given));
  }
  for (const given of [undefined, NaN]) {
    const { save, seen } = harness();
    await save({ ...TAKE, takenAt: given });
    assert.equal(JSON.parse(open(seen.uploads[0])).created_at, new Date(LATER).toISOString());
  }
});

test('mic-save: blank text sends nothing', async () => {
  for (const text of ['', '  \n\t ', undefined, null]) {
    const { save, seen, session } = harness();
    assert.equal(await save({ ...TAKE, text }), 'DROPPED');
    assert.equal(seen.uploads.length, 0);
    assert.equal(session.reads.dek, 0);
  }
});

test('mic-save: with no key, no key version or no token nothing is sent', async () => {
  for (const [field, value] of [['key', null], ['version', null], ['token', null], ['token', '']]) {
    const { save, seen, session } = harness();
    session[field] = value;
    assert.equal(await save(TAKE), 'NOT_SAVED', field);
    assert.equal(seen.uploads.length, 0, field);
  }
});

test('mic-save: a record that cannot be sealed sends nothing, and the answer is a word, not an error', async () => {
  for (const encrypt of [() => null, () => { throw new Error('refused'); }]) {
    const { save, seen } = harness({ encrypt });
    assert.equal(await save(TAKE), 'NOT_SAVED');
    assert.equal(seen.uploads.length, 0);
    assert.ok(seen.plain[0].every((byte) => byte === 0), 'the plain bytes stay after a refusal');
  }
});

test('mic-save: one repeat after 2000 ms with the same client_id and the same sealed text, and never a third try', async () => {
  for (const answer of ['FAILED', Object.freeze({ outcome: 'RATE_LIMITED', retryAfter: 9 }), () => { throw new Error('no network'); }]) {
    const { save, seen } = harness({ answers: [answer, answer, answer] });
    assert.equal(await save(TAKE), 'NOT_SAVED');
    assert.equal(seen.uploads.length, 2);
    assert.deepEqual(seen.waits, [2000]);
    assert.deepEqual(seen.uploads[1], seen.uploads[0]);
  }
  const { save, seen } = harness({ answers: ['FAILED'] });
  assert.equal(await save(TAKE), 'SAVED');
  assert.equal(seen.uploads.length, 2);
  assert.deepEqual(seen.uploads[1], seen.uploads[0]);
});

test('mic-save: a session that ended or changed before the repeat sends nothing with the new token', async () => {
  for (const next of [null, 'token two']) {
    const { save, seen, session } = harness({ answers: ['FAILED'] });
    session.onWait = () => { session.token = next; };
    assert.equal(await save(TAKE), 'DROPPED', String(next));
    assert.deepEqual(seen.uploads.map((upload) => upload.token), ['token one']);
  }
});

test('mic-save: a session that changed by the time an answer comes is told nothing and gets no repeat', async () => {
  for (const answer of ['CONFIRMED', 'FAILED']) {
    const { save, seen } = harness({ answers: [(session) => { session.token = 'token two'; return answer; }] });
    assert.equal(await save(TAKE), 'DROPPED', answer);
    assert.equal(seen.uploads.length, 1);
    assert.deepEqual(seen.waits, []);
  }
});

test('mic-save: the plain bytes are zero afterwards, and the key is read once, before anything waits', async () => {
  const { save, seen, session } = harness({ answers: ['FAILED'] });
  const pending = save(TAKE);
  assert.equal(seen.plain.length, 1, 'the record is not sealed before the first wait');
  assert.ok(seen.plain[0].length > 0 && seen.plain[0].every((byte) => byte === 0), 'the plain bytes stay');
  session.key.fill(0);
  assert.equal(await pending, 'SAVED');
  assert.equal(JSON.parse(open(seen.uploads[1])).text, TAKE.text);
  assert.deepEqual(session.reads, { dek: 1, keyVersion: 1 });
});

test('mic-save: client_id is a version 4 UUID in lower case from 16 random bytes', async () => {
  for (const [byte, id] of [[0xff, 'ffffffff-ffff-4fff-bfff-ffffffffffff'], [0x00, '00000000-0000-4000-8000-000000000000']]) {
    const sizes = [];
    const { save, seen } = harness({ random: (size) => { sizes.push(size); return new Uint8Array(size).fill(byte); } });
    await save(TAKE);
    assert.equal(seen.uploads[0].clientId, id);
    assert.deepEqual(sizes, [16]);
  }
});

test('mic-save: the three sentences', () => {
  assert.deepEqual({ ...SAVE_WORDS }, {
    saved: 'Saved to History', failed: 'Not saved to History. Copy the text.', earlier: 'The dictation before this one was not saved to History.',
  });
  assert.ok(Object.isFrozen(SAVE_WORDS));
});
