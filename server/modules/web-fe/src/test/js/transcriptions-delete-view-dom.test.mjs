import test from 'node:test';
import assert from 'node:assert/strict';
import { mountTranscriptions } from '../../main/resources/web/js/transcriptions-view.js';
import { DELETE_MESSAGES } from '../../main/resources/web/js/transcriptions-delete.js';
import { MESSAGES } from '../../main/resources/web/js/transcriptions.js';
import { DEK, rowOf } from './transcriptions-fixtures.mjs';

// Delete-all, view level: the real view mounted over the real flow, with a fake net. Each
// test types a term, runs delete all through the confirm word, then reads the DOM after the
// whole run: the message line and the rows drawn in the list. The list is read on mount,
// by the run itself, and by the reload after a stop; the rows are sealed by the real aesgcm
// module through the fixtures.
globalThis.document = {
  createElement(tag) {
    return fakeElement(tag);
  },
};

// A plain element: textContent records every write, the markup setters throw, so
// a view that writes markup fails the test that drives it.
function fakeElement(tag) {
  const element = {
    tag,
    children: [],
    listeners: [],
    writes: [],
    text: '',
    value: '',
    type: '',
    placeholder: '',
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
    set: () => { throw new Error('innerHTML is not allowed'); },
  });
  Object.defineProperty(element, 'outerHTML', {
    get: () => '',
    set: () => { throw new Error('outerHTML is not allowed'); },
  });
  element.insertAdjacentHTML = () => { throw new Error('insertAdjacentHTML is not allowed'); };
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
  element.click = () => {
    for (const listener of element.listeners) {
      if (listener.type === 'click') listener.fn();
    }
  };
  element.input = () => {
    for (const listener of element.listeners) {
      if (listener.type === 'input') listener.fn();
    }
  };
  return element;
}

const WORD = 'DELETE ALL';
const ONE = rowOf({ clientId: 'row-000', text: 'engine one' });
const TWO = rowOf({ clientId: 'row-001', text: 'kitchen' });
const THREE = rowOf({ clientId: 'row-002', text: 'engine two' });
const FOUR = rowOf({ clientId: 'row-003', text: 'engine three' });
const FIVE = rowOf({ clientId: 'row-004', text: 'kitchen two' });
const ALL_ROWS = pageOf([ONE, TWO, THREE]);
const FAILED = { status: 500, body: null };

function pageOf(items) {
  return { status: 200, body: { items, next: null, more: false } };
}

// The list answers come from lists(n), where n counts the list calls (the mount's read is
// the first). The DELETE answers come from deletes(n), where n counts the DELETEs; the
// answer 'network' is a dropped request, which the flow reports as status 0.
function netWith({ lists, deletes }) {
  const counts = { list: 0, delete: 0 };
  const deleted = [];
  const net = {
    listTranscriptions: async () => {
      counts.list += 1;
      return lists(counts.list);
    },
    listOlder: async () => pageOf([]),
    deleteTranscription: async (token, clientId) => {
      counts.delete += 1;
      deleted.push(clientId);
      const answer = deletes(counts.delete);
      if (answer === 'network') throw new Error('connection dropped');
      return { status: answer, body: null };
    },
  };
  return { net, counts, deleted };
}

// The flow awaits a page or a DELETE at each step of a run, so the run is settled by
// letting many microtasks go by. Nothing here waits on a timer.
async function settle() {
  for (let i = 0; i < 300; i += 1) await Promise.resolve();
}

// root.children: 0 the list, 1 the message line, 2 the search field, 3 the delete-all box.
function listOf(root) { return root.children[0]; }
function messageOf(root) { return root.children[1]; }
function searchOf(root) { return root.children[2]; }
function allBox(root) { return root.children[3]; }
function allButton(root) { return allBox(root).children[0]; }
function allEntry(root) { return allBox(root).children[1].children[1]; }
function allConfirmButton(root) { return allBox(root).children[1].children[2]; }

// The text of each row drawn in the list: row.children[0] is the row text.
function textsOf(root) {
  return listOf(root).children.map((rowEl) => rowEl.children[0].textContent);
}

// Mounts the view, types the term, runs delete all through the confirm word, and settles.
// Before the run the list must show the engine rows, so the reads below are known to work.
async function runDeleteAll({ lists, deletes }) {
  const { net, counts } = netWith({ lists, deletes });
  const root = fakeElement('root');
  mountTranscriptions(root, {
    getToken: () => 'tok-abc',
    onSignedOut: () => {},
    net,
    dek: DEK,
    copy: async () => 'COPIED',
    format: (iso) => iso,
  });
  await settle();
  searchOf(root).value = 'engine';
  searchOf(root).input();
  await settle();
  assert.deepEqual(textsOf(root), ['engine one', 'engine two'], 'before the run the term shows the engine rows');
  allButton(root).click();
  await settle();
  allEntry(root).value = WORD;
  allEntry(root).input();
  await settle();
  allConfirmButton(root).click();
  await settle();
  return { root, counts };
}

test('a dropped first DELETE with a reload that lists rows keeps the maybe-deleted sentence and draws the reloaded rows', async () => {
  const { root, counts } = await runDeleteAll({
    lists: (n) => (n <= 2 ? ALL_ROWS : pageOf([TWO, THREE])),
    deletes: () => 'network',
  });
  assert.equal(counts.delete, 1, 'the first DELETE is the only one sent');
  assert.equal(messageOf(root).textContent, DELETE_MESSAGES.maybe_deleted);
  assert.deepEqual(textsOf(root), ['engine two'], 'the reloaded rows, filtered by the term');
});

test('a dropped first DELETE with a failed reload draws no row and keeps the no-list sentence', async () => {
  const { root, counts } = await runDeleteAll({
    lists: (n) => (n <= 2 ? ALL_ROWS : FAILED),
    deletes: () => 'network',
  });
  assert.equal(counts.delete, 1, 'the first DELETE is the only one sent');
  assert.equal(messageOf(root).textContent, DELETE_MESSAGES.maybe_deleted_no_list);
  assert.deepEqual(textsOf(root), [], 'no row is drawn and the old rows are not redrawn');
});

test('a 204 then a 500 with a reload that lists rows keeps the partial sentence and draws the reloaded rows', async () => {
  const { root, counts } = await runDeleteAll({
    lists: (n) => (n <= 2 ? ALL_ROWS : pageOf([TWO, THREE])),
    deletes: (n) => (n === 1 ? 204 : 500),
  });
  assert.equal(counts.delete, 2, 'the run stops at the second DELETE');
  assert.equal(messageOf(root).textContent, MESSAGES.partial);
  assert.deepEqual(textsOf(root), ['engine two'], 'the reloaded rows, filtered by the term');
});

test('a 204 then a 500 with a failed reload draws no row and keeps the partial no-list sentence', async () => {
  const { root, counts } = await runDeleteAll({
    lists: (n) => (n <= 2 ? ALL_ROWS : FAILED),
    deletes: (n) => (n === 1 ? 204 : 500),
  });
  assert.equal(counts.delete, 2, 'the run stops at the second DELETE');
  assert.equal(messageOf(root).textContent, DELETE_MESSAGES.partial_no_list);
  assert.deepEqual(textsOf(root), [], 'no row is drawn and the old rows are not redrawn');
});

test('a dropped first DELETE with an empty reload keeps the maybe-deleted sentence, not the empty words', async () => {
  const { root } = await runDeleteAll({
    lists: (n) => (n <= 2 ? ALL_ROWS : pageOf([])),
    deletes: () => 'network',
  });
  assert.equal(messageOf(root).textContent, DELETE_MESSAGES.maybe_deleted);
  assert.notEqual(messageOf(root).textContent, MESSAGES.empty, 'the empty-list words do not replace the sentence');
  assert.deepEqual(textsOf(root), [], 'the empty reload draws no row');
});

test('a run where every DELETE is 204 draws the reloaded rows through the re-apply and shows no run words', async () => {
  const { root, counts } = await runDeleteAll({
    lists: (n) => (n <= 2 ? ALL_ROWS : pageOf([FOUR, FIVE])),
    deletes: () => 204,
  });
  assert.equal(counts.delete, 3, 'every row is deleted');
  assert.equal(messageOf(root).textContent, '', 'no sentence: the rows are drawn');
  assert.deepEqual(textsOf(root), ['engine three'], 'the reloaded rows, filtered by the term');
});

test('a 204 then a 500 with an empty reload keeps the partial sentence, not the empty words', async () => {
  const { root, counts } = await runDeleteAll({
    lists: (n) => (n <= 2 ? ALL_ROWS : pageOf([])),
    deletes: (n) => (n === 1 ? 204 : 500),
  });
  assert.equal(counts.delete, 2, 'the run stops at the second DELETE');
  assert.equal(messageOf(root).textContent, MESSAGES.partial);
  assert.notEqual(messageOf(root).textContent, MESSAGES.empty, 'the empty-list words do not replace the sentence');
  assert.deepEqual(textsOf(root), [], 'the empty reload draws no row');
});

// A failed reload leaves the flow with no rows (load() sets them to none), so the next search
// keystroke draws nothing from the rows the list held before the run. The real code shows
// MESSAGES.empty for a search over no rows (showRows([]) sets the empty words), so after the
// keystroke the message line reads 'No transcriptions to show.'; this test asserts that as the
// real behaviour and does not treat it as the no-list sentence.
test('a failed reload leaves no rows, so a search keystroke draws none and shows the empty words', async () => {
  const { root } = await runDeleteAll({
    lists: (n) => (n <= 2 ? ALL_ROWS : FAILED),
    deletes: () => 'network',
  });
  assert.equal(messageOf(root).textContent, DELETE_MESSAGES.maybe_deleted_no_list);
  searchOf(root).value = 'kitchen';
  searchOf(root).input();
  await settle();
  assert.equal(listOf(root).children.length, 0, 'the pre-run kitchen row is not drawn');
  assert.equal(messageOf(root).textContent, MESSAGES.empty, 'a search over no rows shows the empty words');
});
