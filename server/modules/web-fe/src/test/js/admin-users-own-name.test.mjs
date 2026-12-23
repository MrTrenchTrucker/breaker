import test from 'node:test';
import assert from 'node:assert/strict';
import { mountAdminUsers } from '../../main/resources/web/js/admin-users-view.js';

const TOKEN = 'session-token-7';

// The page installs a minimal document; the view builds its own elements and
// never looks anything up by id or touches window.
globalThis.document = { createElement(tag) { return fakeElement(tag); } };

// A plain element with the members the view uses: children, listeners, text.
function fakeElement(tag) {
  const element = { tag, children: [], listeners: [], text: '', value: '', disabled: false, hidden: false, className: '' };
  Object.defineProperty(element, 'textContent', { enumerable: true, get() { return element.text; }, set(next) { element.text = next; } });
  Object.defineProperty(element, 'innerHTML', { get: () => '', set: () => { throw new Error('markup write attempted'); } });
  element.appendChild = (child) => { element.children.push(child); return child; };
  element.removeChild = (child) => { const idx = element.children.indexOf(child); if (idx !== -1) { element.children.splice(idx, 1); } return child; };
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  return element;
}

// The list answer the fake server gives for the users route.
function netOf(listAnswer) {
  return {
    setRole: async () => ({ status: 200, body: {} }),
    resetAccount: async () => ({ status: 200, body: {} }),
    listUsers: async () => listAnswer,
  };
}

function listOf(users) {
  return { status: 200, body: { users, truncated: false } };
}

async function flush() { for (let i = 0; i < 30; i += 1) await Promise.resolve(); }

// root.children: 0 username (select), 1 make admin, 2 remove admin, 3 reset, 4 confirm,
// 5 message, 6 role line, 7 code box, 8 own-name line.
function mount({ ownUsername, listAnswer }) {
  const root = fakeElement('root');
  mountAdminUsers(root, { getToken: () => TOKEN, net: netOf(listAnswer), ownUsername });
  return root;
}

// Sets the dropdown value and fires its change listeners, as a browser does.
function choose(root, value) {
  const select = root.children[0];
  select.value = value;
  for (const listener of select.listeners) {
    if (listener.type === 'change') listener.fn();
  }
}

test('an own name that differs only in letter case disables the three action buttons', async () => {
  const root = mount({ ownUsername: () => 'Alice', listAnswer: listOf([{ username: 'alice' }, { username: 'bob' }]) });
  await flush();
  choose(root, 'alice');
  assert.equal(root.children[1].disabled, true, 'Make admin must be unavailable when the chosen name is the own name in another case');
  assert.equal(root.children[2].disabled, true, 'Remove admin must be unavailable when the chosen name is the own name in another case');
  assert.equal(root.children[3].disabled, true, 'Reset account must be unavailable when the chosen name is the own name in another case');
  assert.equal(root.children[8].hidden, false, 'the own-name line must be drawn when the names match ignoring case');
});

test('an upper-case own name also matches a lower-case list entry', async () => {
  const root = mount({ ownUsername: () => 'ALICE', listAnswer: listOf([{ username: 'alice' }, { username: 'bob' }]) });
  await flush();
  choose(root, 'alice');
  assert.equal(root.children[1].disabled, true, 'Make admin must be unavailable for the own name in upper case');
  assert.equal(root.children[3].disabled, true, 'Reset account must be unavailable for the own name in upper case');
  assert.equal(root.children[8].hidden, false, 'the own-name line must be drawn for the upper-case own name');
});

test('a different name keeps the buttons available when the own name differs in case', async () => {
  const root = mount({ ownUsername: () => 'Alice', listAnswer: listOf([{ username: 'alice' }, { username: 'bob' }]) });
  await flush();
  choose(root, 'bob');
  assert.equal(root.children[1].disabled, false, 'Make admin must stay available for another name');
  assert.equal(root.children[2].disabled, false, 'Remove admin must stay available for another name');
  assert.equal(root.children[3].disabled, false, 'Reset account must stay available for another name');
  assert.equal(root.children[8].hidden, true, 'the own-name line must stay hidden for another name');
});

test('a null entry in the users list does not stop the other users being listed', async () => {
  const root = mount({ listAnswer: listOf([null, { username: 'alice' }, { username: 'bob' }]) });
  await flush();
  const select = root.children[0];
  assert.equal(select.children.length, 2, 'the two real users must be listed');
  assert.equal(select.children[0].value, 'alice');
  assert.equal(select.children[0].textContent, 'alice');
  assert.equal(select.children[1].value, 'bob');
  assert.equal(select.children[1].textContent, 'bob');
  assert.equal(select.disabled, false, 'the dropdown must be enabled when real users are listed');
  assert.equal(root.children[1].disabled, false, 'Make admin must be available after a list with a null entry');
});

test('a list made only of null entries shows the empty-state option', async () => {
  const root = mount({ listAnswer: listOf([null, null]) });
  await flush();
  const select = root.children[0];
  assert.equal(select.children.length, 1, 'one empty-state option must be shown');
  assert.equal(select.children[0].textContent, 'No users found');
  assert.equal(select.disabled, true, 'the dropdown must be disabled when no real user is listed');
});

test('a primitive entry in the users list is skipped like a null entry', async () => {
  const root = mount({ listAnswer: listOf(['carol', 7, { username: 'alice' }]) });
  await flush();
  const select = root.children[0];
  assert.equal(select.children.length, 1, 'only the object entry must be listed');
  assert.equal(select.children[0].value, 'alice');
  assert.equal(select.children[0].textContent, 'alice');
});
