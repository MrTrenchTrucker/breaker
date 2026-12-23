import test from 'node:test';
import assert from 'node:assert/strict';
import { mountTranscriptions } from '../../main/resources/web/js/transcriptions-view.js';
import { fakeElement } from './site-dom-fixtures.mjs';
import { applyFold, isLong } from '../../main/resources/web/js/transcript-fold.js';

// The fold of a History row, read through the fake DOM. The fake lays a text out at 40 characters a line and 20 px a
// line, and a clamped element shows at most six lines, the way the CSS line clamp does. A row of six lines or fewer
// has no Show all button; a row of seven lines is folded to six and offers Show all; Show all opens that row in place.

const CLAMP = 'history-text-clamped';
const CHARS_PER_LINE = 40;
const PX_PER_LINE = 20;
const FOLD = 6;

function classesOf(element) {
  return new Set(String(element.className || '').split(/\s+/).filter(Boolean));
}

// The fake element with a classList and the two measures the fold reads: scrollHeight is the whole text, clientHeight
// is the text as drawn, six lines at most while the clamp class is on.
function shim(element) {
  element.classList = {
    add(name) { const set = classesOf(element); set.add(name); element.className = [...set].join(' '); },
    remove(name) { const set = classesOf(element); set.delete(name); element.className = [...set].join(' '); },
    contains(name) { return classesOf(element).has(name); },
  };
  Object.defineProperty(element, 'scrollHeight', {
    get() { return Math.max(1, Math.ceil(element.text.length / CHARS_PER_LINE)) * PX_PER_LINE; },
  });
  Object.defineProperty(element, 'clientHeight', {
    get() {
      const lines = Math.max(1, Math.ceil(element.text.length / CHARS_PER_LINE));
      return (classesOf(element).has(CLAMP) ? Math.min(lines, FOLD) : lines) * PX_PER_LINE;
    },
  });
  return element;
}

globalThis.document = {
  createElement(tag) {
    return shim(fakeElement(tag));
  },
};

// Lines of text of the given count: each line is CHARS_PER_LINE characters.
function linesOf(count, fill = 'x') {
  return fill.repeat(CHARS_PER_LINE * count);
}

function row(id, text, source = 'local') {
  return {
    id, text, source, unreadable: false,
    created_at: '2026-12-19T00:00:00Z', created_at_text: 'Sat 19 Dec', stored_at: '2026-12-19T00:00:00Z', stored_at_text: 'Sat 19 Dec',
  };
}

const EMPTY_NET = {
  listTranscriptions: async () => ({ status: 200, body: { items: [], next: null, more: false } }),
  listOlder: async () => ({ status: 200, body: { items: [], next: null, more: false } }),
  deleteTranscription: async () => ({ status: 204, body: null }),
};

async function flush() {
  for (let i = 0; i < 30; i += 1) await Promise.resolve();
}

// The list is the child of the root that holds the rows; it is found by its rows, not by its position.
function listOf(root) {
  return root.children.find((child) => child.children.some((grandchild) => classesOf(grandchild).has('history-row')));
}

function rowsOf(root) {
  return listOf(root).children;
}

function buttonsOf(rowEl) {
  return rowEl.children.filter((child) => child.tag === 'button');
}

function copyOf(rowEl) {
  return buttonsOf(rowEl).find((button) => button.text.startsWith('Copy'));
}

function toggleOf(rowEl) {
  return buttonsOf(rowEl).find((button) => button.text === 'Show all' || button.text === 'Hide');
}

function textOf(rowEl) {
  return rowEl.children[0];
}

async function mountRows(rows, copy = async () => 'COPIED') {
  const root = shim(fakeElement('root'));
  const view = mountTranscriptions(root, {
    getToken: () => 'tok-abc',
    onSignedOut() {},
    net: EMPTY_NET,
    dek: new Uint8Array(32),
    copy,
    format: (iso) => String(iso),
  });
  await flush();
  view.render.showRows(rows);
  return { root, view };
}

test('a text of six lines or fewer has no Show all button', async () => {
  const { root } = await mountRows([row('row-1', linesOf(FOLD))]);
  const rowEl = rowsOf(root)[0];
  const toggle = toggleOf(rowEl);
  assert.ok(toggle, 'the row holds a Show all button');
  assert.equal(toggle.hidden, true, 'a text of six lines shows no middle button');
  assert.equal(textOf(rowEl).classList.contains(CLAMP), false, 'a text of six lines is not folded');
});

test('a text of seven lines is folded to six lines and offers Show all', async () => {
  const { root } = await mountRows([row('row-1', linesOf(FOLD + 1))]);
  const rowEl = rowsOf(root)[0];
  const toggle = toggleOf(rowEl);
  assert.ok(toggle, 'the row holds a Show all button');
  assert.equal(toggle.hidden, false, 'a text of seven lines shows its middle button');
  assert.equal(toggle.text, 'Show all');
  assert.equal(textOf(rowEl).classList.contains(CLAMP), true, 'a text of seven lines is folded');
});

test('Show all opens the row in place, and Hide folds it again', async () => {
  const { root } = await mountRows([row('row-1', linesOf(FOLD + 1)), row('row-2', 'short')]);
  const before = rowsOf(root);
  const rowEl = before[0];
  const text = textOf(rowEl);
  const toggle = toggleOf(rowEl);
  assert.ok(toggle, 'the row holds a Show all button');
  toggle.click();
  await flush();
  assert.equal(textOf(rowEl), text, 'the text element is kept, not drawn again');
  assert.equal(text.classList.contains(CLAMP), false, 'the opened text shows every line');
  assert.equal(toggle.text, 'Hide', 'the opened row offers Hide');
  toggle.click();
  await flush();
  assert.equal(text.classList.contains(CLAMP), true, 'Hide folds the text again');
  assert.equal(toggle.text, 'Show all');
});

test('an opened row stays open when the list is drawn without it and then with it again', async () => {
  const long = row('row-1', linesOf(FOLD + 1));
  const { root, view } = await mountRows([long]);
  toggleOf(rowsOf(root)[0]).click();
  view.render.showRows([row('row-2', 'short')]);
  view.render.showRows([long]);
  const rowEl = rowsOf(root)[0];
  assert.equal(textOf(rowEl).classList.contains(CLAMP), false, 'the opened row is folded again by a redraw');
  assert.equal(toggleOf(rowEl).text, 'Hide');
  assert.equal(toggleOf(rowEl).hidden, false);
});

test('the row buttons read Copy, Show all and Delete in that order', async () => {
  const { root } = await mountRows([row('row-1', linesOf(FOLD + 1))]);
  const labels = buttonsOf(rowsOf(root)[0]).map((button) => button.text);
  assert.deepEqual(labels, ['Copy', 'Show all', 'Delete']);
});

test('toggling one row keeps the list and the other rows unchanged', async () => {
  const { root } = await mountRows([row('row-1', linesOf(FOLD + 1)), row('row-2', linesOf(FOLD + 2))]);
  const list = listOf(root);
  const second = rowsOf(root)[1];
  const secondText = textOf(second).text;
  const toggle = toggleOf(rowsOf(root)[0]);
  assert.ok(toggle, 'the first row holds a Show all button');
  toggle.click();
  await flush();
  assert.equal(listOf(root), list, 'the list is kept');
  assert.equal(rowsOf(root)[1], second, 'the other row is kept');
  assert.equal(textOf(second).text, secondText, 'the other row keeps its text');
  assert.equal(textOf(second).classList.contains(CLAMP), true, 'the other row keeps its fold');
});

test('control: Copy sends the whole text of a folded row', async () => {
  const copied = [];
  const full = linesOf(FOLD + 3, 'w');
  const { root } = await mountRows([row('row-1', full)], async (text) => { copied.push(text); return 'COPIED'; });
  copyOf(rowsOf(root)[0]).click();
  await flush();
  assert.deepEqual(copied, [full]);
});

test('a blank transcription shows the blank words in muted text', async () => {
  const { root } = await mountRows([row('row-1', '   ')]);
  const text = textOf(rowsOf(root)[0]);
  assert.equal(text.text, '(nothing was heard)');
  assert.equal(text.classList.contains('is-blank'), true, 'the blank words carry the is-blank class');
});

// A row that is hidden or not laid out measures zero heights. Such a text is not long, so it is not
// clamped and its words are drawn whole; a clamped text always offers its Show all button.
test('a text with no height is never clamped, and a clamped text always offers Show all', () => {
  const unlaid = fakeElement('span');
  unlaid.scrollHeight = 0;
  unlaid.clientHeight = 0;
  const unlaidToggle = fakeElement('button');
  const long = isLong(unlaid);
  assert.equal(long, false, 'a text with no height is not long');
  applyFold(unlaid, unlaidToggle, long, false);
  assert.equal(classesOf(unlaid).has(CLAMP), false, 'a text with no height is not clamped');
  assert.equal(unlaidToggle.hidden, true, 'a text with no height shows no middle button');
  for (const isOpen of [false, true]) {
    for (const isLongText of [false, true]) {
      const text = fakeElement('span');
      const toggle = fakeElement('button');
      applyFold(text, toggle, isLongText, isOpen);
      if (classesOf(text).has(CLAMP)) {
        assert.equal(toggle.hidden, false, 'a clamped text shows its middle button');
        assert.equal(toggle.text, 'Show all', 'a clamped text offers Show all');
      }
    }
  }
});
