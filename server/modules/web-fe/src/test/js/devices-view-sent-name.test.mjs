import test from 'node:test';
import assert from 'node:assert/strict';
import { mountDevices } from '../../main/resources/web/js/devices-view.js';

const LABEL = 'Unknown device';
const BROWSER_LABEL = 'Firefox on Linux';
const MARKUP = '<b onclick="x()">Tab &amp; "quoted" </b>';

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
    set: () => { throw new Error('innerHTML write attempted'); },
  });
  Object.defineProperty(element, 'outerHTML', {
    get: () => '',
    set: () => { throw new Error('outerHTML write attempted'); },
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
  const calls = [];
  return {
    calls,
    listDevices: async (token) => {
      calls.push({ op: 'list', token });
      return { status: 200, body: { devices } };
    },
    signOutDevice: async () => ({ status: 204, body: null }),
    signOutAllDevices: async () => ({ status: 204, body: null }),
    renameDevice: async () => ({ status: 204, body: null }),
  };
}

async function flush() {
  for (let i = 0; i < 30; i += 1) await Promise.resolve();
}

// root.children[0] is the list; each row's first child is its name span.
function nameTexts(root) {
  return root.children[0].children.map((row) => row.children[0].textContent);
}

async function mountWith(devices) {
  const root = fakeElement('root');
  mountDevices(root, {
    getToken: () => 'tok-abc',
    onSignedOut: () => {},
    net: netOf(devices),
    format: (iso) => iso,
  });
  await flush();
  return root;
}

test('a sent browser label such as Firefox on Linux is shown as exactly that text', async () => {
  const root = await mountWith([
    { id: 'd-1', name: BROWSER_LABEL, last_seen: null, current: false },
  ]);
  assert.deepEqual(nameTexts(root), [BROWSER_LABEL]);
});

test('a row with no name key, or an empty name, shows the Unknown device label', async () => {
  const root = await mountWith([
    { id: 'd-1', last_seen: null, current: false },
    { id: 'd-2', name: '', last_seen: null, current: false },
  ]);
  assert.deepEqual(nameTexts(root), [LABEL, LABEL]);
});

test('a name carrying markup characters is shown as literal text, never as markup', async () => {
  const root = await mountWith([
    { id: 'd-1', name: MARKUP, last_seen: null, current: false },
  ]);
  const nameSpan = root.children[0].children[0].children[0];
  assert.equal(nameSpan.textContent, MARKUP);
  assert.deepEqual(nameSpan.writes, [MARKUP]);
  assert.equal(nameSpan.children.length, 0);
});
