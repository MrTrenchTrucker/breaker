import test from 'node:test';
import assert from 'node:assert/strict';
import { mountTranscriptions } from '../../main/resources/web/js/transcriptions-view.js';
import { MESSAGES } from '../../main/resources/web/js/transcriptions.js';
import { DEK, CLIENT_A, rowOf } from './transcriptions-fixtures.mjs';
import { fakeElement } from './site-dom-fixtures.mjs';

// The view these tests mount into. The view builds its elements with
// document.createElement; the fake records every write so a test can read the notice
// line and the button state after a click.
globalThis.document = {
  createElement(tag) {
    return fakeElement(tag);
  },
};

function netWithOneRow(text) {
  return {
    listTranscriptions: async () => ({
      status: 200,
      body: { items: [rowOf({ clientId: CLIENT_A, text })], next: null, more: false },
    }),
    listOlder: async () => ({ status: 200, body: { items: [], next: null, more: false } }),
    deleteTranscription: async () => ({ status: 204, body: null }),
  };
}

async function flush() {
  for (let i = 0; i < 30; i += 1) await Promise.resolve();
}

// root.children[0] message, [1] list, [2] search field; the row draws the source tag
// pill at [2] when it is readable, so the copy button sits at [3] with the pill and at
// [2] without it. The helper finds the copy button by the row's pill, either way.
function messageOf(root) { return root.children[0]; }
function copyButtonOf(root) {
  const row = root.children[1].children[0];
  const withPill = row.children.some((child) => child.className === 'source-tag');
  return row.children[withPill ? 3 : 2];
}

function mountView({ copy }) {
  const root = fakeElement('root');
  mountTranscriptions(root, {
    getToken: () => 'tok-abc',
    onSignedOut: () => {},
    net: netWithOneRow('copy me'),
    dek: DEK,
    copy,
    format: (iso) => 'fmt:' + iso,
  });
  return root;
}

test('the copy button disables during the copy and shows the copied notice when the answer lands', async () => {
  let release;
  const gate = new Promise((resolve) => { release = resolve; });
  const written = [];
  const copy = async (text) => { written.push(text); await gate; return 'COPIED'; };
  const root = mountView({ copy });
  await flush();
  const button = copyButtonOf(root);
  button.click();
  await flush();
  assert.equal(button.disabled, true, 'the button is disabled while the copy runs');
  release();
  await flush();
  assert.equal(button.disabled, false, 'the button is enabled again after the copy');
  assert.deepEqual(written, ['copy me'], 'the copy uses the row text');
  assert.equal(messageOf(root).textContent, MESSAGES.copied);
});

test('the copy button shows the copy-failed notice when the copy fails', async () => {
  const root = mountView({ copy: async () => 'FAILED' });
  await flush();
  const button = copyButtonOf(root);
  button.click();
  await flush();
  assert.equal(messageOf(root).textContent, MESSAGES.copy_failed);
  assert.equal(button.disabled, false, 'the button is enabled again after a failed copy');
});
