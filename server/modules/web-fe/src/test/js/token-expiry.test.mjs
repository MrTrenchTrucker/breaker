import test from 'node:test';
import assert from 'node:assert/strict';
import { createExpiryField, EXPIRY_WORDS } from '../../main/resources/web/js/token-expiry.js';

// The expiry box of a token: a date field. Empty means the token does not expire, a day means the end of that day in
// UTC, and nothing that is half typed, over or not a day is ever turned into a value.

const PAST = 'That day is already over in UTC time. Pick a later day, or leave the box empty.';
const INCOMPLETE = 'The date is not complete. Pick a day, or leave the box empty.';
const NOON = Date.parse('2027-03-15T12:00:00Z');

function fieldAt(clock = () => NOON) {
  const made = [];
  const document = {
    createElement(tag) {
      const element = { tag, type: '', id: '', className: '', ariaLabel: '', value: '', max: '' };
      made.push(element);
      return element;
    },
  };
  const field = createExpiryField({ document, id: 'token-expiry', label: 'Token expiry, optional', now: clock });
  return { ...field, made };
}

function readOf(value, clock) {
  const field = fieldAt(clock);
  field.input.value = value;
  return field.read();
}

test('the box is one date field with its id, class and screen-reader name', () => {
  const { input, made } = fieldAt();
  assert.equal(made.length, 1, 'one element is made');
  assert.equal(input, made[0]);
  assert.equal(input.tag, 'input');
  assert.equal(input.type, 'date');
  assert.equal(input.id, 'token-expiry');
  assert.equal(input.className, 'admin-tokens-field');
  assert.equal(input.ariaLabel, 'Token expiry, optional');
});

test('the two sentences are the ordered words and cannot be changed', () => {
  assert.deepEqual({ ...EXPIRY_WORDS }, { past: PAST, incomplete: INCOMPLETE });
  assert.equal(Object.isFrozen(EXPIRY_WORDS), true);
});

test('an empty box gives null', () => {
  assert.deepEqual(readOf(''), { ok: true, value: null });
});

test('a picked day gives the end of that day in UTC', () => {
  assert.deepEqual(readOf('2027-04-01'), { ok: true, value: '2027-04-01T23:59:59Z' });
  assert.deepEqual(readOf('2028-02-29'), { ok: true, value: '2028-02-29T23:59:59Z' });
});

test('today in UTC is taken and yesterday is refused', () => {
  assert.deepEqual(readOf('2027-03-15'), { ok: true, value: '2027-03-15T23:59:59Z' });
  assert.deepEqual(readOf('2027-03-14'), { ok: false, sentence: PAST });
});

test('one second after midnight UTC the day before is refused and the new day is taken', () => {
  const clock = () => Date.parse('2027-03-15T00:00:01Z');
  assert.deepEqual(readOf('2027-03-14', clock), { ok: false, sentence: PAST });
  assert.deepEqual(readOf('2027-03-15', clock), { ok: true, value: '2027-03-15T23:59:59Z' });
});

test('the last second of the day is already too late', () => {
  const before = () => Date.parse('2027-03-15T23:59:58.999Z');
  const at = () => Date.parse('2027-03-15T23:59:59Z');
  assert.deepEqual(readOf('2027-03-15', before), { ok: true, value: '2027-03-15T23:59:59Z' });
  assert.deepEqual(readOf('2027-03-15', at), { ok: false, sentence: PAST });
});

test('a day that does not exist is refused', () => {
  for (const day of ['2027-02-29', '2027-02-30', '2027-04-31', '2027-13-01', '2027-00-10', '2027-05-00', '2027-05-32']) {
    assert.deepEqual(readOf(day), { ok: false, sentence: INCOMPLETE }, day);
  }
});

test('the date box stops at the last day of the year 9999', () => {
  assert.equal(fieldAt().input.max, '9999-12-31');
});

test('a year of five digits or more is refused and never sent as typed', () => {
  for (const day of ['10000-01-01', '12027-01-31', '275760-09-13']) {
    assert.deepEqual(readOf(day), { ok: false, sentence: INCOMPLETE }, day);
  }
});

test('a half typed date is refused and never read as an empty box', () => {
  const field = fieldAt();
  field.input.value = '';
  field.input.validity = { badInput: true };
  assert.deepEqual(field.read(), { ok: false, sentence: INCOMPLETE });
  field.input.validity = { badInput: false };
  assert.deepEqual(field.read(), { ok: true, value: null });
});

test('a full moment goes through unchanged, also an old one', () => {
  for (const moment of ['2027-03-04T05:06:07Z', '2001-01-01T00:00:00Z', 'next week']) {
    assert.deepEqual(readOf(moment), { ok: true, value: moment }, moment);
  }
});

test('the clock is asked at the read, not at the mount', () => {
  let time = Date.parse('2027-03-01T00:00:00Z');
  let asked = 0;
  const field = fieldAt(() => { asked += 1; return time; });
  assert.equal(asked, 0, 'the mount does not ask the clock');
  field.input.value = '2027-03-10';
  assert.deepEqual(field.read(), { ok: true, value: '2027-03-10T23:59:59Z' });
  time = Date.parse('2027-03-11T00:00:00Z');
  assert.deepEqual(field.read(), { ok: false, sentence: PAST });
});

test('without a clock of its own the box uses the clock of the machine', () => {
  const document = { createElement: () => ({ value: '' }) };
  const { input, read } = createExpiryField({ document, id: 'a', label: 'b' });
  input.value = '2000-01-01';
  assert.deepEqual(read(), { ok: false, sentence: PAST });
  input.value = '9999-12-31';
  assert.deepEqual(read(), { ok: true, value: '9999-12-31T23:59:59Z' });
});
