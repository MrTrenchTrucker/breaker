import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

// The record codec is served from its own module. A record written by serialize must come back from parse as the
// same record, and the store module must keep the same two names, as the codec from that module.

const WEB_JS = new URL('../../main/resources/web/js/', import.meta.url);

async function loadCodec() {
  return import('../../main/resources/web/js/session-record.js').catch(() => null);
}

const RECORD = Object.freeze({
  token: 'token-round-trip',
  dek: Uint8Array.from({ length: 32 }, (_, index) => index),
  keyVersion: 3,
  role: 'member',
  username: 'ann',
  resetAt: '2026-12-01T00:00:00.000Z',
  rekeyedAt: null,
});

test('a record written by serialize in session-record.js comes back from its parse unchanged', async () => {
  const codec = await loadCodec();
  assert.notEqual(codec, null, 'session-record.js: the module is missing or does not load');
  const bytes = codec.serialize({ ...RECORD, dek: new Uint8Array(RECORD.dek) });
  assert.ok(bytes instanceof Uint8Array, 'session-record.js: serialize answers bytes for a well-formed record');
  const back = codec.parse(bytes);
  assert.notEqual(back, null, 'session-record.js: parse answers the record for the bytes serialize wrote');
  assert.equal(back.token, RECORD.token, 'session-record.js: the token round-trips');
  assert.deepEqual(Array.from(back.dek), Array.from(RECORD.dek), 'session-record.js: the data key round-trips');
  assert.equal(back.keyVersion, RECORD.keyVersion, 'session-record.js: the key version round-trips');
  assert.equal(back.role, RECORD.role, 'session-record.js: the role round-trips');
  assert.equal(back.username, RECORD.username, 'session-record.js: the username round-trips');
  assert.equal(back.resetAt, RECORD.resetAt, 'session-record.js: the reset time round-trips');
  assert.equal(back.rekeyedAt, null, 'session-record.js: an absent rekey time stays null');
});

test('session-store.js keeps serialize and parse as the codec from session-record.js', async () => {
  const codec = await loadCodec();
  assert.notEqual(codec, null, 'session-record.js: the module is missing or does not load');
  const store = await import('../../main/resources/web/js/session-store.js');
  assert.equal(typeof store.createSessionStore, 'function', 'session-store.js: createSessionStore is still exported');
  assert.equal(store.serialize, codec.serialize, 'session-store.js: serialize is the function session-record.js exports');
  assert.equal(store.parse, codec.parse, 'session-store.js: parse is the function session-record.js exports');
});

test('session-store.js and session-record.js are each under 500 lines', () => {
  const lineCount = (name) => {
    try {
      return readFileSync(new URL(name, WEB_JS), 'utf8').split('\n').length - 1;
    } catch {
      return -1;
    }
  };
  const store = lineCount('session-store.js');
  const record = lineCount('session-record.js');
  assert.ok(store > 0 && store < 500, `session-store.js: ${store} lines, expected more than 0 and fewer than 500`);
  assert.ok(record > 0 && record < 500, `session-record.js: ${record} lines, expected more than 0 and fewer than 500`);
});
