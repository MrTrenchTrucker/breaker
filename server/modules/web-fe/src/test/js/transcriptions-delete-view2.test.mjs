import test from 'node:test';
import assert from 'node:assert/strict';
import { mountTranscriptions } from '../../main/resources/web/js/transcriptions-view.js';
import { DEK } from './transcriptions-fixtures.mjs';

// Delete-all view tests, part 2: the confirmed run, its guards, the search re-apply and sign-out.
const HOSTILE = '<img src=x onerror=alert(1)>';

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
// root.children[0] is the list, root.children[2] the search field.
function listOf(root) { return root.children[0]; }
function searchOf(root) { return root.children[2]; }

const WORD = 'DELETE ALL';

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
      deleteAll: async (...args) => {
        log.deleteAll.push(args);
        return deleteAll(undefined, render);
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

async function openAllAndType(root, typed) {
  allButton(root).click();
  await flush();
  allInput(root).value = typed;
  allInput(root).input();
  await flush();
}

test('the confirm runs the flow deleteAll once, with no argument', async () => {
  const fake = fakeFlowOf();
  const { root } = mountWithFlow(fake);
  await flush();
  await openAllAndType(root, WORD);
  allConfirmButton(root).click();
  await flush();
  // The flow's deleteAll takes no arguments, so the view calls it once with an empty list.
  assert.deepEqual(fake.log.deleteAll, [[]]);
});

test('a wrong entry sent by a click on the confirm runs nothing', async () => {
  const fake = fakeFlowOf();
  const { root } = mountWithFlow(fake);
  await flush();
  await openAllAndType(root, 'delete all');
  allConfirmButton(root).click();
  await flush();
  assert.equal(fake.log.deleteAll.length, 0, 'the typed word is checked before any run');
});

test('a double click on the confirm runs one delete-all', async () => {
  let release = () => {};
  const fake = fakeFlowOf({
    deleteAll: () => new Promise((resolve) => { release = () => resolve('ok'); }),
  });
  const { root } = mountWithFlow(fake);
  await flush();
  await openAllAndType(root, WORD);
  allConfirmButton(root).click();
  allConfirmButton(root).click();
  await flush();
  assert.equal(fake.log.deleteAll.length, 1, 'the second click is refused while the run goes');
  release();
  await flush();
});

test('a run disables the delete-all button and the confirm, then enables the button again', async () => {
  let release = () => {};
  const fake = fakeFlowOf({
    deleteAll: () => new Promise((resolve) => { release = () => resolve('ok'); }),
  });
  const { root } = mountWithFlow(fake);
  await flush();
  await openAllAndType(root, WORD);
  allConfirmButton(root).click();
  await flush();
  assert.equal(allButton(root).disabled, true, 'the button is disabled during the run');
  assert.equal(allConfirmButton(root).disabled, true, 'the confirm is disabled during the run');
  release();
  await flush();
  assert.equal(allButton(root).disabled, false, 'the button is enabled after the run');
});

test('after an ok run the view re-applies the typed search term', async () => {
  const fake = fakeFlowOf();
  const { root } = mountWithFlow(fake);
  await flush();
  searchOf(root).value = 'engine';
  searchOf(root).input();
  await flush();
  await openAllAndType(root, WORD);
  allConfirmButton(root).click();
  await flush();
  assert.deepEqual(fake.log.search, ['engine', 'engine'], 'the term is applied again after the run');
});

test('a run that answers partial re-applies the term after the reload', async () => {
  const fake = fakeFlowOf({ deleteAll: async () => 'partial' });
  const { root } = mountWithFlow(fake);
  await flush();
  searchOf(root).value = 'engine';
  searchOf(root).input();
  await flush();
  await openAllAndType(root, WORD);
  allConfirmButton(root).click();
  await flush();
  assert.deepEqual(fake.log.search, ['engine', 'engine'], 'the term is applied again after the reload');
});

test('a run that deleted nothing does not re-apply the typed search term', async () => {
  const fake = fakeFlowOf({ deleteAll: async () => 'none_deleted' });
  const { root } = mountWithFlow(fake);
  await flush();
  searchOf(root).value = 'engine';
  searchOf(root).input();
  await flush();
  await openAllAndType(root, WORD);
  allConfirmButton(root).click();
  await flush();
  assert.deepEqual(fake.log.search, ['engine'], 'none_deleted is not ok: no re-apply');
});

test('a run that signs out hides the delete-all control', async () => {
  const fake = fakeFlowOf({
    deleteAll: async (token, render) => { render.showSignedOut(); return 'signed_out'; },
  });
  const { root, signedOut } = mountWithFlow(fake);
  await flush();
  await openAllAndType(root, WORD);
  allConfirmButton(root).click();
  await flush();
  assert.equal(signedOut.length, 1, 'the view signed out');
  assert.equal(allBox(root).hidden, true, 'the control is hidden after sign-out');
});

test('a delete-all confirm with no token signs out and sends nothing', async () => {
  let token = 'tok-abc';
  const fake = fakeFlowOf();
  const { root, signedOut } = mountWithFlow(fake, { getToken: () => token });
  await flush();
  await openAllAndType(root, WORD);
  token = '';
  allConfirmButton(root).click();
  await flush();
  assert.equal(fake.log.deleteAll.length, 0, 'nothing is sent without a token');
  assert.equal(signedOut.length, 1);
});

test('a hostile row text stays literal through a delete-all run', async () => {
  const hostile = { id: 'a', text: HOSTILE, stored_at: '2026-10-11T12:00:05.000Z', stored_at_text: 'when', unreadable: false };
  const fake = fakeFlowOf({ rows: [hostile] });
  const { root } = mountWithFlow(fake);
  await flush();
  await openAllAndType(root, WORD);
  allConfirmButton(root).click();
  await flush();
  const rowText = listOf(root).children[0].children[0];
  assert.equal(rowText.textContent, HOSTILE);
  assert.equal(rowText.writes.length, 1, 'the row text is written once, as text');
  assert.equal(allWords(root).textContent.includes(HOSTILE), false);
});
