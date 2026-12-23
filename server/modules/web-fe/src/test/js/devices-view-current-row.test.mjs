import test from 'node:test';
import assert from 'node:assert/strict';
import { mountDevices } from '../../main/resources/web/js/devices-view.js';

// The row of the device in use: it shows the This browser label where the other rows show a Sign out button,
// with the label after the last seen line. Other rows keep their Sign out button and Rename button.
const TOKEN = 'tok-abc';
const PHONE_LABEL = 'This browser';

// The page this view mounts into installs a minimal document. The view builds
// its own elements with document.createElement and never looks anything up by
// id and never touches window.
globalThis.document = {
  createElement(tag) {
    return fakeElement(tag);
  },
};

// A plain element: textContent records every write, the markup setters throw,
// so a view that writes markup fails the test that drives it.
function fakeElement(tag) {
  const element = {
    tag,
    children: [],
    listeners: [],
    writes: [],
    text: '',
    disabled: false,
    hidden: false,
  };
  Object.defineProperty(element, 'textContent', {
    enumerable: true,
    get() { return element.text; },
    set(next) {
      element.writes.push(next);
      element.text = next;
    },
  });
  Object.defineProperty(element, 'innerHTML', {
    get: () => '',
    set: () => { throw new Error('innerHTML set attempted'); },
  });
  Object.defineProperty(element, 'outerHTML', {
    get: () => '',
    set: () => { throw new Error('outerHTML set attempted'); },
  });
  element.insertAdjacentHTML = () => { throw new Error('insertAdjacentHTML call attempted'); };
  element.appendChild = (child) => { element.children.push(child); return child; };
  Object.defineProperty(element, 'firstChild', {
    get() { return element.children[0] ?? null; },
  });
  element.removeChild = (child) => {
    const index = element.children.indexOf(child);
    if (index >= 0) element.children.splice(index, 1);
    return child;
  };
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  return element;
}

// A fake device-calls object: the list call answers with the rows it is given.
function netOf(devices) {
  return {
    listDevices: async () => ({ status: 200, body: { devices } }),
    signOutDevice: async () => ({ status: 204, body: null }),
    signOutAllDevices: async () => ({ status: 204, body: null }),
    renameDevice: async () => ({ status: 204, body: null }),
  };
}

async function flush() {
  for (let i = 0; i < 30; i += 1) await Promise.resolve();
}

// root.children[0] is the list; each row is one of its children.
async function mountWith(devices) {
  const root = fakeElement('root');
  mountDevices(root, {
    getToken: () => TOKEN,
    onSignedOut: () => {},
    net: netOf(devices),
    format: (iso) => iso,
  });
  await flush();
  return root;
}

function rowsOf(root) {
  return root.children[0].children;
}

function buttonsNamed(element, text) {
  return element.children.filter((child) => child.tag === 'button' && child.text === text);
}

test('the device in use shows the This browser label in place of the Sign out button', async () => {
  const root = await mountWith([
    { id: 'd-1', name: 'Phone', last_seen: null, current: true },
    { id: 'd-2', name: 'Tablet', last_seen: null, current: false },
  ]);
  const row = rowsOf(root)[0];
  const labels = row.children.filter((child) => child.text === PHONE_LABEL);
  assert.equal(labels.length, 1,
    'the row of the device in use must hold one This browser label; its children read: '
    + row.children.map((child) => String(child.text)).join(' | '));
});

test('the device in use has no Sign out button', async () => {
  const root = await mountWith([
    { id: 'd-1', name: 'Phone', last_seen: null, current: true },
  ]);
  const signOuts = buttonsNamed(rowsOf(root)[0], 'Sign out');
  assert.equal(signOuts.length, 0, 'the row of the device in use holds a Sign out button');
});

test('a row that is not the device in use keeps its Sign out button', async () => {
  const root = await mountWith([
    { id: 'd-2', name: 'Tablet', last_seen: null, current: false },
  ]);
  const signOuts = buttonsNamed(rowsOf(root)[0], 'Sign out');
  assert.equal(signOuts.length, 1, 'the other device row must hold one Sign out button');
});

test('across three rows only the two other devices have a Sign out button', async () => {
  const root = await mountWith([
    { id: 'd-1', name: 'Phone', last_seen: null, current: true },
    { id: 'd-2', name: 'Tablet', last_seen: null, current: false },
    { id: 'd-3', name: 'Laptop', last_seen: null, current: false },
  ]);
  const count = rowsOf(root).reduce((total, row) => total + buttonsNamed(row, 'Sign out').length, 0);
  assert.equal(count, 2, 'Sign out buttons across the three rows: ' + count + ', expected 2');
});

test('the device in use is marked after the last seen line', async () => {
  const root = await mountWith([
    { id: 'd-1', name: 'Phone', last_seen: '2026-01-02T00:00:00Z', current: true },
  ]);
  const children = rowsOf(root)[0].children;
  const seenAt = children.findIndex((child) => Object.prototype.hasOwnProperty.call(child, 'title'));
  const markAt = children.findIndex((child) => child.className === 'current');
  assert.ok(seenAt >= 0, 'the row holds no last seen span');
  assert.ok(markAt > seenAt,
    'the device-in-use mark is at child ' + markAt + ', before the last seen line at child ' + seenAt);
});

test('the device in use keeps its Rename button', async () => {
  const root = await mountWith([
    { id: 'd-1', name: 'Phone', last_seen: null, current: true },
  ]);
  const renames = buttonsNamed(rowsOf(root)[0], 'Rename');
  assert.equal(renames.length, 1, 'the row of the device in use must keep its Rename button');
});

test('only the device in use carries the current class', async () => {
  const root = await mountWith([
    { id: 'd-1', name: 'Phone', last_seen: null, current: true },
    { id: 'd-2', name: 'Tablet', last_seen: null, current: false },
  ]);
  const marked = rowsOf(root).map((row) => row.children.filter((child) => child.className === 'current').length);
  assert.deepEqual(marked, [1, 0], 'current-class children per row: ' + marked.join(','));
});

test('on the device in use the This browser label comes after the signed-in line', async () => {
  const stamp = '2026-01-02T03:04:05Z';
  const root = await mountWith([
    { id: 'd-1', name: 'Phone', last_seen: stamp, current: true, created_at: stamp },
  ]);
  const children = rowsOf(root)[0].children;
  const signedAt = children.findIndex((child) => typeof child.text === 'string' && child.text.startsWith('Signed in on '));
  const labelAt = children.findIndex((child) => child.text === PHONE_LABEL);
  assert.ok(signedAt >= 0, 'the row holds no signed-in line; its children read: '
    + children.map((child) => String(child.text)).join(' | '));
  assert.ok(labelAt > signedAt,
    'the This browser label is at child ' + labelAt + ', before the signed-in line at child ' + signedAt);
});
