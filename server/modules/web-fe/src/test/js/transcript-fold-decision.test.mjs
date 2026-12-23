import test from 'node:test';
import assert from 'node:assert/strict';
import { FOLD_LINES, foldDecision } from '../../main/resources/web/js/transcript-fold.js';

// The one fold decision of a History row, the website copy of collapse() in HistoryCollapse.kt. A row is long when it
// draws more than FOLD_LINES lines. A row that is not long has no clamp and no middle button, open or closed. A long
// row closed is clamped and offers Show all; a long row open is not clamped and offers Hide.

test('the fold is six lines', () => {
  assert.equal(FOLD_LINES, 6);
});

test('a row that is not long has no clamp and no middle button, closed or open', () => {
  assert.deepEqual(foldDecision(false, false), { clamp: false, middle: 'none' });
  assert.deepEqual(foldDecision(false, true), { clamp: false, middle: 'none' });
});

test('a long row closed is clamped and offers Show all', () => {
  assert.deepEqual(foldDecision(true, false), { clamp: true, middle: 'show_all' });
});

test('a long row open is not clamped and offers Hide', () => {
  assert.deepEqual(foldDecision(true, true), { clamp: false, middle: 'hide' });
});
