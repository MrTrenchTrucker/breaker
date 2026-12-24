import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { DELETE_ACCOUNT_TEXTS } from '../../main/resources/web/js/admin-delete-account.js';
import {
  ANSWERS, HOSTILE, TOKEN, boxOf, buttonOf, cancelOf, choose, deleteOf, flush, messageOf, mount, open, questionOf, reply,
  panel, sentenceAfter, wordsOf,
} from './admin-delete-account-fixtures.mjs';

// "Delete account" in the users part of the admin page: the button, its question, the one call and the words.
// The sentences are written out here, so a changed word in the module shows.

test('delete: the box is the tenth and last child, and the nine before it keep their places', async () => {
  const { root } = mount();
  await flush();
  assert.equal(root.children.length, 10);
  assert.equal(boxOf(root).className, 'delete-account');
  assert.equal(root.children[3].textContent, 'Reset account');
  assert.equal(root.children[4].className, 'actions');
  assert.equal(root.children[8].className, 'note');
  assert.equal(buttonOf(root).textContent, 'Delete account');
  assert.equal(buttonOf(root).className, 'button-danger');
  assert.equal(buttonOf(root).type, 'button');
  assert.equal(mount({ server: false }).root.children.length, 9, 'no server calls given, no control');
});

test('delete: the question names the account and nothing is sent before Delete', async () => {
  const { root, seen } = await open();
  assert.equal(questionOf(root).hidden, false);
  assert.equal(questionOf(root).className, 'actions');
  assert.equal(wordsOf(root).textContent,
    'Delete the account alice and everything it holds on the server? This cannot be undone. What is on their phone stays there.');
  assert.equal(deleteOf(root).textContent, 'Delete');
  assert.equal(deleteOf(root).className, 'button-danger');
  assert.equal(cancelOf(root).textContent, 'Cancel');
  assert.equal(cancelOf(root).className, 'button-outline');
  await flush();
  assert.equal(seen.calls.length, 0, 'nothing is sent before Delete');
});

test('delete: Cancel closes the question and sends nothing, also when Delete is fired afterwards', async () => {
  const { root, seen } = await open();
  await cancelOf(root).click();
  assert.equal(questionOf(root).hidden, true);
  await deleteOf(root).click();
  await flush();
  assert.equal(seen.calls.length, 0);
});

test('delete: Delete sends one POST with the two members, the bearer token and a time limit', async () => {
  const { root, seen } = await open();
  await deleteOf(root).click();
  await flush();
  assert.equal(seen.calls.length, 1);
  const { url, init, self } = seen.calls[0];
  assert.equal(self, undefined, 'fetch is called as a plain function');
  assert.equal(url, '/v1/admin/delete-account');
  assert.equal(init.method, 'POST');
  assert.deepEqual(init.headers, { Authorization: 'Bearer ' + TOKEN, 'Content-Type': 'application/json' });
  assert.equal(init.body, '{"username":"alice","confirm":"alice"}');
  assert.equal(init.credentials, 'omit');
  assert.equal(init.cache, 'no-store');
  assert.ok(init.signal instanceof AbortSignal, 'the call has a time limit');
  assert.equal(questionOf(root).hidden, true, 'the question is gone once it is answered');
});

test('delete: a hostile name stays text in the question and in the message and is sent unchanged', async () => {
  const { root, seen } = await open({ names: [HOSTILE] }, HOSTILE);
  assert.equal(wordsOf(root).textContent,
    'Delete the account ' + HOSTILE + ' and everything it holds on the server? This cannot be undone. What is on their phone stays there.');
  await deleteOf(root).click();
  await flush();
  assert.deepEqual(JSON.parse(seen.calls[0].init.body), { username: HOSTILE, confirm: HOSTILE });
  assert.equal(messageOf(root).textContent, 'The account ' + HOSTILE + ' and everything it held on the server are deleted.');
});

test('delete: the name in the question is the name that is sent, also when the chosen name changes', async () => {
  const { root, seen } = await open();
  await choose(root, 'bob');
  assert.match(wordsOf(root).textContent, /^Delete the account alice /);
  await deleteOf(root).click();
  await flush();
  assert.deepEqual(JSON.parse(seen.calls[0].init.body), { username: 'alice', confirm: 'alice' });
});

test('delete: while the call runs a second press sends nothing and the line says it is deleting', async () => {
  let answer;
  const { root, seen } = await open({ answer: () => new Promise((resolve) => { answer = resolve; }) });
  const first = deleteOf(root).click();
  await flush();
  assert.equal(messageOf(root).textContent, 'Deleting. This can take half a minute.');
  assert.equal(buttonOf(root).disabled, true);
  await choose(root, 'bob');
  assert.equal(buttonOf(root).disabled, true, 'another choice does not free the button while a call runs');
  await deleteOf(root).click();
  await buttonOf(root).click();
  assert.equal(questionOf(root).hidden, true, 'no second question while a call runs');
  await deleteOf(root).click();
  assert.equal(seen.calls.length, 1);
  answer(reply(200, { status: 'deleted' }));
  await first;
  assert.equal(buttonOf(root).disabled, false);
});

test("delete: the admin's own name cannot be deleted, in any letter case", async () => {
  const { root, seen } = mount({ own: 'Alice' });
  await flush();
  await choose(root, 'alice');
  assert.equal(buttonOf(root).disabled, true);
  await buttonOf(root).click();
  assert.equal(questionOf(root).hidden, true);
  await choose(root, 'bob');
  assert.equal(buttonOf(root).disabled, false);
  await buttonOf(root).click();
  await choose(root, 'alice');
  assert.equal(questionOf(root).hidden, true, 'choosing the own name closes the question');
  await deleteOf(root).click();
  assert.equal(seen.calls.length, 0);
});

test('delete: with an empty list the button is off and nothing opens', async () => {
  const { root, seen } = mount({ names: [] });
  await flush();
  assert.equal(buttonOf(root).disabled, true);
  await buttonOf(root).click();
  assert.equal(questionOf(root).hidden, true);
  assert.equal(seen.calls.length, 0);
});

test('delete: a list that comes back empty turns the button off', async () => {
  const { root, seen } = await open();
  seen.names = [];
  await deleteOf(root).click();
  await flush();
  assert.equal(buttonOf(root).disabled, true);
});

test('delete: every answer has its own sentence, and the sentence of the server is never shown', async () => {
  for (const [status, body, sentence] of ANSWERS) {
    const { said } = await sentenceAfter(reply(status, body === null ? null : { ...body, message: 'WORDS OF THE SERVER' }));
    assert.equal(said, sentence, status + ' ' + JSON.stringify(body));
  }
});

test('delete: an answer the page does not know says so and claims nothing', async () => {
  const unknown = 'The server answered with a status this panel does not know.';
  const cases = [
    reply(418, {}), reply(500, null), reply(200, {}), reply(200, { status: 'finishing' }), reply(202, { status: 'deleted' }),
    reply(409, { error: 'constructor' }), reply(409, null),
    { status: 200, json: async () => { throw new SyntaxError('no JSON'); } },
  ];
  for (const answer of cases) assert.equal((await sentenceAfter(answer)).said, unknown, String(answer.status));
});

test('delete: a 401 signs out and shows no sentence', async () => {
  const { said, seen } = await sentenceAfter(reply(401, { error: 'unauthorized' }));
  assert.equal(seen.signedOut, 1);
  assert.equal(said, '');
});

test('delete: the token is read at the press, and without one nothing is sent', async () => {
  let token = TOKEN;
  const { root, seen } = await open({ getToken: () => token });
  token = null;
  await deleteOf(root).click();
  await flush();
  assert.equal(seen.calls.length, 0);
  assert.equal(seen.signedOut, 1);
});

test('delete: no answer in time, or no network, says to look again', async () => {
  const sentence = 'No answer came. Load the page again to see if the account is still there.';
  const controller = new AbortController();
  const original = AbortSignal.timeout;
  const lengths = [];
  const never = (init) => new Promise((resolve, reject) => {
    init.signal.addEventListener('abort', () => reject(new Error('timed out')));
  });
  const { root, seen } = await open({ answer: never });
  AbortSignal.timeout = (length) => { lengths.push(length); return controller.signal; };
  try {
    const running = deleteOf(root).click();
    await flush();
    controller.abort();
    await flush();
    assert.equal(messageOf(root).textContent, sentence);
    await running;
  } finally {
    AbortSignal.timeout = original;
  }
  assert.deepEqual(lengths, [30000]);
  assert.equal(seen.lists, 1);
  assert.equal(buttonOf(root).disabled, false);
  assert.equal((await sentenceAfter(() => Promise.reject(new Error('offline')))).said, sentence);
});

test('delete: the list is loaded again after 200, 202 and 404 and after nothing else', async () => {
  for (const [status, lists] of [[200, 2], [202, 2], [404, 2], [503, 1], [409, 1], [403, 1], [400, 1], [418, 1]]) {
    const { seen } = await sentenceAfter(reply(status, {}));
    assert.equal(seen.lists, lists, 'status ' + status);
    assert.equal(seen.deleted, lists - 1, 'the other lists, status ' + status);
  }
});

test('delete: only one question of the users part is open at a time', async () => {
  for (const place of [1, 2, 3]) {
    const { root, seen } = await open();
    const other = root.children[4];
    await root.children[place].click();
    assert.equal(questionOf(root).hidden, true, 'button ' + place + ' closes the delete question');
    assert.equal(other.hidden, false);
    await deleteOf(root).click();
    await buttonOf(root).click();
    assert.equal(other.hidden, true, 'the delete button closes the other question');
    await other.children[1].click();
    await flush();
    assert.deepEqual(seen.sent, [], 'a question that was closed sends nothing');
    assert.equal(seen.calls.length, 0);
  }
});

// Deletes "alice" through the whole panel and answers the names a list of another view offers before and after.
async function namesAround(selectOfView) {
  const { roots, seen } = await panel();
  const names = () => selectOfView(roots).children.map((option) => option.value).filter((value) => value !== '');
  const before = names();
  await choose(roots.users, 'alice');
  await buttonOf(roots.users).click();
  await deleteOf(roots.users).click();
  await flush();
  assert.ok(seen.urls.includes('/v1/admin/delete-account'), seen.urls.join(' '));
  return [before, names()];
}

test('delete: the panel hands the users part its own fetch, and the deleted name leaves the owner list', async () => {
  const owner = (roots) => roots.tokens.children[4].children[1];
  assert.deepEqual(await namesAround(owner), [['alice', 'bob'], ['bob']]);
});

test('delete: the deleted name leaves the list of the store at once', async () => {
  const storeUser = (roots) => roots.store.children[0].children[1];
  assert.deepEqual(await namesAround(storeUser), [['alice', 'bob'], ['bob']]);
});

test('delete: the token rows of the deleted account leave the list at once', async () => {
  const owners = (node) => (node.className === 'admin-tokens-row'
    ? [node.children[1].textContent] : (node.children ?? []).flatMap(owners));
  const { roots } = await panel();
  assert.deepEqual(owners(roots.tokens), ['alice', 'bob']);
  await choose(roots.users, 'alice');
  await buttonOf(roots.users).click();
  await deleteOf(roots.users).click();
  await flush();
  assert.deepEqual(owners(roots.tokens), ['bob']);
});

test('delete: Cancel gives the focus back to the button Delete account', async () => {
  const { root } = await open();
  assert.equal(cancelOf(root).focused, true, 'the open question starts at Cancel');
  assert.notEqual(buttonOf(root).focused, true);
  await cancelOf(root).click();
  assert.equal(buttonOf(root).focused, true);
});

test('delete: the question in its box has the look of the other question', () => {
  const css = readFileSync(new URL('../../main/resources/web/css/admin-users-look.css', import.meta.url), 'utf8');
  assert.match(css, /\.admin-users > \.actions,\n\.admin-users > \.delete-account > \.actions \{\n  background: var\(--color-surface\);/);
  assert.match(css, /\.admin-users > \.delete-account > \.actions > span \{\n  font-family: var\(--font-body\);/);
  assert.match(css, /\.admin-users > \.delete-account \{\n  display: flex;\n  flex-direction: column;\n  gap: var\(--space-m\);/);
});

test('delete: the module writes text only and keeps nothing', () => {
  const source = readFileSync(new URL('../../main/resources/web/js/admin-delete-account.js', import.meta.url), 'utf8');
  for (const token of ['innerHTML', 'outerHTML', 'insertAdjacentHTML', 'localStorage', 'sessionStorage', 'document.cookie',
    'window.', 'console.', 'getElementById']) {
    assert.equal(source.includes(token), false, token);
  }
  assert.equal(Object.isFrozen(DELETE_ACCOUNT_TEXTS), true);
});
