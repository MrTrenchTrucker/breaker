// Tests for the rows-pending sentence of the password change. The sentence says that the password
// changed, that some transcriptions are not yet re-encrypted, that the person signs in on the phone with
// the new password so the app can finish them, and then to come back. The tests read the real table and
// the real script files of the web js folder, so a copy of the sentence anywhere else is found.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { MESSAGES } from '../../main/resources/web/js/password-change-words.js';

const JS_DIR = new URL('../../main/resources/web/js/', import.meta.url);
const WORDS_FILE = 'password-change-words.js';
const PRINTABLE_ASCII = /^[\x20-\x7e]+$/;
const DIGIT = /[0-9]/;
const REQUIRED_FRAGMENTS = [
  'password has been changed', 'not yet re-encrypted', 'phone', 'sign in', 'new password', 'finish', 'come back',
];
const FORBIDDEN_FRAGMENTS = ['open the app'];
const SHARED_FRAGMENT = 'not yet re-encrypted';
const HELD_TEXT = 'A password change on this account is not finished. Sign in on the app to finish it, then come back.';
const CHANGED_TEXT = 'Your password was changed. Sign in again with the new password. Your other devices will sign in again too. Agent results that were waiting to be read were lost.';

function countOf(text, fragment) {
  return text.split(fragment).length - 1;
}

test('the rows-pending sentence says the password changed, that transcriptions are not yet re-encrypted, to sign in on the phone with the new password so the app can finish them, and to come back', () => {
  const lower = MESSAGES.changed_rows_pending.toLowerCase();
  for (const fragment of REQUIRED_FRAGMENTS) {
    assert.ok(lower.includes(fragment), `changed_rows_pending does not contain "${fragment}"`);
  }
  for (const fragment of FORBIDDEN_FRAGMENTS) {
    assert.ok(!lower.includes(fragment), `changed_rows_pending still contains "${fragment}"`);
  }
});

test('the rows-pending sentence is plain printable ASCII with no digit', () => {
  assert.match(MESSAGES.changed_rows_pending, PRINTABLE_ASCII);
  assert.doesNotMatch(MESSAGES.changed_rows_pending, DIGIT);
});

test('the rows-pending fragment occurs once, in the words table, and in no other script of the web js folder', () => {
  const scripts = readdirSync(JS_DIR).filter((name) => name.endsWith('.js'));
  assert.ok(scripts.includes(WORDS_FILE), 'the words table is missing from the web js folder');
  const hits = [];
  for (const name of scripts) {
    const count = countOf(readFileSync(new URL(name, JS_DIR), 'utf8'), SHARED_FRAGMENT);
    if (count > 0) hits.push(`${name}:${count}`);
  }
  assert.deepEqual(hits, [`${WORDS_FILE}:1`], 'the fragment must occur exactly once, in the words table');
});

test('the held and changed sentences are byte for byte the literals copied into this test', () => {
  assert.equal(MESSAGES.held, HELD_TEXT);
  assert.equal(MESSAGES.changed, CHANGED_TEXT);
});
