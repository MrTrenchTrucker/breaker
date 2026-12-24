import test from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { createSelectField, fillUserOptions, readUserList, SELECT_WORDS } from '../../main/resources/web/js/select-field.js';

// The shared drop-down of the website: its label, its class, the filling of a user list and the reading of the answer
// of the users route. The look is held by select-look.test.mjs.

function fakeElement(tag) {
  const element = { tag, children: [], textContent: '', value: '', disabled: false, selected: false, className: '' };
  element.appendChild = (child) => { element.children.push(child); return child; };
  element.removeChild = (child) => { element.children.splice(element.children.indexOf(child), 1); return child; };
  return element;
}

const document = { createElement: fakeElement };
const field = (extra) => createSelectField({ document, id: 'some-id', label: 'User', ...extra });
const fill = (select, users, extra) => fillUserOptions({ document, select, users, ...extra });
const shown = (select) => select.children.map((option) => [option.value, option.textContent]);

test('field: the label names the drop-down and is tied to it', () => {
  const { label, select } = field();
  assert.equal(label.tag, 'label');
  assert.equal(label.textContent, 'User');
  assert.equal(select.tag, 'select');
  assert.equal(select.id, 'some-id');
  assert.equal(label.htmlFor, select.id, 'the label points at the drop-down');
  assert.equal(select.ariaLabel, 'User');
  assert.equal(select.children.length, 0);
  assert.equal(select.disabled, false);
});

test('field: the class is select-field, with the extra class behind it', () => {
  assert.equal(field().select.className, 'select-field');
  assert.equal(field({ className: 'other-field' }).select.className, 'select-field other-field');
});

test('fill: the names stand in the given order, value and words alike', () => {
  const { select } = field();
  select.disabled = true;
  assert.equal(fill(select, [{ username: 'bob' }, { username: 'alice' }, {}]), 3);
  assert.deepEqual(shown(select), [['bob', 'bob'], ['alice', 'alice'], ['', '']]);
  assert.equal(select.disabled, false);
  assert.equal(select.children.some((option) => option.disabled), false);
});

test('fill: a placeholder stands first, is chosen and cannot be picked', () => {
  const { select } = field();
  select.value = 'stale';
  assert.equal(fill(select, [{ username: 'alice' }], { placeholder: 'Choose one' }), 1);
  assert.deepEqual(shown(select), [['', 'Choose one'], ['alice', 'alice']]);
  assert.equal(select.children[0].disabled, true);
  assert.equal(select.children[0].selected, true);
  assert.equal(select.value, '');
});

test('fill: an entry that is no object is left out', () => {
  const { select } = field();
  assert.equal(fill(select, [null, 7, 'x', { username: 'alice' }]), 1);
  assert.deepEqual(shown(select), [['alice', 'alice']]);
});

test('fill: without a name one dead line says so and the drop-down is off', () => {
  for (const users of [[], [null, 'x'], null, undefined, { username: 'alice' }]) {
    const { select } = field();
    assert.equal(fill(select, users, { placeholder: 'Choose one' }), 0);
    assert.deepEqual(shown(select), [['', SELECT_WORDS.none]]);
    assert.equal(select.children[0].disabled, true);
    assert.equal(select.children[0].selected, true);
    assert.equal(select.disabled, true);
  }
});

test('fill: a second fill leaves no old option behind', () => {
  const { select } = field();
  fill(select, [{ username: 'alice' }, { username: 'bob' }]);
  fill(select, [{ username: 'carol' }]);
  assert.deepEqual(shown(select), [['carol', 'carol']]);
  fill(select, []);
  assert.deepEqual(shown(select), [['', SELECT_WORDS.none]]);
  fill(select, [{ username: 'dave' }]);
  assert.deepEqual(shown(select), [['dave', 'dave']]);
  assert.equal(select.disabled, false);
});

test('words: the two sentences of the drop-down', () => {
  assert.equal(SELECT_WORDS.loading, 'Loading users\u2026');
  assert.equal(SELECT_WORDS.none, 'No users found');
  assert.equal(Object.isFrozen(SELECT_WORDS), true);
});

test('list: a good answer is unwrapped and a cut list is named', () => {
  const users = [{ username: 'alice' }];
  assert.deepEqual(readUserList({ users, truncated: false }), { users, truncated: false });
  assert.deepEqual(readUserList({ users, truncated: true }), { users, truncated: true });
});

test('list: without the word true the list is not cut', () => {
  for (const truncated of [undefined, 'true', 1]) {
    assert.equal(readUserList({ users: [], truncated }).truncated, false);
  }
});

test('list: a body that is not a user list answers null', () => {
  for (const body of [null, undefined, 'users', 7, [], {}, { users: 'alice' }, { users: null }]) {
    assert.equal(readUserList(body), null);
  }
});

test('users view: the list of the users panel is the shared drop-down, named User', async () => {
  globalThis.document = { createElement: (tag) => ({ ...fakeElement(tag), addEventListener() {} }) };
  const { mountAdminUsers } = await import('../../main/resources/web/js/admin-users-view.js');
  const root = fakeElement('root');
  mountAdminUsers(root, { getToken: () => null, onSignedOut() {}, net: {} });
  const select = root.children[0];
  assert.equal(select.tag, 'select');
  assert.equal(select.id, 'admin-users-select');
  assert.equal(select.ariaLabel, 'User');
  assert.equal(select.className, 'select-field');
  assert.equal(select.disabled, true);
  assert.equal(select.children[0].textContent, SELECT_WORDS.loading);
});

const WEB = new URL('../../main/resources/web/', import.meta.url);

test('page: the users part says Pick a user and names its list with a label', () => {
  const page = readFileSync(new URL('index.html', WEB), 'utf8');
  assert.ok(page.includes('<p class="note">Pick a user, then give or take away the admin role, or reset the account.'));
  assert.ok(!page.includes('Type a username, then'));
  assert.ok(page.includes('<label class="select-label" for="admin-users-select">User</label><div id="admin-users-root" class="admin-users"></div>'));
});

test('one maker: createElement of a select stands in select-field.js alone', () => {
  const made = [];
  for (const name of readdirSync(new URL('js/', WEB), { recursive: true })) {
    if (!name.endsWith('.js') || name.startsWith('vendor')) continue;
    const source = readFileSync(new URL('js/' + name, WEB), 'utf8');
    for (const match of source.matchAll(/createElement\(\s*(['"`])select\1\s*\)/g)) made.push(name);
  }
  assert.deepEqual(made, ['select-field.js']);
});
