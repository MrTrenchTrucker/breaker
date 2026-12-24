import test from 'node:test';
import assert from 'node:assert/strict';
import { mountAdminPanel } from '../../main/resources/web/js/admin-panel.js';
import { mountAdminTokens } from '../../main/resources/web/js/admin-tokens-view.js';
import { FETCH_TIMEOUT_MS } from '../../main/resources/web/js/fetch-timeout.js';
import { ADMIN_TOKENS_TEXTS } from '../../main/resources/web/js/admin-tokens.js';
import { PICK_WORDS } from '../../main/resources/web/js/user-pick.js';
import { fakeDocument, fakeElement } from './site-dom-fixtures.mjs';

// The owner of a new agent token is picked from the users the server names. The typed field comes only when the list is
// cut or can not be read. The panel hands the list call, with its time limit, and the copy helper to the views.

const document = fakeDocument();
globalThis.document = document;

async function flush() {
  for (let index = 0; index < 40; index += 1) await Promise.resolve();
}

function listOf(names, truncated = false) {
  return { status: 200, body: { users: names.map((username) => ({ username })), truncated } };
}

function find(root, id) {
  if (root.id === id) return root;
  for (const child of root.children) {
    const found = find(child, id);
    if (found !== null) return found;
  }
  return null;
}

async function mount(answer) {
  const creates = [];
  const net = {
    listTokens: async () => ({ status: 200, body: [] }),
    createToken: async (token, request) => {
      creates.push(request);
      return { status: 201, body: { token: 'made-up-token' } };
    },
    revokeToken: async () => ({ status: 204, body: null }),
  };
  const signedOut = [];
  const root = fakeElement('root');
  mountAdminTokens(root, {
    getToken: () => 'tok-1',
    onSignedOut: () => { signedOut.push(true); },
    net,
    format: String,
    listUsers: async () => answer,
    now: () => Date.UTC(2026, 0, 1),
  });
  await flush();
  const form = {
    name: find(root, 'token-name'),
    owner: find(root, 'token-owner'),
    typed: find(root, 'token-owner-typed'),
    ownerRow: root.children[4],
    message: root.children[1],
    button: root.children[7],
  };
  form.name.value = 'A name';
  const fire = (element, type) => {
    for (const listener of element.listeners) if (listener.type === type) listener.fn({});
  };
  form.choose = (name) => { form.owner.value = name; fire(form.owner, 'change'); };
  form.type = (text) => { form.typed.value = text; fire(form.typed, 'input'); };
  form.create = async () => { fire(form.button, 'click'); await flush(); };
  return { form, creates, signedOut };
}

const namesOf = (select) => select.children.filter((option) => option.disabled !== true).map((option) => option.textContent);
const lineOf = (row) => row.children.find((child) => child.textContent === PICK_WORDS.truncated
  || child.textContent === PICK_WORDS.failed);

test('the owner control lists the names the server gave, in its order, with none chosen at the start', async () => {
  const { form } = await mount(listOf(['zed', 'alice', 'Bob']));
  assert.equal(form.owner.tag, 'select');
  assert.deepEqual(namesOf(form.owner), ['zed', 'alice', 'Bob']);
  assert.equal(form.owner.value, '');
  assert.equal(form.owner.children[0].textContent, PICK_WORDS.choose);
  assert.equal(form.owner.children[0].selected, true);
  assert.equal(form.typed.hidden, true);
});

test('choosing one name sends exactly that name', async () => {
  const { form, creates } = await mount(listOf(['alice', 'Bob.Road-1']));
  form.choose('Bob.Road-1');
  await form.create();
  assert.equal(creates.length, 1);
  assert.equal(creates[0].owner_username, 'Bob.Road-1');
});

test('with nothing chosen nothing is sent and the page asks for an owner', async () => {
  const { form, creates } = await mount(listOf(['alice', 'bob']));
  await form.create();
  assert.equal(creates.length, 0);
  assert.equal(form.message.textContent, 'Choose an owner first.');
});

test('a cut list shows the typed field with its line, and the typed name is sent as typed', async () => {
  const { form, creates } = await mount(listOf(['alice'], true));
  assert.equal(form.typed.hidden, false);
  assert.equal(lineOf(form.ownerRow)?.textContent, PICK_WORDS.truncated);
  form.type(' carol ');
  await form.create();
  assert.equal(creates.length, 1);
  assert.equal(creates[0].owner_username, ' carol ');
});

test('a list that can not be read shows the typed field with its line, and the typed name is sent', async () => {
  const { form, creates } = await mount({ status: 503, body: null });
  assert.equal(form.typed.hidden, false);
  assert.equal(lineOf(form.ownerRow)?.textContent, PICK_WORDS.failed);
  await form.create();
  assert.equal(creates.length, 0);
  assert.equal(form.message.textContent, ADMIN_TOKENS_TEXTS.create_owner_required);
  form.type('carol');
  await form.create();
  assert.equal(creates.length, 1);
  assert.equal(creates[0].owner_username, 'carol');
});

test('a 401 of the user list does not sign the view out', async () => {
  const { form, signedOut } = await mount({ status: 401, body: null });
  assert.equal(signedOut.length, 0);
  assert.equal(form.typed.hidden, false);
});

function panelDeps() {
  const mounted = new Map();
  const make = (name) => (root, deps) => { mounted.set(name, deps); return { setState() {} }; };
  const mounts = Object.fromEntries(['users', 'tokens', 'store', 'settings', 'service', 'updates'].map((name) => [name, make(name)]));
  const roots = Object.fromEntries(['status', 'users', 'tokens', 'store', 'settings', 'gitTag', 'service', 'updates']
    .map((name) => [name, fakeElement('div')]));
  return { mounted, mounts, roots };
}

test('the panel hands one limited list call to the tokens and the store, and the copy helper to the views', async () => {
  const { mounted, mounts, roots } = panelDeps();
  const urls = [];
  const fetchFn = async (url, init) => {
    urls.push([url, init.headers?.Authorization]);
    return { status: 200, json: async () => ({ users: [{ username: 'alice' }], truncated: false }) };
  };
  const copy = async () => 'COPIED';
  const now = () => 7;
  mountAdminPanel(roots, { getToken: () => 'tok-1', onSignedOut() {}, fetchFn, format: String, now, copy, mounts });
  assert.equal(mounted.get('users').copy, copy);
  assert.equal(mounted.get('tokens').copy, copy);
  assert.equal(mounted.get('tokens').now, now);
  // The tokens and the store share one list call with a time limit; it is not the one of the users view.
  const listUsers = mounted.get('tokens').listUsers;
  assert.equal(mounted.get('store').listUsers, listUsers);
  assert.notEqual(mounted.get('users').net.listUsers, listUsers);
  urls.length = 0;
  const answer = await mounted.get('tokens').listUsers('tok-2');
  assert.equal(answer.status, 200);
  // The health line of the panel makes its own call; only the calls with this token are of the list.
  assert.deepEqual(urls.filter((url) => url[1] === 'Bearer tok-2'), [['/v1/admin/users', 'Bearer tok-2']]);
});

test('a panel with no copy helper hands the views null', () => {
  const { mounted, mounts, roots } = panelDeps();
  mountAdminPanel(roots, { getToken: () => 'tok-1', onSignedOut() {}, fetchFn: async () => ({}), format: String, now: () => 0, mounts });
  assert.equal(mounted.get('users').copy, null);
  assert.equal(mounted.get('tokens').copy, null);
});

// Runs the body with a time limit that the test ends by hand instead of the clock.
async function withHandLimit(body) {
  const real = AbortSignal.timeout;
  const limits = [];
  AbortSignal.timeout = (ms) => {
    const controller = new AbortController();
    limits.push({ ms, end: () => controller.abort(new Error('time is up')), signal: controller.signal });
    return controller.signal;
  };
  try {
    await body(limits);
  } finally {
    AbortSignal.timeout = real;
  }
}

test('a user list the server never answers ends in the typed box', async () => {
  await withHandLimit(async (limits) => {
    const { mounts, roots } = panelDeps();
    const listCalls = [];
    // The user list is never answered; it ends only when the signal of the call ends it.
    const fetchFn = (url, init) => {
      if (url !== '/v1/admin/users') return Promise.resolve({ status: 200, json: async () => [] });
      listCalls.push(init);
      return new Promise((resolve, reject) => {
        init.signal?.addEventListener('abort', () => reject(init.signal.reason));
      });
    };
    mountAdminPanel(roots, {
      getToken: () => 'tok-1', onSignedOut() {}, fetchFn, format: String, now: () => 0,
      mounts: { ...mounts, tokens: mountAdminTokens },
    });
    await flush();
    assert.equal(find(roots.tokens, 'token-owner-typed').hidden, true);
    assert.equal(listCalls.length, 1);
    const limit = limits.find((entry) => entry.signal === listCalls[0].signal);
    assert.ok(limit, 'the list call carries a time limit');
    assert.equal(limit.ms, FETCH_TIMEOUT_MS);
    limit.end();
    await flush();
    assert.equal(find(roots.tokens, 'token-owner-typed').hidden, false);
    assert.equal(find(roots.tokens, 'token-owner').children[0].textContent, PICK_WORDS.choose);
  });
});

test('the calls of the users view have no time limit', async () => {
  const { mounted, mounts, roots } = panelDeps();
  const inits = [];
  const fetchFn = async (url, init) => {
    inits.push({ url, init });
    return { status: 200, json: async () => ({}) };
  };
  mountAdminPanel(roots, { getToken: () => 'tok-1', onSignedOut() {}, fetchFn, format: String, now: () => 0, mounts });
  const net = mounted.get('users').net;
  inits.length = 0;
  await net.resetAccount('tok-2', 'alice');
  await net.setRole('tok-2', 'alice', true);
  await net.listUsers('tok-2');
  const own = inits.filter((call) => call.init.headers?.Authorization === 'Bearer tok-2');
  assert.equal(own.length, 3);
  assert.deepEqual(own.map((call) => 'signal' in call.init), [false, false, false]);
});
