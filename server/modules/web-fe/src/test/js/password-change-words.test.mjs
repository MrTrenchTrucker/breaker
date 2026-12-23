// Tests for the words of the password change: the one frozen table the settings view shows. The table
// holds the outcome keys and the label keys and nothing else; every sentence is plain printable ASCII
// and carries no digit; the table cannot be changed at run time. The network and server_error sentences
// are shown after a change request may have been sent, so they say the password may or may not have
// gone through, and they tell the reader to sign in again to check.
import test from 'node:test';
import assert from 'node:assert/strict';
import { MESSAGES } from '../../main/resources/web/js/password-change-words.js';

const OUTCOME_KEYS = [
  'signed_out', 'too_short', 'kdf_refused', 'derive_refused', 'keys_failed', 'wrong_password',
  'reset_pending', 'held', 'refused', 'locked', 'rate_limited', 'unavailable', 'server_error',
  'network', 'changed', 'changed_rows_pending', 'too_many_rows', 'unreachable_before', 'waiting_unsaved',
];
const LABEL_KEYS = ['label_current', 'label_new', 'label_confirm', 'button'];
const PRINTABLE_ASCII = /^[\x20-\x7e]+$/;
const DIGIT = /[0-9]/;
// The two keys that can be shown after a change request was sent.
const AFTER_SEND_KEYS = ['network', 'server_error'];

test('MESSAGES holds exactly the outcome keys, no more and no fewer', () => {
  const outcome = Object.keys(MESSAGES).filter((key) => !LABEL_KEYS.includes(key));
  assert.deepEqual(outcome.sort(), [...OUTCOME_KEYS].sort());
});

test('MESSAGES holds exactly the label keys', () => {
  const labels = Object.keys(MESSAGES).filter((key) => !OUTCOME_KEYS.includes(key));
  assert.deepEqual(labels.sort(), [...LABEL_KEYS].sort());
});

test('every sentence is non-empty printable ASCII', () => {
  for (const [key, text] of Object.entries(MESSAGES)) {
    assert.ok(typeof text === 'string' && text.length > 0, `${key} is empty or not text`);
    assert.match(text, PRINTABLE_ASCII, `${key} is not plain printable ASCII`);
  }
});

test('no sentence contains a digit', () => {
  for (const [key, text] of Object.entries(MESSAGES)) {
    assert.doesNotMatch(text, DIGIT, `${key} contains a digit`);
  }
});

test('MESSAGES is frozen', () => {
  assert.equal(Object.isFrozen(MESSAGES), true);
});

test('network and server_error say the password may or may not have gone through, and do not say it was not changed', () => {
  for (const key of AFTER_SEND_KEYS) {
    assert.match(MESSAGES[key], /may or may not have gone through/, key + ' does not say it may or may not have gone through');
    assert.match(MESSAGES[key], /sign in again to check/, key + ' does not say to sign in again to check');
    assert.doesNotMatch(MESSAGES[key], /not changed|nothing was changed/i, key + ' says the password was not changed');
  }
});

test('exactly these sentences say the password was not changed: keys_failed, refused, signed_out, too_many_rows, unreachable_before and waiting_unsaved', () => {
  const saying = Object.keys(MESSAGES).filter((key) => /not changed|nothing was changed/i.test(MESSAGES[key])).sort();
  assert.deepEqual(saying, ['keys_failed', 'refused', 'signed_out', 'too_many_rows', 'unreachable_before', 'waiting_unsaved']);
});

test('too_many_rows says the account is too large to change on the website, that the app can do it, and that nothing was changed', () => {
  assert.match(MESSAGES.too_many_rows, /too large to change on the website/);
  assert.match(MESSAGES.too_many_rows, /the app can do it/);
  assert.match(MESSAGES.too_many_rows, /Nothing was changed\./);
});

test('unreachable_before says the server could not be reached, that nothing was changed, and does not say the password may or may not have gone through', () => {
  assert.match(MESSAGES.unreachable_before, /could not be reached/);
  assert.match(MESSAGES.unreachable_before, /nothing was changed/);
  assert.doesNotMatch(MESSAGES.unreachable_before, /may or may not have gone through/);
});
