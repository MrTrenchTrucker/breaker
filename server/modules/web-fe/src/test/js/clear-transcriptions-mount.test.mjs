import { test } from 'node:test';
import assert from 'node:assert/strict';

// Set up global document BEFORE importing modules that use it
// makeElement must be at module scope for the closure to capture it
function makeElement(tagName) {
  const el = {
    tagName: tagName.toUpperCase(),
    _children: [],
    _parent: null,
    _attrs: {},
    _text: '',
    id: '',
    classList: { contains: () => false, add: () => {}, remove: () => {} },
    setAttribute(n, v) { this._attrs[n] = v; },
    getAttribute(n) { return this._attrs[n]; },
    removeAttribute(n) { delete this._attrs[n]; },
    appendChild(child) {
      this._children.push(child);
      child._parent = this;
    },
    get children() { return this._children; },
    get textContent() { return this._text; },
    set textContent(v) { this._text = String(v); },
    get hidden() { return this._attrs.hidden === '' || this._attrs.hidden === true; },
    set hidden(v) { this._attrs.hidden = v ? '' : undefined; },
    get disabled() { return this._attrs.disabled === '' || this._attrs.disabled === true; },
    set disabled(v) { this._attrs.disabled = v ? '' : undefined; },
    get value() { return this._attrs.value || ''; },
    set value(v) { this._attrs.value = String(v); },
    get placeholder() { return this._attrs.placeholder || ''; },
    set placeholder(v) { this._attrs.placeholder = String(v); },
    get type() { return this._attrs.type || ''; },
    set type(v) { this._attrs.type = String(v); },
    addEventListener(name, handler) {
      this['on' + name] = handler;
    },
    dispatchEvent(ev) {
      const handler = this['on' + ev.type];
      if (handler) handler(ev);
      return true;
    },
    click() {
      const handler = this.onclick;
      if (handler) handler({ type: 'click', target: this });
    },
    get style() { return {}; },
  };
  return el;
}

globalThis.document = {
  createElement(tag) { return makeElement(tag); },
  createTextNode(text) {
    return { nodeType: 3, textContent: text };
  },
};

import { mountClearTranscriptions } from '../../main/resources/web/js/clear-transcriptions-mount.js';
import { MESSAGES } from '../../main/resources/web/js/transcriptions.js';

function makeRoot() {
  const root = {
    _children: [],
    appendChild(child) {
      this._children.push(child);
      child._parent = this;
    },
    get children() { return this._children; },
  };
  const doc = {
    createElement(tag) { return makeElement(tag); },
    createTextNode(text) {
      return { nodeType: 3, textContent: text };
    },
  };
  return { root, doc };
}

function makeSession(signedIn = true, token = 'test-token') {
  return {
    dek: () => signedIn ? 'test-dek' : null,
    getToken: () => token,
  };
}

// The section, its body, and the parts of the body the view builds: the button, the confirm
// box (its words, the entry, the confirm button) and the result line at the end.
function parts(root) {
  const section = root.children[0];
  const body = section.children[1];
  const confirmDiv = body.children[1];
  return {
    section,
    body,
    button: body.children[0],
    confirmDiv,
    entry: confirmDiv.children[1],
    confirmButton: confirmDiv.children[2],
    message: body.children[2],
  };
}

test('mountClearTranscriptions mounts nothing when not signed in', () => {
  const { root, doc } = makeRoot();
  const session = makeSession(false);
  const onSignedOut = () => {};
  mountClearTranscriptions(root, { session, fetchFn: async () => {}, onSignedOut, document: doc });
  assert.equal(root.children.length, 0, 'no section mounted when signed out');
});

test('mountClearTranscriptions mounts section with heading and delete-all control when signed in', () => {
  const { root, doc } = makeRoot();
  const session = makeSession(true);
  const onSignedOut = () => {};
  mountClearTranscriptions(root, { session, fetchFn: async () => {}, onSignedOut, document: doc });
  assert.equal(root.children.length, 1, 'one section mounted');
  const section = root.children[0];
  assert.equal(section.tagName, 'SECTION');
  assert.equal(section.children.length, 2, 'section has heading and body');
  assert.equal(section.children[0].tagName, 'H3');
  assert.equal(section.children[0].textContent, 'Clear my transcriptions');
  const body = section.children[1];
  // body should have the delete-all button and confirm div (from mountDeleteAll), then the result line
  assert.ok(body.children.length >= 3, 'body has delete-all button, confirm div and result line');
  const button = body.children[0];
  assert.equal(button.tagName, 'BUTTON');
  assert.equal(button.textContent, 'Delete all');
});

test('mountClearTranscriptions wires deleteAll to call onSignedOut when token is empty', async () => {
  const { root, doc } = makeRoot();
  let token = 'test-token';
  let tokenReads = 0;
  let signedOutCalled = false;

  const session = {
    dek: () => 'test-dek',
    getToken: () => { tokenReads++; return token; },
  };

  const onSignedOut = () => { signedOutCalled = true; };

  // Mount with a real fetch that will fail (no server), but we only care about the token check
  mountClearTranscriptions(root, { session, fetchFn: async () => { throw new Error('no server'); }, onSignedOut, document: doc });

  const { button, confirmDiv, entry, confirmButton } = parts(root);

  // Click the delete-all button to open the confirm
  button.click();
  await Promise.resolve();
  assert.equal(confirmDiv.hidden, false, 'confirm is shown after button click');

  // Type the confirm word so the confirm button is enabled
  entry.value = 'DELETE ALL';
  entry.dispatchEvent({ type: 'input' });
  await Promise.resolve();

  // Clear the token, then click confirm
  token = '';
  confirmButton.click();
  await Promise.resolve();

  // The view should have read the token and called onSignedOut
  assert.equal(tokenReads, 1, 'token read once at confirm click');
  assert.equal(signedOutCalled, true, 'onSignedOut called when token is empty');
  assert.equal(confirmDiv.hidden, true, 'confirm is hidden after click with no token');
});

test('mountClearTranscriptions confirm input requires DELETE ALL to enable confirm button', async () => {
  const { root, doc } = makeRoot();
  const session = makeSession(true);
  const onSignedOut = () => {};

  mountClearTranscriptions(root, { session, fetchFn: async () => {}, onSignedOut, document: doc });

  const { button, entry, confirmButton } = parts(root);

  button.click();
  await Promise.resolve();

  // Confirm button should be disabled initially
  assert.equal(confirmButton.disabled, true, 'confirm button disabled before typing');

  // Type partial word
  entry.value = 'DELETE';
  entry.dispatchEvent({ type: 'input' });
  await Promise.resolve();
  assert.equal(confirmButton.disabled, true, 'confirm button disabled with partial word');

  // Type full word
  entry.value = 'DELETE ALL';
  entry.dispatchEvent({ type: 'input' });
  await Promise.resolve();
  assert.equal(confirmButton.disabled, false, 'confirm button enabled with exact word');
});

test('mountClearTranscriptions confirm click with token calls flow.deleteAll', async () => {
  const { root, doc } = makeRoot();
  let tokenReads = 0;
  let deleteAllCalled = false;
  let listCalled = false;

  const session = {
    dek: () => 'test-dek',
    getToken: () => { tokenReads++; return 'valid-token'; },
  };

  const onSignedOut = () => {};

  const fetchFn = async (url, opts) => {
    if (opts.method === 'GET' && url.endsWith('/v1/transcriptions')) {
      listCalled = true;
      return new Response(JSON.stringify({ items: [{ client_id: 'id1', deleted: false }], more: false, next: '' }), { status: 200 });
    }
    if (opts.method === 'DELETE' && url.startsWith('/v1/transcriptions/')) {
      deleteAllCalled = true;
      return new Response(null, { status: 204 });
    }
    throw new Error('unexpected fetch: ' + url);
  };

  mountClearTranscriptions(root, { session, fetchFn, onSignedOut, document: doc });

  const { button, confirmDiv, entry, confirmButton } = parts(root);

  button.click();
  await Promise.resolve();
  assert.equal(confirmDiv.hidden, false, 'confirm is shown after button click');

  entry.value = 'DELETE ALL';
  entry.dispatchEvent({ type: 'input' });
  await Promise.resolve();
  assert.equal(confirmButton.disabled, false, 'confirm button enabled');

  confirmButton.click();
  // Wait for the full async flow: list -> delete -> reload
  await new Promise(r => setTimeout(r, 50));

  // The token is read at the confirm click in the view, by the flow for the run, and by the flow
  // for the reload after the delete.
  assert.equal(tokenReads, 3, 'token read at confirm click, at the run and at the reload');
  assert.equal(listCalled, true, 'listTranscriptions request made');
  assert.equal(deleteAllCalled, true, 'deleteTranscription request made');
});

test('mountClearTranscriptions after a successful delete the result sentence is in the page', async () => {
  const { root, doc } = makeRoot();
  const session = makeSession(true, 'valid-token');
  let listCalls = 0;

  // The first list has one transcription; the reload after the delete lists none.
  const fetchFn = async (url, opts) => {
    if (opts.method === 'GET' && url.endsWith('/v1/transcriptions')) {
      listCalls++;
      const items = listCalls === 1 ? [{ client_id: 'id1', deleted: false }] : [];
      return new Response(JSON.stringify({ items, more: false, next: '' }), { status: 200 });
    }
    if (opts.method === 'DELETE' && url.startsWith('/v1/transcriptions/')) {
      return new Response(null, { status: 204 });
    }
    throw new Error('unexpected fetch: ' + url);
  };

  mountClearTranscriptions(root, { session, fetchFn, onSignedOut: () => {}, document: doc });

  const { button, entry, confirmButton, message } = parts(root);
  button.click();
  await Promise.resolve();
  entry.value = 'DELETE ALL';
  entry.dispatchEvent({ type: 'input' });
  await Promise.resolve();
  confirmButton.click();
  await new Promise(r => setTimeout(r, 50));

  assert.equal(message.tagName, 'P', 'the result line is a paragraph');
  assert.equal(message.getAttribute('role'), 'status', 'the result line announces itself');
  assert.equal(message.textContent, 'Your transcriptions were deleted.', 'the success sentence is in the page');
});

test('mountClearTranscriptions a refused first delete shows the flow sentence in the page', async () => {
  const { root, doc } = makeRoot();
  const session = makeSession(true, 'valid-token');
  let signedOutCalled = false;

  const fetchFn = async (url, opts) => {
    if (opts.method === 'GET' && url.endsWith('/v1/transcriptions')) {
      return new Response(JSON.stringify({ items: [{ client_id: 'id1', deleted: false }], more: false, next: '' }), { status: 200 });
    }
    if (opts.method === 'DELETE' && url.startsWith('/v1/transcriptions/')) {
      return new Response(null, { status: 400 });
    }
    throw new Error('unexpected fetch: ' + url);
  };

  mountClearTranscriptions(root, { session, fetchFn, onSignedOut: () => { signedOutCalled = true; }, document: doc });

  const { button, entry, confirmButton, message } = parts(root);
  button.click();
  await Promise.resolve();
  entry.value = 'DELETE ALL';
  entry.dispatchEvent({ type: 'input' });
  await Promise.resolve();
  confirmButton.click();
  await new Promise(r => setTimeout(r, 50));

  assert.equal(message.textContent, MESSAGES.none_deleted, 'the refused run sentence is in the page');
  assert.equal(signedOutCalled, false, 'a refused delete is not a sign-out');
});

test('mountClearTranscriptions 401 on deleteAll calls onSignedOut', async () => {
  const { root, doc } = makeRoot();
  let signedOutCalled = false;

  const session = {
    dek: () => 'test-dek',
    getToken: () => 'valid-token',
  };

  const onSignedOut = () => { signedOutCalled = true; };

  // First GET returns list, DELETE returns 401, second GET (reload) returns empty
  let callCount = 0;
  const fetchFn = async (url, opts) => {
    callCount++;
    if (opts.method === 'GET' && url.endsWith('/v1/transcriptions')) {
      if (callCount === 1) {
        return new Response(JSON.stringify({ items: [{ client_id: 'id1', deleted: false }], more: false, next: '' }), { status: 200 });
      }
      // Reload after 401
      return new Response(JSON.stringify({ items: [], more: false, next: '' }), { status: 200 });
    }
    if (opts.method === 'DELETE' && url.startsWith('/v1/transcriptions/')) {
      return new Response(null, { status: 401 });
    }
    throw new Error('unexpected fetch: ' + url);
  };

  mountClearTranscriptions(root, { session, fetchFn, onSignedOut, document: doc });

  const { button, entry, confirmButton } = parts(root);

  button.click();
  await Promise.resolve();

  entry.value = 'DELETE ALL';
  entry.dispatchEvent({ type: 'input' });
  await Promise.resolve();

  confirmButton.click();
  await new Promise(r => setTimeout(r, 50));

  assert.equal(signedOutCalled, true, 'onSignedOut called on 401');
});
