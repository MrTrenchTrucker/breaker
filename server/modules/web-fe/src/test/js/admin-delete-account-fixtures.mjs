// The users view with the calls of the delete control answered by the test, and the way to its parts. This file is a
// helper, not a test file.
import { mountAdminPanel } from '../../main/resources/web/js/admin-panel.js';
import { mountAdminStore } from '../../main/resources/web/js/admin-store-view.js';
import { mountAdminTokens } from '../../main/resources/web/js/admin-tokens-view.js';
import { mountAdminUsers } from '../../main/resources/web/js/admin-users-view.js';
import { fakeDocument, fakeElement } from './site-dom-fixtures.mjs';

globalThis.document = fakeDocument();

export const TOKEN = 'session sample';
export const HOSTILE = '<img src=x onerror="a(\'$&\')">';

export async function flush() {
  for (let i = 0; i < 40; i += 1) await Promise.resolve();
}

export const reply = (status, body) => ({ status, json: async () => body });

// The users view over a list of names. `answer` answers the delete call; `lists` counts the list calls.
export function mount({ names = ['alice', 'bob'], answer = reply(200, { status: 'deleted' }), own = null, getToken = () => TOKEN, server = true } = {}) {
  const root = fakeElement('div');
  const seen = { calls: [], lists: 0, deleted: 0, signedOut: 0, sent: [], names };
  const fetchFn = function (url, init) {
    seen.calls.push({ url, init, self: this });
    return typeof answer === 'function' ? answer(init) : Promise.resolve(answer);
  };
  const net = {
    listUsers: async () => {
      seen.lists += 1;
      return { status: 200, body: { users: seen.names.map((username) => ({ username })), truncated: false } };
    },
    setRole: async () => { seen.sent.push('role'); return { status: 200, body: { role: 'user' } }; },
    resetAccount: async () => { seen.sent.push('reset'); return { status: 200, body: { reset_code: 'x' } }; },
  };
  mountAdminUsers(root, {
    getToken, net, ownUsername: () => own, onSignedOut: () => { seen.signedOut += 1; },
    onDeleted: () => { seen.deleted += 1; },
    server: server ? { baseUrl: '', fetchFn } : undefined,
  });
  return { root, seen };
}

export const selectOf = (root) => root.children[0];
export const boxOf = (root) => root.children[9];
export const buttonOf = (root) => boxOf(root).children[0];
export const questionOf = (root) => boxOf(root).children[1];
export const wordsOf = (root) => questionOf(root).children[0];
export const deleteOf = (root) => questionOf(root).children[1];
export const cancelOf = (root) => questionOf(root).children[2];
export const messageOf = (root) => boxOf(root).children[2];

export async function choose(root, name) {
  selectOf(root).value = name;
  await selectOf(root).fire('change');
}

// Mounts, chooses a name and opens the question.
export async function open(options, name = 'alice') {
  const mounted = mount(options);
  await flush();
  await choose(mounted.root, name);
  await buttonOf(mounted.root).click();
  return mounted;
}

export async function sentenceAfter(answer) {
  const { root, seen } = await open({ answer });
  await deleteOf(root).click();
  await flush();
  return { said: messageOf(root).textContent, root, seen };
}

const PARTS = 'The account is still there, but signed out. Try again.';

// Every answer the page knows: status, body, sentence.
export const ANSWERS = [
  [200, { status: 'deleted' }, 'The account alice and everything it held on the server are deleted.'],
  [202, { status: 'finishing' },
    'The account alice is gone. The server is still making sure that nothing of it is left. It does that by itself.'],
  [403, { error: 'forbidden' }, 'You need the admin role to delete an account.'],
  [404, { error: 'not_found' }, 'That account was not found.'],
  [409, { error: 'own_account' }, 'You can not delete your own account.'],
  [409, { error: 'is_admin' }, 'Take away the admin role first.'],
  [409, { error: 'training_off' },
    'Training is switched off, so recordings can not be removed. Switch it on, then delete.'],
  [400, { error: 'bad_request' }, 'The delete was not accepted. Load the page again and try once more.'],
  [413, { error: 'payload_too_large' }, 'The delete was not accepted. Load the page again and try once more.'],
  [503, { error: 'speech_queue_unavailable' }, 'The speech queue did not answer. ' + PARTS],
  [503, { error: 'training_unavailable' }, 'The training server did not answer. ' + PARTS],
  [503, { error: 'server_parts_unavailable' }, 'The speech queue and the training server did not answer. ' + PARTS],
  [503, { error: 'unavailable' }, 'The server is unavailable. Try again in a moment.'],
  [503, null, 'The server is unavailable. Try again in a moment.'],
];

// The whole admin panel with its real users, token and store views. `seen.names` is what the server lists; the
// delete call takes "alice" out of it.
export async function panel() {
  const roots = {};
  for (const name of ['status', 'users', 'tokens', 'store', 'settings', 'gitTag', 'service', 'updates']) {
    roots[name] = fakeElement('div');
  }
  const seen = { urls: [], names: ['alice', 'bob'] };
  const fetchFn = async (url) => {
    seen.urls.push(url);
    if (url === '/v1/admin/users') return reply(200, { users: seen.names.map((username) => ({ username })), truncated: false });
    if (url === '/v1/admin/agent-tokens') {
      return reply(200, seen.names.map((owner) => ({ id: owner, name: 'key', owner_username: owner, scope: 'transcribe' })));
    }
    if (url !== '/v1/admin/delete-account') return reply(200, []);
    seen.names = ['bob'];
    return reply(200, { status: 'deleted' });
  };
  const none = () => {};
  mountAdminPanel(roots, {
    getToken: () => TOKEN, onSignedOut: none, fetchFn, format: String, now: () => 0,
    mounts: {
      users: mountAdminUsers, tokens: mountAdminTokens, store: mountAdminStore, settings: none, service: none, updates: none,
    },
  });
  await flush();
  return { roots, seen };
}
