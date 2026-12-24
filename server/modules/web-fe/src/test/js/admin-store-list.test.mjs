import test from 'node:test';
import assert from 'node:assert/strict';
import { mountAdminStore } from '../../main/resources/web/js/admin-store-view.js';

// The user list of the store panel: the names of the server, and what counts when the list is cut or cannot be read.

const ONE = "Delete this user's transcriptions";
const questionOne = (name) => 'Delete all of ' + name + "'s saved transcriptions, on the server and on their phones? This cannot be undone.";

function fakeElement(tag) {
  const element = {
    tag, children: [], listeners: [], textContent: '', className: '', value: '', disabled: false, hidden: false,
  };
  element.appendChild = (child) => { element.children.push(child); return child; };
  element.removeChild = (child) => {
    element.children.splice(element.children.indexOf(child), 1);
    return child;
  };
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  return element;
}
globalThis.document = { createElement: fakeElement };

function fire(element, type) {
  for (const listener of element.listeners) if (listener.type === type) listener.fn();
}
async function flush() {
  for (let i = 0; i < 40; i += 1) await Promise.resolve();
}
function all(node) {
  return [node, ...node.children.flatMap(all)];
}
const listOf = (names, truncated = false) => async () => ({
  status: 200, body: { users: names.map((username) => ({ username })), truncated },
});

async function mount(listUsers) {
  const calls = [];
  const root = fakeElement('div');
  const view = mountAdminStore(root, {
    getToken: () => 'tok',
    onSignedOut() {},
    net: { clearStore: async (token, options) => { calls.push(options); return { status: 200, body: { cleared: 1 } }; } },
    listUsers,
  });
  await flush();
  const nodes = () => all(root);
  const form = root.children[0];
  const select = nodes().find((node) => node.tag === 'select');
  const typed = nodes().find((node) => node.tag === 'input');
  const note = nodes().find((node) => node.tag === 'p');
  const oneButton = nodes().find((node) => node.textContent === ONE);
  const message = nodes().find((node) => node.className === 'store-status');
  const question = nodes().find((node) => node.className === 'actions');
  const [words, confirm] = question.children;
  const press = async (button) => { fire(button, 'click'); await flush(); };
  const choose = (name) => { select.value = name; fire(select, 'change'); };
  const names = () => select.children.filter((option) => !option.disabled).map((option) => option.value);
  return { view, form, select, typed, note, oneButton, message, question, words, confirm, press, choose, names, calls };
}

test('the list holds exactly the names of the server, in its order, and nothing is chosen', async () => {
  const given = ['zoe', 'alice', 'Bob'];
  const view = await mount(listOf(given));
  assert.deepEqual(view.names(), given);
  assert.equal(view.select.value, '', 'no name is chosen at the start');
  assert.equal(view.select.children[0].textContent, 'Choose a user');
  assert.equal(view.select.children[0].disabled, true);
  assert.equal(view.select.disabled, false);
  assert.equal(view.typed.hidden, true);
  assert.equal(view.note.hidden, true);
});

test('the list has the label User name', async () => {
  const view = await mount(listOf(['alice']));
  const label = view.form.children[0];
  assert.equal(label.tag, 'label');
  assert.equal(label.textContent, 'User name');
  assert.equal(label.className, 'store-label');
  assert.equal(label.htmlFor, 'store-user');
  assert.equal(view.select.id, 'store-user');
  assert.equal(view.select.ariaLabel, 'User name');
  assert.equal(view.form.children[1], view.select);
});

test('with nothing chosen the button says to choose a user and sends nothing', async () => {
  const view = await mount(listOf(['alice', 'bob']));
  await view.press(view.oneButton);
  assert.equal(view.message.textContent, 'Choose a user first.');
  assert.equal(view.question.hidden, true);
  await view.press(view.confirm);
  assert.equal(view.calls.length, 0);
});

test('the chosen name is the one in the question and in the call', async () => {
  const view = await mount(listOf(['alice', 'bob']));
  view.choose('bob');
  await view.press(view.oneButton);
  assert.equal(view.words.textContent, questionOne('bob'));
  await view.press(view.confirm);
  assert.deepEqual(view.calls, [{ username: 'bob', confirm: true }]);
});

test('a cut list shows the typed field and its line, and a typed name counts', async () => {
  const view = await mount(listOf(['alice'], true));
  assert.equal(view.note.hidden, false);
  assert.equal(view.note.textContent, 'Not all users are shown. Type the name.');
  assert.equal(view.typed.hidden, false);
  view.choose('alice');
  view.typed.value = '  yann ';
  fire(view.typed, 'input');
  await view.press(view.oneButton);
  assert.equal(view.words.textContent, questionOne('yann'));
  await view.press(view.confirm);
  assert.deepEqual(view.calls, [{ username: 'yann', confirm: true }]);
});

test('a list that cannot be read shows the typed field and its line, and the typed name is named', async () => {
  const view = await mount(async () => ({ status: 503, body: null }));
  assert.equal(view.note.hidden, false);
  assert.equal(view.note.textContent, 'The user list could not be read. Type the name.');
  assert.equal(view.typed.hidden, false);
  assert.equal(view.select.disabled, true);
  await view.press(view.oneButton);
  assert.equal(view.message.textContent, 'Type a user name first.');
  view.typed.value = 'alice';
  fire(view.typed, 'input');
  await view.press(view.oneButton);
  assert.equal(view.words.textContent, questionOne('alice'));
  await view.press(view.confirm);
  assert.deepEqual(view.calls, [{ username: 'alice', confirm: true }]);
});

test('reloadUsers reads the list again', async () => {
  let names = ['alice'];
  const view = await mount((token) => listOf(names)(token));
  names = ['alice', 'carol'];
  await view.view.reloadUsers();
  assert.deepEqual(view.names(), ['alice', 'carol']);
});
