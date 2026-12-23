import test from 'node:test';
import assert from 'node:assert/strict';
import { mountDevices } from '../../main/resources/web/js/devices-view.js';
import { mountTranscriptions } from '../../main/resources/web/js/transcriptions-view.js';
import { fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';

globalThis.document = fakeDocument();

const TOKEN = 'action row sample';

// A net stub that answers every call with an empty success, so a view can mount
// without a server.
const NET = new Proxy({}, { get: () => async () => ({ status: 200, data: [] }) });

// A transcription flow stub: the view mounts and draws rows without a server.
const FLOW = () => ({
  load() {},
  search() {},
  deleteOne: async () => 'ok',
  deleteAll: async () => 'ok',
  copyText: async () => {},
});

// The element that holds a child with the given text. Found by its children, not by
// its position in the tree.
function holderOf(root, text) {
  const holder = walk(root).find((element) => element.children.some((child) => child.text === text));
  assert.ok(holder, `no element holds a child with the text "${text}"`);
  return holder;
}

const options = { getToken: () => TOKEN, onSignedOut: () => {}, net: NET, format: (value) => String(value) };

test('the delete confirm on a transcription row is an action row', () => {
  const root = fakeElement('div');
  const { render } = mountTranscriptions(root, { ...options, createFlow: FLOW });
  render.showRows([{
    id: 'row-1', text: 'sample text', created_at: '', created_at_text: '',
    stored_at: '', stored_at_text: '', source: 'local', unreadable: false,
  }]);
  assert.equal(holderOf(root, 'Delete this transcription?').className, 'actions');
});

test('the delete-all confirm on the transcriptions page is an action row', () => {
  const root = fakeElement('div');
  mountTranscriptions(root, { ...options, createFlow: FLOW });
  assert.equal(holderOf(root, 'Confirm delete all').className, 'actions');
});

test('the rename editor on the Devices page is an action row', () => {
  const root = fakeElement('div');
  const { render } = mountDevices(root, options);
  render.showDevices([{ id: 'device-1', name: 'sample', current: false, last_seen: '', last_seen_text: '' }]);
  assert.equal(holderOf(root, 'Save name').className, 'actions');
});
