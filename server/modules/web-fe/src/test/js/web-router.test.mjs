import test from 'node:test';
import assert from 'node:assert/strict';
import { TITLES, onAnswer, titleOf } from '../../main/resources/web/js/web-router.js';
import { HOME, ROUTES, SIGNED_IN_HOME, hashFor, parseHash, resolve } from '../../main/resources/web/js/web-router.js';

test('a known fragment names its view', () => {
  for (const name of Object.keys(ROUTES)) {
    assert.equal(parseHash('#' + name), name);
    assert.equal(parseHash(name), name);
  }
});

test('an unknown, empty or odd fragment names no view', () => {
  for (const hash of ['', '#', '#nope', '#history?x=1', '#history/1', '#HISTORY', '#__proto__', '#toString', null, 7]) {
    assert.equal(parseHash(hash), null, String(hash));
  }
});

test('signed out, the history and devices views fall back to home', () => {
  assert.equal(resolve('#history', { signedIn: false }), HOME);
  assert.equal(resolve('#devices', { signedIn: false }), HOME);
  assert.equal(resolve('#history', {}), HOME);
});

test('signed out, home and download open', () => {
  assert.equal(resolve('#home', { signedIn: false }), 'home');
  assert.equal(resolve('#download', { signedIn: false }), 'download');
});

test('signed in as admin, every view opens', () => {
  for (const name of Object.keys(ROUTES)) assert.equal(resolve('#' + name, { signedIn: true, isAdmin: true }), name);
});

test('the admin view needs a session whose role is admin', () => {
  assert.equal(Object.hasOwn(ROUTES, 'admin'), false, 'admin is an alias, not a route');
  assert.equal(resolve('#admin', { signedIn: true, isAdmin: true }), 'settings');
  assert.equal(resolve('#admin', { signedIn: true, isAdmin: false }), SIGNED_IN_HOME);
  assert.equal(resolve('#admin', { signedIn: true }), SIGNED_IN_HOME);
  assert.equal(resolve('#admin', { signedIn: false, isAdmin: true }), HOME);
  assert.equal(resolve('#admin', { signedIn: false }), HOME);
});

test('signed in without admin, every other view opens', () => {
  for (const name of Object.keys(ROUTES).filter((n) => n !== 'admin')) {
    assert.equal(resolve('#' + name, { signedIn: true, isAdmin: false }), name);
  }
});

test('the settings route is signed_in and opens for signed-in users', () => {
  assert.equal(ROUTES.settings, 'signed_in');
  assert.equal(resolve('#settings', { signedIn: true, isAdmin: false }), 'settings');
  assert.equal(resolve('#settings', { signedIn: true, isAdmin: true }), 'settings');
  assert.equal(resolve('#settings', { signedIn: false }), HOME);
});

test('an empty fragment is home signed out and the home view signed in', () => {
  assert.equal(resolve('', { signedIn: false }), HOME);
  assert.equal(resolve('', { signedIn: true }), SIGNED_IN_HOME);
  // A signed-in visitor with no view named lands on home.
  assert.equal(SIGNED_IN_HOME, 'home');
});

test('hashFor writes a known view and falls back to home', () => {
  assert.equal(hashFor('devices'), '#devices');
  assert.equal(hashFor('nope'), '#home');
});

test('hashFor writes a fragment that parseHash reads back to the same view', () => {
  for (const name of Object.keys(ROUTES)) {
    const fragment = hashFor(name);
    assert.equal(typeof fragment, 'string', name);
    assert.equal(fragment.startsWith('#'), true, name);
    assert.equal(parseHash(fragment), name, name);
  }
  assert.equal(parseHash(hashFor('nope')), HOME);
});

test('the admin fragment opens settings for a signed-in admin', () => {
  assert.equal(resolve('#admin', { signedIn: true, isAdmin: true }), 'settings');
});

test('the admin fragment falls back for a signed-in non-admin', () => {
  assert.equal(resolve('#admin', { signedIn: true, isAdmin: false }), SIGNED_IN_HOME);
});

test('the admin fragment falls back for a signed-out visitor, even one flagged as admin', () => {
  assert.equal(resolve('#admin', { signedIn: false, isAdmin: true }), HOME);
});

test('what the server says about sign-up decides who finds the setup', () => {
  const out = (hash, signUp) => resolve(hash, { signedIn: false, isAdmin: false, signUp });
  const inside = (hash, signUp) => resolve(hash, { signedIn: true, isAdmin: false, signUp });
  for (const hash of ['', '#home', '#nope', '#history', '#admin', '#reset', '#setup']) assert.equal(out(hash, 'first'), 'setup', 'no account, signed out: ' + hash);
  for (const hash of ['#how', '#about', '#download']) assert.equal('#' + out(hash, 'first'), hash, 'no account, signed out: ' + hash);
  for (const hash of ['', '#home', '#nope']) assert.equal(inside(hash, 'first'), HOME, 'signed in: ' + hash);
  assert.equal(inside('#reset', 'first'), 'reset');
  assert.equal(out('#setup', 'closed'), HOME);
  assert.equal(inside('#setup', 'closed'), HOME);
  assert.equal(out('#reset', 'closed'), 'reset');
  for (const signUp of ['open', 'unknown', undefined]) {
    assert.equal(out('', signUp), HOME, 'signed out: ' + signUp);
    assert.equal(out('#reset', signUp), 'reset', 'signed out: ' + signUp);
    assert.equal(out('#setup', signUp), 'setup', 'signed out: ' + signUp);
    assert.equal(inside('#setup', signUp), 'setup', 'signed in: ' + signUp);
  }
});

test('an answer about sign-up leaves a form that runs or was just answered, and opens Home when the first account is there', () => {
  const on = (shown, was, signUp, held) => onAnswer(shown, { was, signUp, held });
  for (const shown of ['home', 'reset', 'how']) for (const held of [true, false]) assert.equal(on(shown, 'first', 'closed', held), 'draw', shown);
  for (const was of ['first', 'unknown', 'open']) {
    assert.equal(on('setup', was, 'closed', true), 'stay', was);
    assert.equal(on('setup', was, 'open', true), 'draw', was);
  }
  for (const signUp of ['first', 'open', 'closed']) {
    assert.equal(on('setup', 'first', signUp, false), 'home', signUp);
    assert.equal(on('setup', 'unknown', signUp, false), 'draw', signUp);
  }
});

test('the setup has the admin title only for the first account', () => {
  for (const signUp of ['first', 'unknown', undefined]) assert.equal(titleOf('setup', signUp), 'Set up the admin account', String(signUp));
  for (const signUp of ['open', 'closed']) assert.equal(titleOf('setup', signUp), 'Sign up', signUp);
  for (const signUp of ['first', 'open', 'closed', 'unknown']) {
    for (const name of Object.keys(ROUTES).filter((one) => one !== 'setup')) assert.equal(titleOf(name, signUp), TITLES[name], name + ' ' + signUp);
  }
});
