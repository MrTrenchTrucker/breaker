import test from 'node:test';
import assert from 'node:assert/strict';
import { browserStoreDeps } from '../../main/resources/web/js/session-adapter.js';

test('the store deps are the scope database factory and the crypto subtle object', () => {
  const idb = { open() {} };
  const subtle = { encrypt() {} };
  const deps = browserStoreDeps({ indexedDB: idb, crypto: { subtle } });
  assert.equal(deps.indexedDB, idb);
  assert.equal(deps.subtle, subtle);
});

test('a database getter that throws gives undefined for that member and keeps the subtle object', () => {
  const subtle = { decrypt() {} };
  const scope = {
    get indexedDB() { throw new Error('storage blocked'); },
    crypto: { subtle },
  };
  const deps = browserStoreDeps(scope);
  assert.equal(deps.indexedDB, undefined);
  assert.equal(deps.subtle, subtle);
});

test('a crypto getter that throws gives no subtle object and keeps the database factory', () => {
  const idb = { open() {} };
  const scope = {
    indexedDB: idb,
    get crypto() { throw new Error('crypto blocked'); },
  };
  const deps = browserStoreDeps(scope);
  assert.equal(deps.subtle, undefined);
  assert.equal(deps.indexedDB, idb);
});

test('a scope with no crypto member gives no subtle object', () => {
  const deps = browserStoreDeps({ indexedDB: {} });
  assert.equal(deps.subtle, undefined);
});
