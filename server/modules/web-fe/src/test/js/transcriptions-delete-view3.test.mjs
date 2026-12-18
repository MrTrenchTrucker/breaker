import test from 'node:test';
import assert from 'node:assert/strict';
import { mountTranscriptions } from '../../main/resources/web/js/transcriptions-view.js';
import { DEK } from './transcriptions-fixtures.mjs';

// Delete-all view tests, part 3: which answers of a delete-all run apply the typed search
// term again after the reload. Each test gives one answer and checks the term's log.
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
    set: () => { throw new Error('innerHTML must not be set'); },
  });
  Object.defineProperty(element, 'outerHTML', {
    get: () => '',
    set: () => { throw new Error('outerHTML must not be set'); },
  });
  element.insertAdjacentHTML = () => { throw new Error('insertAdjacentHTML must not be called'); };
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

async function flush() {
  for (let i = 0; i < 30; i += 1) await Promise.resolve();
}

// A fake flow whose deleteAll gives back the answer passed to fakeFlowOf, and logs
// every search term the view passes in.
function fakeFlowOf(answer) {
  const log = { deleteAll: 0, search: [] };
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
        render.showRows([]);
        return 'ok';
      },
      loadOlder: async () => 'ok',
      search: (term) => { log.search.push(term); return []; },
      copyText: async () => 'copy_failed',
      deleteOne: async () => 'ok',
      deleteAll: async () => { log.deleteAll += 1; return answer; },
    };
  };
  return { createFlow, log };
}

function mountWithFlow(fake) {
  const root = fakeElement('root');
  mountTranscriptions(root, {
    getToken: () => 'tok-abc',
    onSignedOut: () => {},
    net: {},
    dek: DEK,
    copy: async () => 'COPIED',
    format: (iso) => iso,
    createFlow: fake.createFlow,
  });
  return root;
}

// root.children[2] is the search field, root.children[3] the delete-all box.
function searchOf(root) { return root.children[2]; }
function allBox(root) { return root.children[3]; }
function allButton(root) { return allBox(root).children[0]; }
function allInput(root) { return allBox(root).children[1].children[1]; }
function allConfirmButton(root) { return allBox(root).children[1].children[2]; }

const WORD = 'DELETE ALL';

// Types the term, runs delete all with the typed word, and returns the fake flow.
async function deleteAllAfterTyping(answer) {
  const fake = fakeFlowOf(answer);
  const root = mountWithFlow(fake);
  await flush();
  searchOf(root).value = 'engine';
  searchOf(root).input();
  await flush();
  allButton(root).click();
  await flush();
  allInput(root).value = WORD;
  allInput(root).input();
  await flush();
  allConfirmButton(root).click();
  await flush();
  assert.equal(fake.log.deleteAll, 1, 'the run went through once');
  return fake;
}

test('an ok run re-applies the typed term after the reload', async () => {
  const fake = await deleteAllAfterTyping('ok');
  assert.deepEqual(fake.log.search, ['engine', 'engine'], 'the term is applied again after the reload');
});

test('a partial run re-applies the typed term after the reload', async () => {
  const fake = await deleteAllAfterTyping('partial');
  assert.deepEqual(fake.log.search, ['engine', 'engine'], 'the term is applied again after the reload');
});

test('a maybe_deleted run re-applies the typed term after the reload', async () => {
  const fake = await deleteAllAfterTyping('maybe_deleted');
  assert.deepEqual(fake.log.search, ['engine', 'engine'], 'the term is applied again after the reload');
});

test('a none_deleted run leaves the typed term unapplied', async () => {
  const fake = await deleteAllAfterTyping('none_deleted');
  assert.deepEqual(fake.log.search, ['engine'], 'only the typed term, no re-apply');
});

test('a signed_out run leaves the typed term unapplied', async () => {
  const fake = await deleteAllAfterTyping('signed_out');
  assert.deepEqual(fake.log.search, ['engine'], 'only the typed term, no re-apply');
});

test('a list_failed run leaves the typed term unapplied', async () => {
  const fake = await deleteAllAfterTyping('list_failed');
  assert.deepEqual(fake.log.search, ['engine'], 'only the typed term, no re-apply');
});

test('an empty run leaves the typed term unapplied', async () => {
  const fake = await deleteAllAfterTyping('empty');
  assert.deepEqual(fake.log.search, ['engine'], 'only the typed term, no re-apply');
});

test('an answer the view does not know leaves the typed term unapplied', async () => {
  const fake = await deleteAllAfterTyping('whatever');
  assert.deepEqual(fake.log.search, ['engine'], 'only the typed term, no re-apply');
});

test('a maybe_deleted_unlisted run leaves the typed term unapplied', async () => {
  const fake = await deleteAllAfterTyping('maybe_deleted_unlisted');
  assert.deepEqual(fake.log.search, ['engine'], 'only the typed term, no re-apply');
});

test('a partial_unlisted run leaves the typed term unapplied', async () => {
  const fake = await deleteAllAfterTyping('partial_unlisted');
  assert.deepEqual(fake.log.search, ['engine'], 'only the typed term, no re-apply');
});
