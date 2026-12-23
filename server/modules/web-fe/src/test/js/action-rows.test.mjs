import test from 'node:test';
import assert from 'node:assert/strict';
import { mountDevices } from '../../main/resources/web/js/devices-view.js';
import { mountAdminStore } from '../../main/resources/web/js/admin-store-view.js';
import { mountAdminTokens } from '../../main/resources/web/js/admin-tokens-view.js';
import { mountAdminUsers } from '../../main/resources/web/js/admin-users-view.js';
import { fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';

globalThis.document = fakeDocument();

const TOKEN = 'action row sample';

// A net stub that answers every call with an empty success, so a view can mount
// without a server.
const NET = new Proxy({}, { get: () => async () => ({ status: 200, data: [] }) });

// The confirm row of a view: the element that holds a danger button and a Cancel
// button side by side. Found by its children, not by its position in the tree.
function confirmRow(root) {
  const row = walk(root).find((element) =>
    element.children.some((child) => child.tag === 'button' && child.className === 'button-danger')
    && element.children.some((child) => child.tag === 'button' && child.text === 'Cancel'));
  assert.ok(row, 'no confirm row holds a danger button and Cancel');
  return row;
}

const options = { getToken: () => TOKEN, onSignedOut: () => {}, net: NET, format: (value) => String(value) };

test('the sign-out confirm on the Devices page is an action row', () => {
  const root = fakeElement('div');
  mountDevices(root, options);
  assert.equal(confirmRow(root).className, 'actions');
});

test('the clear confirm on the store page is an action row', () => {
  const root = fakeElement('div');
  mountAdminStore(root, options);
  assert.equal(confirmRow(root).className, 'actions');
});

test('the revoke confirm on the tokens page is an action row', () => {
  const root = fakeElement('div');
  mountAdminTokens(root, options);
  assert.equal(confirmRow(root).className, 'actions');
});

test('the reset confirm on the users page is an action row', () => {
  const root = fakeElement('div');
  mountAdminUsers(root, { ...options, ownUsername: 'someone else' });
  assert.equal(confirmRow(root).className, 'actions');
});
