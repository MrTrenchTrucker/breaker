import test from 'node:test';
import assert from 'node:assert/strict';
import { mountTranscriptions } from '../../main/resources/web/js/transcriptions-view.js';
import { DEK } from './transcriptions-fixtures.mjs';

// Delete-all view tests, part 1: visibility, the proposed words, the typed-word check and cancel.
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
    set: () => { throw new Error('innerHTML was set'); },
  });
  Object.defineProperty(element, 'outerHTML', {
    get: () => '',
    set: () => { throw new Error('outerHTML was set'); },
  });
  element.insertAdjacentHTML = () => { throw new Error('insertAdjacentHTML was called'); };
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

// A fake transcriptions-calls object that records every call it is given.
function netOf(answers = {}) {
  const calls = [];
  const net = {
    calls,
    listTranscriptions: async (token, since) => {
      calls.push({ op: 'list', token, since });
      return answers.list ?? { status: 200, body: { items: [], next: null, more: false } };
    },
    listOlder: async (token, olderThan) => {
      calls.push({ op: 'older', token, olderThan });
      return answers.older ?? { status: 200, body: { items: [], next: null, more: false } };
    },
    deleteTranscription: async (token, clientId) => {
      calls.push({ op: 'delete', token, clientId });
      return answers.delete ?? { status: 204, body: null };
    },
  };
  return net;
}

async function flush() {
  for (let i = 0; i < 30; i += 1) await Promise.resolve();
}

const WORD = 'DELETE ALL';
const SENTENCE = 'This deletes every transcription in your account, not only the rows the search shows. This cannot be undone. Type DELETE ALL to confirm.';

function fakeFlowOf({ rows = [], deleteAll = async () => 'ok' } = {}) {
  const log = { deleteAll: [], search: [] };
  const createFlow = (deps) => {
    const { getToken, render } = deps;
    return {
      load: async () => {
        await null;
        const token = getToken();
        if (token === null || token === '') {
          render.showSignedOut();
          return 'signed_out';
        }
        render.showRows(rows);
        return 'ok';
      },
      loadOlder: async () => 'ok',
      search: (term) => { log.search.push(term); return []; },
      copyText: async () => 'copy_failed',
      deleteOne: async () => 'ok',
      deleteAll: async (token) => {
        log.deleteAll.push(token);
        return deleteAll(token, render);
      },
    };
  };
  return { createFlow, log };
}

function mountWithFlow(fake, { getToken = () => 'tok-abc' } = {}) {
  const root = fakeElement('root');
  const signedOut = [];
  mountTranscriptions(root, {
    getToken,
    onSignedOut: () => { signedOut.push(undefined); },
    net: netOf(),
    dek: DEK,
    copy: async () => 'COPIED',
    format: (iso) => iso,
    createFlow: fake.createFlow,
  });
  return { root, signedOut };
}

// root.children[3] is the delete-all box, placed after the search field.
function allBox(root) { return root.children[3]; }
function allButton(root) { return allBox(root).children[0]; }
function allConfirm(root) { return allBox(root).children[1]; }
function allWords(root) { return allConfirm(root).children[0]; }
function allInput(root) { return allConfirm(root).children[1]; }
function allConfirmButton(root) { return allConfirm(root).children[2]; }
function allCancelButton(root) { return allConfirm(root).children[3]; }

async function openAllAndType(root, typed) {
  allButton(root).click();
  await flush();
  allInput(root).value = typed;
  allInput(root).input();
  await flush();
}

test('no delete-all control is shown when signed out, and nothing is sent', async () => {
  const fake = fakeFlowOf();
  const { root, signedOut } = mountWithFlow(fake, { getToken: () => '' });
  await flush();
  assert.equal(signedOut.length, 1, 'the view took the signed-out path');
  assert.equal(allBox(root).hidden, true, 'the delete-all box stays hidden when signed out');
  assert.equal(fake.log.deleteAll.length, 0);
});

test('the delete-all control is shown only once the signed-in list is drawn', async () => {
  const { root } = mountWithFlow(fakeFlowOf());
  assert.equal(allBox(root).hidden, true, 'hidden before the list is drawn');
  await flush();
  assert.equal(allBox(root).hidden, false, 'shown after the signed-in load');
});

test('the delete-all words are the proposed list, exactly', async () => {
  const { root } = mountWithFlow(fakeFlowOf());
  await flush();
  assert.equal(allButton(root).textContent, 'Delete all');
  assert.equal(allWords(root).textContent, SENTENCE);
  assert.equal(allWords(root).textContent.includes('not only the rows the search shows'), true);
  assert.equal(allConfirmButton(root).textContent, 'Confirm delete all');
  assert.equal(allCancelButton(root).textContent, 'Cancel');
  assert.equal(allInput(root).placeholder, WORD);
});

test('the confirm stays disabled while the entry is empty', async () => {
  const fake = fakeFlowOf();
  const { root } = mountWithFlow(fake);
  await flush();
  allButton(root).click();
  await flush();
  assert.equal(allConfirm(root).hidden, false, 'the confirm opens');
  assert.equal(allConfirmButton(root).disabled, true);
  assert.equal(fake.log.deleteAll.length, 0);
});

test('the confirm stays disabled for the wrong case', async () => {
  const fake = fakeFlowOf();
  const { root } = mountWithFlow(fake);
  await flush();
  await openAllAndType(root, 'delete all');
  assert.equal(allConfirmButton(root).disabled, true);
  assert.equal(fake.log.deleteAll.length, 0);
});

test('the confirm stays disabled for an extra space, leading, inner or trailing', async () => {
  const { root } = mountWithFlow(fakeFlowOf());
  await flush();
  for (const typed of [' DELETE ALL', 'DELETE  ALL', 'DELETE ALL ']) {
    await openAllAndType(root, typed);
    assert.equal(allConfirmButton(root).disabled, true, 'typed: [' + typed + ']');
  }
});

test('the confirm stays disabled for a 1000-character entry', async () => {
  const { root } = mountWithFlow(fakeFlowOf());
  await flush();
  await openAllAndType(root, WORD + 'x'.repeat(990));
  assert.equal(allConfirmButton(root).disabled, true);
  await openAllAndType(root, 'x'.repeat(1000));
  assert.equal(allConfirmButton(root).disabled, true);
});

test('the exact word enables the confirm', async () => {
  const { root } = mountWithFlow(fakeFlowOf());
  await flush();
  await openAllAndType(root, WORD);
  assert.equal(allConfirmButton(root).disabled, false);
});

test('cancel hides the confirm, clears the entry and sends nothing', async () => {
  const fake = fakeFlowOf();
  const { root } = mountWithFlow(fake);
  await flush();
  await openAllAndType(root, WORD);
  allCancelButton(root).click();
  await flush();
  assert.equal(allConfirm(root).hidden, true);
  assert.equal(allInput(root).value, '');
  assert.equal(allConfirmButton(root).disabled, true);
  assert.equal(fake.log.deleteAll.length, 0, 'cancel sends nothing');
});
