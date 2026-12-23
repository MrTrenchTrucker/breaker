import test from 'node:test';
import assert from 'node:assert/strict';
import { MESSAGES } from '../../main/resources/web/js/transcriptions.js';
import { mountTranscriptions } from '../../main/resources/web/js/transcriptions-view.js';
import { fakeElement } from './site-dom-fixtures.mjs';

// The Copy control of a History row and the notice it leaves, read through the fake DOM. The app's words are Copy,
// Copied. and Could not copy., the Copy button is the raised primary look, and the notice sits above the rows.

globalThis.document = {
  createElement(tag) {
    return fakeElement(tag);
  },
};

const EMPTY_NET = {
  listTranscriptions: async () => ({ status: 200, body: { items: [], next: null, more: false } }),
  listOlder: async () => ({ status: 200, body: { items: [], next: null, more: false } }),
  deleteTranscription: async () => ({ status: 204, body: null }),
};

async function flush() {
  for (let i = 0; i < 30; i += 1) await Promise.resolve();
}

function row(id, text) {
  return {
    id, text, source: 'local', unreadable: false,
    created_at: '2026-12-19T00:00:00Z', created_at_text: 'Sat 19 Dec', stored_at: '2026-12-19T00:00:00Z', stored_at_text: 'Sat 19 Dec',
  };
}

async function mountRows(rows, copy) {
  const root = fakeElement('root');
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

function listOf(root) {
  return root.children.find((child) => child.children.some((grandchild) => grandchild.className.includes('history-row')));
}

function copyButtonOf(root) {
  const rowEl = listOf(root).children[0];
  return rowEl.children.find((child) => child.tag === 'button' && child.text.startsWith('Copy'));
}

// The line a copy leaves: the direct child of the root that holds the copy words, whichever of the two words it is.
function noticeOf(root) {
  return root.children.find((child) => /copy|copied/i.test(child.text));
}

test('the row Copy button reads Copy and has the raised primary look', async () => {
  const { root } = await mountRows([row('row-1', 'copy me')], async () => 'COPIED');
  const button = root.children.flatMap((child) => child.children).flatMap((child) => child.children)
    .find((child) => child.tag === 'button' && child.text === 'Copy');
  assert.ok(button, 'a row holds a button that reads Copy');
  assert.equal(button.className, 'button-primary');
});

test('a copy leaves the words Copied. in the notice line', async () => {
  const { root } = await mountRows([row('row-1', 'copy me')], async () => 'COPIED');
  copyButtonOf(root).click();
  await flush();
  const notice = noticeOf(root);
  assert.ok(notice, 'a copy leaves a notice line');
  assert.equal(notice.text, 'Copied.');
});

test('a failed copy leaves the words Could not copy. in the notice line', async () => {
  const { root } = await mountRows([row('row-1', 'copy me')], async () => 'FAILED');
  copyButtonOf(root).click();
  await flush();
  const notice = noticeOf(root);
  assert.ok(notice, 'a failed copy leaves a notice line');
  assert.equal(notice.text, 'Could not copy.');
});

test('the notice line is drawn above the list of rows', async () => {
  const { root } = await mountRows([row('row-1', 'copy me')], async () => 'COPIED');
  copyButtonOf(root).click();
  await flush();
  assert.equal(root.children[0].text, 'Copied.', 'the notice is the first child of the view');
  assert.notEqual(root.children[0], listOf(root), 'the list comes after the notice');
});

test('the copied notice takes the sent colour and the notice box look', async () => {
  const { root } = await mountRows([row('row-1', 'copy me')], async () => 'COPIED');
  copyButtonOf(root).click();
  await flush();
  const notice = noticeOf(root);
  assert.ok(notice, 'a copy leaves a notice line');
  assert.ok(notice.className.split(' ').includes('history-notice'), 'the notice carries the history-notice class');
  assert.ok(notice.className.split(' ').includes('is-sent'), 'the copied notice carries the is-sent class');
});

test('a notice is brought into view when it is drawn, and an empty notice is not', async () => {
  const { root, view } = await mountRows([row('row-1', 'copy me')], async () => 'COPIED');
  const asked = [];
  root.children[0].scrollIntoView = (options) => { asked.push(options); };
  copyButtonOf(root).click();
  await flush();
  assert.deepEqual(asked, [{ block: 'nearest' }], 'the copied notice is not brought into view once');
  view.render.showMessage('');
  assert.equal(asked.length, 1, 'an empty notice moves the page');
});

test('a notice with no tone of its own is a failure and takes the danger colour', async () => {
  const { root, view } = await mountRows([row('row-1', 'copy me')], async () => 'COPIED');
  view.render.showMessage(MESSAGES.retry);
  assert.equal(root.children[0].text, MESSAGES.retry);
  assert.equal(root.children[0].className, 'history-notice is-danger');
});

test('the empty sentence is drawn plain, whichever call draws it', async () => {
  const { root, view } = await mountRows([], async () => 'COPIED');
  assert.equal(root.children[0].text, MESSAGES.empty);
  assert.equal(root.children[0].className, '');
  view.render.showMessage(MESSAGES.empty);
  assert.equal(root.children[0].text, MESSAGES.empty);
  assert.equal(root.children[0].className, '', 'the empty sentence sits in a notice box');
});

test('drawing the list again removes the notice and its box', async () => {
  const { root, view } = await mountRows([row('row-1', 'copy me')], async () => 'COPIED');
  copyButtonOf(root).click();
  await flush();
  assert.equal(root.children[0].className, 'history-notice is-sent');
  view.render.showRows([row('row-1', 'copy me')]);
  assert.equal(root.children[0].text, '');
  assert.equal(root.children[0].className, '', 'an empty notice box stays above the list');
});

test('control: a copy calls the copier with the row text', async () => {
  const copied = [];
  const { root } = await mountRows([row('row-1', 'copy me')], async (text) => { copied.push(text); return 'COPIED'; });
  copyButtonOf(root).click();
  await flush();
  assert.deepEqual(copied, ['copy me']);
});
