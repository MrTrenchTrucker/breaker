import test from 'node:test';
import assert from 'node:assert/strict';
import { mountDevices } from '../../main/resources/web/js/devices-view.js';

const PREFIX = 'Signed in on ';
const STAMP = '2026-01-02T03:04:05Z';
const HOSTILE = '<img src=x onerror=alert(1)>';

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

async function mountWith(devices, format = (iso) => iso) {
  const root = fakeElement('root');
  mountDevices(root, {
    getToken: () => 'tok-abc',
    onSignedOut: () => {},
    net: netOf(devices),
    format,
  });
  await flush();
  return root;
}

// root.children[0] is the list; each entry is one device row.
function rowsOf(root) {
  return root.children[0].children;
}

function textsOf(row) {
  return row.children.map((child) => child.textContent);
}

function signedSpansOf(row) {
  return row.children.filter((child) => child.textContent.startsWith(PREFIX));
}

test('a row with created_at shows one signed-in span after the last-seen span, with the raw stamp as title', async () => {
  const root = await mountWith(
    [{ id: 'd-1', name: 'Phone', last_seen: STAMP, current: true, created_at: STAMP }],
    (iso) => 'fmt:' + iso,
  );
  const row = rowsOf(root)[0];
  const spans = signedSpansOf(row);
  assert.equal(spans.length, 1, 'exactly one signed-in span: ' + textsOf(row).join(' | '));
  assert.equal(spans[0].textContent, PREFIX + 'fmt:' + STAMP);
  assert.equal(spans[0].title, STAMP, 'the raw stamp is the title');
  const seenAt = row.children.findIndex((child) => child.textContent === 'fmt:' + STAMP);
  assert.ok(seenAt >= 0, 'the last-seen span is in the row');
  assert.equal(row.children.indexOf(spans[0]), seenAt + 1, 'the signed-in span follows the last-seen span');
});

test('a row without created_at shows no signed-in text and no undefined text', async () => {
  const root = await mountWith([{ id: 'd-1', name: 'Phone', last_seen: STAMP, current: false }]);
  const texts = textsOf(rowsOf(root)[0]);
  assert.equal(texts.some((text) => text.includes('Signed in on')), false, texts.join(' | '));
  assert.equal(texts.some((text) => text.includes('undefined')), false, texts.join(' | '));
});

test('a null, empty or numeric created_at is treated as absent', async () => {
  // 0 and 5 are numbers that Date.parse also reads as dates, so only the type check refuses them.
  for (const created of [null, '', 0, 5, 1700000000000]) {
    const root = await mountWith(
      [{ id: 'd-1', name: 'Phone', last_seen: STAMP, current: false, created_at: created }],
      (iso) => 'fmt:' + iso,
    );
    const texts = textsOf(rowsOf(root)[0]);
    assert.equal(texts.some((text) => text.includes('Signed in on')), false,
      'created_at ' + JSON.stringify(created) + ' showed: ' + texts.join(' | '));
    assert.equal(texts.some((text) => text.includes('undefined')), false,
      'created_at ' + JSON.stringify(created) + ' showed undefined: ' + texts.join(' | '));
  }
});

// The page formatter gives an unparseable stamp back as its raw text (site-text.js, formatStamp). The
// identity formatter stands in for that branch here, because site-text.js loads the vendor crypto
// bundle, which is not part of the tree that these tests run in.
test('a created_at that does not parse as a date shows nothing, not the raw text', async () => {
  const unreadable = 'not a date';
  const root = await mountWith(
    [{ id: 'd-1', name: 'Phone', last_seen: STAMP, current: false, created_at: unreadable }],
    (iso) => iso,
  );
  const texts = textsOf(rowsOf(root)[0]);
  assert.equal(texts.some((text) => text.includes('Signed in on')), false, texts.join(' | '));
  assert.equal(texts.some((text) => text.includes(unreadable)), false, texts.join(' | '));
});

test('a created_at whose formatted text is markup is written as literal text', async () => {
  const root = await mountWith(
    [{ id: 'd-1', name: 'Phone', last_seen: null, current: false, created_at: STAMP }],
    () => HOSTILE,
  );
  const spans = signedSpansOf(rowsOf(root)[0]);
  assert.equal(spans.length, 1, 'exactly one signed-in span');
  assert.deepEqual(spans[0].writes, [PREFIX + HOSTILE]);
  assert.equal(spans[0].children.length, 0);
});

test('two rows, one with created_at and one without: only the first shows the signed-in span', async () => {
  const root = await mountWith(
    [
      { id: 'd-1', name: 'Phone', last_seen: STAMP, current: true, created_at: STAMP },
      { id: 'd-2', name: 'Tablet', last_seen: STAMP, current: false },
    ],
    (iso) => 'fmt:' + iso,
  );
  const [first, second] = rowsOf(root);
  assert.equal(signedSpansOf(first).length, 1, 'the first row shows the signed-in span');
  assert.equal(signedSpansOf(second).length, 0, 'the second row shows no signed-in span');
  assert.equal(textsOf(second).some((text) => text.includes('undefined')), false, textsOf(second).join(' | '));
});
