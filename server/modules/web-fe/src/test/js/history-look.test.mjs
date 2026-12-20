import test from 'node:test';
import assert from 'node:assert/strict';
import { mountTranscriptions } from '../../main/resources/web/js/transcriptions-view.js';
import { mountClearTranscriptions } from '../../main/resources/web/js/clear-transcriptions-mount.js';
import { fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';

// The History view and the Settings clear section, drawn by the real view code. A button's look is read from its
// class, and every look class must be one that css/controls.css defines.

globalThis.document = fakeDocument();

const LOOK_CLASSES = ['button-primary', 'button-outline', 'button-danger'];
const ROWS = [{ id: 'row-1', text: 'Hello there', stored_at_text: 'Today', stored_at: '2026-12-19T00:00:00Z', unreadable: false }];

function buttonsLabelled(root, label) {
  return walk(root).filter((element) => element.tag === 'button' && element.text === label);
}

function oneButton(root, label) {
  const found = buttonsLabelled(root, label);
  assert.equal(found.length, 1, `the "${label}" button is drawn ${found.length} times`);
  return found[0];
}

function mountHistory() {
  const root = fakeElement('section');
  const view = mountTranscriptions(root, {
    getToken: () => 'token',
    onSignedOut() {},
    net: {},
    dek: new Uint8Array(32),
    copy: async () => 'COPIED',
    format: (value) => value,
    createFlow: () => ({
      load() {},
      search() {},
      deleteAll: async () => 'ok',
      deleteOne: async () => 'ok',
      copyText: async () => 'COPIED',
    }),
  });
  return { root, view };
}

test('history: the Delete all button is a danger button', () => {
  const { root } = mountHistory();
  assert.equal(oneButton(root, 'Delete all').className, 'button-danger');
});

test('history: the Confirm delete all button is a danger button', async () => {
  const { root } = mountHistory();
  await oneButton(root, 'Delete all').click();
  assert.equal(oneButton(root, 'Confirm delete all').className, 'button-danger');
});

test('history: the Cancel button of the delete-all confirm is an outline button', () => {
  const { root } = mountHistory();
  assert.equal(oneButton(root, 'Cancel').className, 'button-outline');
});

test('history: the row Delete button and the row confirm Delete button are danger buttons', () => {
  const { root, view } = mountHistory();
  view.render.showRows(ROWS);
  const deletes = buttonsLabelled(root, 'Delete');
  assert.equal(deletes.length, 2, 'a row holds its Delete button and the Delete button of its confirm');
  for (const button of deletes) assert.equal(button.className, 'button-danger');
});

test('history: the row Copy text button is an outline button', () => {
  const { root, view } = mountHistory();
  view.render.showRows(ROWS);
  const copies = buttonsLabelled(root, 'Copy text');
  assert.equal(copies.length, 1);
  assert.equal(copies[0].className, 'button-outline');
});

test('history: the row confirm Cancel button is an outline button', () => {
  const { root, view } = mountHistory();
  view.render.showRows(ROWS);
  const list = root.children[0];
  const cancels = walk(list).filter((element) => element.tag === 'button' && element.text === 'Cancel');
  assert.equal(cancels.length, 1);
  assert.equal(cancels[0].className, 'button-outline');
});

test('history: every button of the history view carries a look class that controls.css defines', async () => {
  const { root, view } = mountHistory();
  view.render.showRows(ROWS);
  await oneButton(root, 'Delete all').click();
  const buttons = walk(root).filter((element) => element.tag === 'button');
  assert.ok(buttons.length > 0, 'the history view has buttons');
  for (const button of buttons) {
    assert.ok(LOOK_CLASSES.includes(button.className), `button "${button.text}" has the class "${button.className}"`);
  }
});

test('settings: the Delete all button of Clear my transcriptions is a danger button', () => {
  const root = fakeElement('section');
  mountClearTranscriptions(root, {
    session: { dek: () => new Uint8Array(32), getToken: () => 'token' },
    fetchFn: async () => { throw new Error('no call is made while the section mounts'); },
    onSignedOut() {},
    document: globalThis.document,
  });
  assert.equal(oneButton(root, 'Delete all').className, 'button-danger');
});

test('history: a row from the phone shows the Phone tag pill', () => {
  const { root, view } = mountHistory();
  view.render.showRows([{ id: 'row-1', text: 'Hello there', stored_at_text: 'Today', stored_at: '2026-12-19T00:00:00Z', unreadable: false, source: 'local' }]);
  const pills = walk(root).filter((element) => element.className === 'source-tag');
  assert.equal(pills.length, 1, 'the row draws exactly one tag pill');
  assert.equal(pills[0].text, 'Phone');
});

test('history: a row from the server shows the Server tag pill', () => {
  const { root, view } = mountHistory();
  view.render.showRows([{ id: 'row-1', text: 'Hello there', stored_at_text: 'Today', stored_at: '2026-12-19T00:00:00Z', unreadable: false, source: 'server' }]);
  const pills = walk(root).filter((element) => element.className === 'source-tag');
  assert.equal(pills.length, 1, 'the row draws exactly one tag pill');
  assert.equal(pills[0].text, 'Server');
});

test('history: a row that cannot be read shows no tag pill', () => {
  const { root, view } = mountHistory();
  view.render.showRows([{ id: 'row-1', text: 'cannot be read', stored_at_text: 'Today', stored_at: '2026-12-19T00:00:00Z', unreadable: true, source: null }]);
  const pills = walk(root).filter((element) => element.className === 'source-tag');
  assert.equal(pills.length, 0, 'the unreadable row draws no tag pill');
});
