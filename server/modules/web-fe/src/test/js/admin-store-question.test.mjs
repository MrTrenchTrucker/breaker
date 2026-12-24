import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { mountAdminStore } from '../../main/resources/web/js/admin-store-view.js';

// The question of the store panel: its words, where it stands, what has to happen before anything is sent.

const ONE = "Delete this user's transcriptions";
const ALL = "Delete all users' transcriptions";
const questionOne = (name) => 'Delete all of ' + name + "'s saved transcriptions, on the server and on their phones? This cannot be undone.";
const QUESTION_ALL = "Delete every user's saved transcriptions, on the server and on their phones? This cannot be undone.";

let focused = null;

// A strict fake: an element has one parent, so a node has to be taken out before it is put somewhere else.
function fakeElement(tag) {
  const element = {
    tag, children: [], parent: null, listeners: [], textContent: '', className: '', value: '',
    disabled: false, hidden: false,
  };
  element.appendChild = (child) => {
    assert.equal(child.parent, null, 'a node was appended while it still stands elsewhere');
    child.parent = element;
    element.children.push(child);
    return child;
  };
  element.removeChild = (child) => {
    const index = element.children.indexOf(child);
    assert.ok(index >= 0, 'removeChild was given a node that is not a child');
    element.children.splice(index, 1);
    child.parent = null;
    return child;
  };
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  element.focus = () => { focused = element; };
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

async function mount({ names = ['alice', 'bob'], truncated = false } = {}) {
  const calls = [];
  const root = fakeElement('div');
  mountAdminStore(root, {
    getToken: () => 'tok',
    onSignedOut() {},
    net: { clearStore: async (token, options) => { calls.push(options); return { status: 200, body: { cleared: 3 } }; } },
    listUsers: async () => ({ status: 200, body: { users: names.map((username) => ({ username })), truncated } }),
  });
  await flush();
  const nodes = () => all(root);
  const form = root.children[0];
  const select = nodes().find((node) => node.tag === 'select');
  const typed = nodes().find((node) => node.tag === 'input');
  const oneButton = nodes().find((node) => node.textContent === ONE);
  const allButton = nodes().find((node) => node.textContent === ALL);
  const message = nodes().find((node) => node.className === 'store-status');
  const question = nodes().find((node) => node.className === 'actions');
  const [words, confirm, cancel] = question.children;
  const choose = (name) => { select.value = name; fire(select, 'change'); };
  const press = async (button) => { fire(button, 'click'); await flush(); };
  return { root, calls, form, select, typed, oneButton, allButton, message, question, words, confirm, cancel, choose, press };
}

test('the question for one user stands under its button, word for word, and nothing is sent before Delete', async () => {
  const view = await mount();
  assert.equal(view.question.hidden, true);
  assert.equal(view.confirm.textContent, 'Delete');
  view.choose('bob');
  focused = null;
  await view.press(view.oneButton);
  assert.equal(view.question.hidden, false);
  assert.equal(view.words.textContent, questionOne('bob'));
  assert.equal(view.confirm.textContent, 'Delete');
  assert.equal(view.cancel.textContent, 'Cancel');
  assert.equal(view.question.parent, view.form, 'the question stands in the form row');
  assert.equal(view.form.children.indexOf(view.question), view.form.children.indexOf(view.oneButton) + 1,
    'the question stands directly behind its button');
  assert.equal(focused, view.cancel, 'the focus stands on Cancel');
  assert.equal(view.calls.length, 0, 'nothing is sent before the confirm');
  await view.press(view.confirm);
  assert.deepEqual(view.calls, [{ username: 'bob', confirm: true }]);
  assert.equal(view.question.hidden, true);
  assert.equal(view.message.textContent, 'Deleted transcriptions: 3.');
});

test('the question for all users stands under its button and before the message, and sends no name', async () => {
  const view = await mount();
  view.choose('alice');
  focused = null;
  await view.press(view.allButton);
  assert.equal(view.words.textContent, QUESTION_ALL);
  assert.equal(view.confirm.textContent, 'Delete all');
  assert.equal(view.cancel.textContent, 'Cancel');
  assert.deepEqual(view.root.children, [view.form, view.allButton, view.question, view.message]);
  assert.equal(focused, view.cancel, 'the focus stands on Cancel');
  assert.equal(view.calls.length, 0, 'nothing is sent before the confirm');
  await view.press(view.confirm);
  assert.deepEqual(view.calls, [{ username: null, confirm: true }]);
  assert.deepEqual(view.root.children, [view.form, view.allButton, view.message, view.question]);
});

test('the question moves to the button pressed last and each time says its own words', async () => {
  const view = await mount();
  view.choose('alice');
  await view.press(view.oneButton);
  await view.press(view.allButton);
  assert.equal(view.question.parent, view.root);
  assert.equal(view.form.children.includes(view.question), false);
  await view.press(view.oneButton);
  assert.equal(view.question.parent, view.form);
  assert.equal(view.words.textContent, questionOne('alice'));
  assert.equal(view.confirm.textContent, 'Delete');
  assert.deepEqual(view.root.children, [view.form, view.allButton, view.message]);
});

test('Cancel sends nothing, closes the question and gives the focus back to the button', async () => {
  const view = await mount();
  view.choose('alice');
  for (const button of [view.oneButton, view.allButton]) {
    await view.press(button);
    focused = null;
    await view.press(view.cancel);
    assert.equal(view.question.hidden, true);
    assert.equal(focused, button);
    await view.press(view.confirm);
    assert.equal(view.calls.length, 0, 'cancel sends nothing, also not later');
  }
});

test('after the confirm the focus goes back to the button that asked', async () => {
  const view = await mount();
  view.choose('alice');
  for (const button of [view.oneButton, view.allButton]) {
    await view.press(button);
    focused = null;
    await view.press(view.confirm);
    assert.equal(focused, button);
  }
  assert.equal(view.calls.length, 2);
});

test('choosing another user closes the question for one user and nothing can be sent', async () => {
  const view = await mount();
  view.choose('alice');
  await view.press(view.oneButton);
  view.choose('bob');
  assert.equal(view.question.hidden, true, 'the question closes when another user is chosen');
  await view.press(view.confirm);
  assert.equal(view.calls.length, 0, 'nothing can be sent for the choice of before');
  await view.press(view.oneButton);
  assert.equal(view.words.textContent, questionOne('bob'));
  await view.press(view.confirm);
  assert.deepEqual(view.calls, [{ username: 'bob', confirm: true }]);
});

test('typing a name closes the question for one user', async () => {
  const view = await mount({ truncated: true });
  view.choose('alice');
  await view.press(view.oneButton);
  view.typed.value = 'carol';
  fire(view.typed, 'input');
  assert.equal(view.question.hidden, true);
  await view.press(view.confirm);
  assert.equal(view.calls.length, 0);
});

test('choosing a user leaves the question for all users open', async () => {
  const view = await mount();
  await view.press(view.allButton);
  view.choose('bob');
  assert.equal(view.question.hidden, false);
  await view.press(view.confirm);
  assert.deepEqual(view.calls, [{ username: null, confirm: true }]);
});

test('a name with markup and a name with $& stand in the question as they are', async () => {
  for (const name of ['<img src=x onerror=alert(1)>', 'a$&b$$c']) {
    const view = await mount({ names: [name] });
    view.choose(name);
    await view.press(view.oneButton);
    assert.equal(view.words.textContent, questionOne(name));
    await view.press(view.confirm);
    assert.deepEqual(view.calls, [{ username: name, confirm: true }]);
  }
});

test('the sheet draws the question in the form row like the one for all users', () => {
  const css = readFileSync(new URL('../../main/resources/web/css/admin-store-look.css', import.meta.url), 'utf8')
    .replace(/\/\*[\s\S]*?\*\//g, '');
  const rules = css.split('}').map((chunk) => chunk.split('{'));
  const bodiesOf = (selector) => rules
    .filter(([selectors]) => selectors.split(',').map((one) => one.trim()).includes(selector))
    .map((rule) => rule[1]).join(';');
  assert.match(bodiesOf('.store-section > .store-row > .actions'), /background\s*:\s*var\(--color-surface\)/);
  assert.match(bodiesOf('.store-section > .store-row > .actions'), /flex\s*:\s*1 1 100%/);
  assert.match(bodiesOf('.store-section > .store-row > .actions > span'), /overflow-wrap\s*:\s*anywhere/);
});

test('the list of users takes half of the row, written without a length of its own', () => {
  const css = readFileSync(new URL('../../main/resources/web/css/admin-store-look.css', import.meta.url), 'utf8')
    .replace(/\/\*[\s\S]*?\*\//g, '');
  const rule = css.split('}').find((chunk) => chunk.split('{')[0].trim() === '.store-section > .store-row > select');
  assert.match(rule.split('{')[1], /flex\s*:\s*1 1 50%\s*;/);
});

test('the sheet keeps a large space between the two delete buttons', () => {
  const css = readFileSync(new URL('../../main/resources/web/css/admin-store-look.css', import.meta.url), 'utf8')
    .replace(/\/\*[\s\S]*?\*\//g, '');
  const rule = css.split('}').find((chunk) => chunk.split('{')[0].trim() === '.store-section > button');
  assert.ok(rule, 'the button for all users has no rule of its own');
  assert.match(rule.split('{')[1], /margin-top\s*:\s*var\(--space-l\)\s*;/);
});
