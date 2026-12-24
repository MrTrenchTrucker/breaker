import test from 'node:test';
import assert from 'node:assert/strict';
import { PICK_WORDS, createUserPick } from '../../main/resources/web/js/user-pick.js';
import { fakeDocument, fakeElement } from './site-dom-fixtures.mjs';

// The owner and user pick: a drop-down of the users the server names, and a typed field for the times when the list is
// cut or can not be read.

const document = fakeDocument();
globalThis.document = document;

const HOSTILE = '<img src=x onerror=alert(1)>';

function listOf(names, truncated = false) {
  return { status: 200, body: { users: names.map((username) => ({ username })), truncated } };
}

// Answers in turn; an entry that is an Error is thrown. The last entry stays for every later call.
function scripted(...answers) {
  const calls = [];
  const listUsers = async (token) => {
    calls.push(token);
    const answer = answers[Math.min(calls.length, answers.length) - 1];
    if (answer instanceof Error) throw answer;
    return answer;
  };
  return { calls, listUsers };
}

// Calls that are answered by hand, in any order.
function held() {
  const waiting = [];
  const listUsers = () => new Promise((resolve) => { waiting.push(resolve); });
  return { waiting, listUsers };
}

function pickWith(options = {}) {
  return createUserPick({ document, id: 'who', label: 'Owner', getToken: () => 'tok-1', ...options });
}

const optionsOf = (pick) => pick.select.children.map((option) => ({
  value: option.value, text: option.textContent, disabled: option.disabled === true, selected: option.selected === true,
}));
const namesOf = (pick) => pick.select.children.filter((option) => option.disabled !== true).map((option) => option.textContent);
const typedShown = (pick) => [pick.note.hidden, pick.typedLabel.hidden, pick.typedInput.hidden];

function fire(element, type) {
  for (const listener of element.listeners) if (listener.type === type) listener.fn({});
}

function choose(pick, name) {
  pick.select.value = name;
  fire(pick.select, 'change');
}

function type(pick, text) {
  pick.typedInput.value = text;
  fire(pick.typedInput, 'input');
}

test('the parts carry their words, ids and looks', () => {
  const pick = pickWith({ ariaLabel: 'Token owner', fieldClass: 'my-field' });
  assert.equal(pick.label.textContent, 'Owner');
  assert.equal(pick.label.htmlFor, 'who');
  assert.equal(pick.select.id, 'who');
  assert.equal(pick.select.ariaLabel, 'Token owner');
  assert.equal(pick.select.className, 'select-field my-field');
  assert.equal(pick.note.tag, 'p');
  assert.equal(pick.note.className, 'service-hint');
  assert.equal(pick.note.ariaLive, 'polite');
  assert.equal(pick.typedLabel.tag, 'label');
  assert.equal(pick.typedLabel.htmlFor, 'who-typed');
  assert.equal(pick.typedLabel.textContent, PICK_WORDS.typed);
  assert.equal(pick.typedInput.id, 'who-typed');
  assert.equal(pick.typedInput.type, 'text');
  assert.equal(pick.typedInput.className, 'my-field');
  assert.equal(pick.typedInput.ariaLabel, PICK_WORDS.typed);
  assert.equal(pick.typedInput.autocomplete, 'off');
  assert.equal(pick.typedInput.autocapitalize, 'none');
  assert.equal(pick.typedInput.spellcheck, false);
  assert.deepEqual(PICK_WORDS, {
    choose: 'Choose a user', typed: 'Type the name',
    truncated: 'Not all users are shown. Type the name.', failed: 'The user list could not be read. Type the name.',
  });
});

test('at the start the list says it is loading and the typed field is hidden', () => {
  const pick = pickWith({ listUsers: held().listUsers });
  assert.deepEqual(optionsOf(pick), [{ value: '', text: 'Loading users\u2026', disabled: true, selected: true }]);
  assert.equal(pick.select.disabled, true);
  assert.deepEqual(typedShown(pick), [true, true, true]);
  assert.equal(pick.value(), '');
  assert.equal(pick.listed(), false);
});

test('a ready list shows the names in the order of the server, none chosen, no typed field', async () => {
  const net = scripted(listOf(['zed', 'alice', 'Bob']));
  const pick = pickWith({ listUsers: net.listUsers });
  assert.equal(await pick.load(), 'ready');
  assert.deepEqual(net.calls, ['tok-1']);
  assert.deepEqual(optionsOf(pick)[0], { value: '', text: PICK_WORDS.choose, disabled: true, selected: true });
  assert.deepEqual(namesOf(pick), ['zed', 'alice', 'Bob']);
  assert.equal(pick.select.disabled, false);
  assert.equal(pick.select.value, '');
  assert.equal(pick.value(), '');
  assert.equal(pick.listed(), true);
  assert.deepEqual(typedShown(pick), [true, true, true]);
});

test('a cut list shows the names and the typed field with its line', async () => {
  const pick = pickWith({ listUsers: scripted(listOf(['alice'], true)).listUsers });
  assert.equal(await pick.load(), 'truncated');
  assert.deepEqual(namesOf(pick), ['alice']);
  assert.equal(pick.select.disabled, false);
  assert.equal(pick.note.textContent, PICK_WORDS.truncated);
  assert.deepEqual(typedShown(pick), [false, false, false]);
  assert.equal(pick.listed(), true);
});

const FAILURES = [
  ['a 503', { status: 503, body: null }],
  ['a 401', { status: 401, body: null }],
  ['a 403', { status: 403, body: null }],
  ['a thrown error', new Error('offline')],
  ['a wrong body', { status: 200, body: [{ username: 'alice' }] }],
  ['an empty list', listOf([])],
  ['a list without a name', { status: 200, body: { users: [{}, { username: '' }, null, 'x'], truncated: false } }],
];

for (const [what, answer] of FAILURES) {
  test(what + ' leaves the typed field with its line', async () => {
    const pick = pickWith({ listUsers: scripted(answer).listUsers });
    assert.equal(await pick.load(), 'failed');
    assert.deepEqual(optionsOf(pick), [{ value: '', text: PICK_WORDS.choose, disabled: true, selected: true }]);
    assert.equal(pick.select.disabled, true);
    assert.equal(pick.note.textContent, PICK_WORDS.failed);
    assert.deepEqual(typedShown(pick), [false, false, false]);
    assert.equal(pick.listed(), false);
    type(pick, 'carol');
    assert.equal(pick.value(), 'carol');
  });
}

test('with no token there is no call and the typed field shows', async () => {
  for (const token of [null, '']) {
    const net = scripted(listOf(['alice']));
    const pick = pickWith({ listUsers: net.listUsers, getToken: () => token });
    assert.equal(await pick.load(), 'failed');
    assert.equal(net.calls.length, 0);
    assert.equal(pick.note.textContent, PICK_WORDS.failed);
    assert.deepEqual(typedShown(pick), [false, false, false]);
  }
});

test('with no list call the typed field shows at once and the token is not read', async () => {
  let reads = 0;
  const pick = pickWith({ getToken: () => { reads += 1; return 'tok-1'; } });
  const loading = pick.load();
  assert.deepEqual(typedShown(pick), [false, false, false], 'at once, before the promise is waited for');
  assert.equal(pick.select.disabled, true);
  assert.equal(await loading, 'failed');
  assert.equal(reads, 0);
});

test('with no list call no option is taken out of the list', async () => {
  // Some pages of the tests know appendChild only.
  const plain = {
    createElement(tag) {
      const element = fakeElement(tag);
      delete element.removeChild;
      return element;
    },
  };
  const pick = createUserPick({ document: plain, id: 'who', label: 'Owner', getToken: () => 'tok-1' });
  assert.equal(await pick.load(), 'failed');
  assert.deepEqual(optionsOf(pick), [{ value: '', text: PICK_WORDS.choose, disabled: true, selected: true }]);
});

test('a typed name counts before the chosen one, a blank one does not, and nothing is trimmed', async () => {
  const pick = pickWith({ listUsers: scripted(listOf(['alice', 'bob'], true)).listUsers });
  await pick.load();
  choose(pick, 'alice');
  assert.equal(pick.value(), 'alice');
  type(pick, '   ');
  assert.equal(pick.value(), 'alice');
  type(pick, ' carol ');
  assert.equal(pick.value(), ' carol ');
});

test('choosing empties the typed name, and both kinds of change are told', async () => {
  let told = 0;
  const pick = pickWith({ listUsers: scripted(listOf(['alice', 'bob'], true)).listUsers, onChange: () => { told += 1; } });
  await pick.load();
  type(pick, 'carol');
  assert.equal(told, 1);
  choose(pick, 'bob');
  assert.equal(told, 2);
  assert.equal(pick.typedInput.value, '');
  assert.equal(pick.value(), 'bob');
});

test('a second load drops the answer of the first', async () => {
  const net = held();
  const pick = pickWith({ listUsers: net.listUsers });
  const first = pick.load();
  const second = pick.load();
  net.waiting[1](listOf(['new']));
  await second;
  net.waiting[0]({ status: 503, body: null });
  await first;
  assert.deepEqual(namesOf(pick), ['new']);
  assert.deepEqual(typedShown(pick), [true, true, true]);
  assert.equal(pick.listed(), true);
});

test('a name chosen before stays chosen when the new list has it, and not when it has not', async () => {
  const net = scripted(listOf(['alice', 'bob']), listOf(['bob', 'carol']), listOf(['carol']));
  const pick = pickWith({ listUsers: net.listUsers });
  await pick.load();
  choose(pick, 'bob');
  await pick.load();
  assert.equal(pick.select.value, 'bob');
  assert.equal(pick.value(), 'bob');
  await pick.load();
  assert.equal(pick.select.value, '');
  assert.equal(pick.value(), '');
});

test('a ready list after a failed one hides the typed field and empties it', async () => {
  const pick = pickWith({ listUsers: scripted({ status: 503, body: null }, listOf(['alice'])).listUsers });
  await pick.load();
  type(pick, 'carol');
  await pick.load();
  assert.deepEqual(typedShown(pick), [true, true, true]);
  assert.equal(pick.typedInput.value, '');
  assert.equal(pick.note.textContent, '');
  assert.equal(pick.value(), '');
});

test('a hostile name stands in the list as text', async () => {
  const pick = pickWith({ listUsers: scripted(listOf([HOSTILE])).listUsers });
  await pick.load();
  assert.deepEqual(namesOf(pick), [HOSTILE]);
  choose(pick, HOSTILE);
  assert.equal(pick.value(), HOSTILE);
});
