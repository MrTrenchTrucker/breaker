import test from 'node:test';
import assert from 'node:assert/strict';
import { createWebSession } from '../../main/resources/web/js/web-session.js';

const TOKEN = 'session sample text';
const OTHER = 'other sample text';
const patterned = (base, size) => Uint8Array.from({ length: size }, (_, i) => (base + i) & 255);
const isZero = (bytes) => bytes.every((b) => b === 0);

// The session needs only its logout dependency for adopt: adopt never signs in.
function setup() {
  const logout = [];
  const session = createWebSession({ logout: (token) => { logout.push(token); } });
  return { session, logout };
}

// A session the registration flow made, with any member replaced by the overrides.
function made(overrides = {}) {
  return { token: TOKEN, dek: patterned(0xa0, 32), keyVersion: 1, role: 'admin', username: 'account.one', ...overrides };
}

test('adopt with good members makes the session signed in with the token, the name, the role and the key version', () => {
  const { session } = setup();
  assert.equal(session.adopt(made()), true, 'web-session: adopt accepts good members');
  assert.equal(session.signedIn(), true, 'web-session: an adopted session is signed in');
  assert.equal(session.getToken(), TOKEN, 'web-session: the adopted token');
  assert.equal(session.username(), 'account.one', 'web-session: the adopted name');
  assert.equal(session.isAdmin(), true, 'web-session: an admin role is admin');
  assert.equal(session.keyVersion(), 1, 'web-session: the adopted key version');
});

test('adopt keeps a data key copy with the same bytes and zero-fills the caller array', () => {
  const { session } = setup();
  const input = made();
  const handed = input.dek;
  session.adopt(input);
  assert.notEqual(session.dek(), handed, 'web-session: the kept data key is a different object');
  assert.deepEqual(Array.from(session.dek()), Array.from(patterned(0xa0, 32)), 'web-session: the kept data key has the same bytes');
  assert.equal(isZero(handed), true, 'web-session: the caller data key is zero-filled');
});

test('adopt with a user role is signed in and not admin', () => {
  const { session } = setup();
  assert.equal(session.adopt(made({ role: 'user' })), true, 'web-session: adopt accepts a user role');
  assert.equal(session.isAdmin(), false, 'web-session: a user role is not admin');
});

const BAD = [
  ['an empty token', { token: '' }],
  ['a token that is not text', { token: 7 }],
  ['a data key of 31 bytes', { dek: patterned(0xa0, 31) }],
  ['a data key of 33 bytes', { dek: patterned(0xa0, 33) }],
  ['a data key given as an ordinary array', { dek: Array.from(patterned(0xa0, 32)) }],
  ['a key version of zero', { keyVersion: 0 }],
  ['a key version that is not an integer', { keyVersion: 1.5 }],
  ['a role that is not text', { role: 1 }],
  ['a name that is not text', { username: null }],
];

for (const [name, change] of BAD) {
  test('adopt refuses ' + name + ' and leaves a signed-out session signed out', () => {
    const { session, logout } = setup();
    const input = made(change);
    assert.equal(session.adopt(input), false, 'web-session: adopt refuses ' + name);
    assert.equal(session.signedIn(), false, 'web-session: a refused adopt signs nothing in');
    assert.equal(session.getToken(), null, 'web-session: a refused adopt leaves no token');
    assert.deepEqual(logout, [], 'web-session: a refused adopt logs nothing out');
  });
}

test('a refused adopt keeps the earlier session, its token and its data key', () => {
  const { session, logout } = setup();
  session.adopt(made());
  const kept = session.dek();
  assert.equal(session.adopt(made({ keyVersion: 0 })), false, 'web-session: adopt refuses a key version of zero');
  assert.equal(session.getToken(), TOKEN, 'web-session: the earlier token stays');
  assert.equal(isZero(kept), false, 'web-session: the earlier data key is not wiped by a refused adopt');
  assert.deepEqual(logout, [], 'web-session: a refused adopt logs nothing out');
});

test('adopt replaces an earlier session: its data key is zero-filled and its token is logged out', () => {
  const { session, logout } = setup();
  session.adopt(made());
  const earlier = session.dek();
  assert.equal(session.adopt(made({ token: OTHER, username: 'account.two' })), true, 'web-session: adopt replaces a session');
  assert.equal(isZero(earlier), true, 'web-session: the earlier data key is zero-filled');
  assert.deepEqual(logout, [TOKEN], 'web-session: the earlier token is logged out once');
  assert.equal(session.getToken(), OTHER, 'web-session: the new token is kept');
  assert.equal(session.username(), 'account.two', 'web-session: the new name is kept');
});
