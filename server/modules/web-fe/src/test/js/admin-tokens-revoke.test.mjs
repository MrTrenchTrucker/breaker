import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { mountAdminTokens } from '../../main/resources/web/js/admin-tokens-view.js';

// The question of Revoke opens in the row it names. The fake knows its parent, the focus and scrollIntoView; as in
// the other fakes, appendChild does not take a child out of its old parent, so a question in two places shows.

let focused = null;
let focusOptions;
let scrolled = [];

function fakeElement(tag) {
  const element = {
    tag,
    children: [],
    listeners: [],
    parentNode: null,
    textContent: '',
    value: '',
    className: '',
    disabled: false,
    hidden: false,
  };
  element.appendChild = (child) => { element.children.push(child); child.parentNode = element; return child; };
  element.removeChild = (child) => {
    const index = element.children.indexOf(child);
    assert.notEqual(index, -1, 'removeChild of a node that is not a child');
    element.children.splice(index, 1);
    child.parentNode = null;
    return child;
  };
  Object.defineProperty(element, 'firstChild', { get() { return element.children[0] ?? null; } });
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  element.focus = (options) => { focused = element; focusOptions = options; };
  element.scrollIntoView = () => { scrolled.push(element); };
  element.click = () => {
    for (const listener of element.listeners) {
      if (listener.type === 'click') listener.fn();
    }
  };
  return element;
}

globalThis.document = { createElement: (tag) => fakeElement(tag) };

const TOKENS = [
  { id: 11, name: 'alpha', owner_username: 'ann', scope: 'transcribe', expires_at: null },
  { id: 12, name: 'beta', owner_username: 'bob', scope: 'transcribe', expires_at: null },
  { id: 13, name: 'gamma', owner_username: 'cat', scope: 'admin', expires_at: null },
];

async function flush() {
  for (let index = 0; index < 30; index += 1) await Promise.resolve();
}

function walk(node) {
  return [node, ...node.children.flatMap(walk)];
}

async function setUp() {
  focused = null;
  scrolled = [];
  const revoked = [];
  const root = fakeElement('root');
  const { render } = mountAdminTokens(root, {
    getToken: () => 'tok',
    onSignedOut() {},
    net: {
      listTokens: async () => ({ status: 200, body: TOKENS }),
      createToken: async () => ({ status: 400, body: null }),
      revokeToken: async (token, id) => { revoked.push(id); return { status: 204, body: null }; },
    },
    format: () => 'No expiry',
  });
  await flush();
  const rows = () => [...root.children[0].children];
  const questions = () => walk(root).filter((node) => node.className === 'actions');
  const question = questions()[0];
  const [words, confirm, cancel] = question.children;
  const revoke = (index) => rows()[index].children.find((child) => child.textContent === 'Revoke');
  return { root, render, revoked, rows, questions, question, words, confirm, cancel, revoke };
}

test('the question is a child of the row it names, for the first and for the last row', async () => {
  for (const [index, name] of [[0, 'alpha'], [2, 'gamma']]) {
    const t = await setUp();
    t.revoke(index).click();
    const row = t.rows()[index];
    assert.equal(row.children[row.children.length - 1], t.question, name + ': the question is last in its row');
    assert.equal(t.questions().length, 1, 'the question is in one place');
    assert.equal(t.question.hidden, false);
    assert.equal(t.words.textContent, 'Revoke the agent token ' + name + '? It stops working at once.');
    assert.equal(focused, t.cancel, 'the focus is on Cancel');
    assert.deepEqual(scrolled, [t.question]);
    assert.deepEqual(t.revoked, [], 'nothing is sent before the confirm');
  }
});

test('Revoke in another row moves the question there and the confirm sends that id once', async () => {
  const t = await setUp();
  t.revoke(0).click();
  t.revoke(1).click();
  assert.equal(t.rows()[0].children.includes(t.question), false, 'the first row no longer holds it');
  assert.equal(t.rows()[1].children.includes(t.question), true);
  assert.equal(t.questions().length, 1);
  assert.equal(t.words.textContent, 'Revoke the agent token beta? It stops working at once.');
  t.confirm.click();
  t.confirm.click();
  await flush();
  assert.deepEqual(t.revoked, [12]);
  assert.equal(t.root.children[8], t.question, 'the question is back at its home');
  assert.equal(t.question.hidden, true);
});

test('a list that is drawn again closes the question, and its confirm then revokes nothing', async () => {
  const t = await setUp();
  t.revoke(2).click();
  t.render.showTokens(TOKENS.map((entry) => ({ ...entry, expires_text: 'No expiry' })));
  assert.equal(t.root.children.length, 9);
  assert.equal(t.root.children[8], t.question);
  assert.equal(t.question.hidden, true);
  t.confirm.click();
  await flush();
  assert.deepEqual(t.revoked, []);
});

test('a sign-out closes the question, and its confirm then revokes nothing', async () => {
  const t = await setUp();
  t.revoke(1).click();
  t.render.showSignedOut();
  assert.equal(t.root.children[8], t.question);
  assert.equal(t.question.hidden, true);
  t.confirm.click();
  await flush();
  assert.deepEqual(t.revoked, []);
});

test('Cancel sends nothing, puts the question home and gives the focus back to that Revoke button', async () => {
  const t = await setUp();
  t.revoke(2).click();
  t.cancel.click();
  assert.equal(t.root.children.length, 9);
  assert.equal(t.root.children[8], t.question);
  assert.equal(t.question.hidden, true);
  assert.equal(focused, t.revoke(2));
  assert.equal(t.rows()[2].children[t.rows()[2].children.length - 1], t.revoke(2), 'Revoke is last again');
  t.confirm.click();
  await flush();
  assert.deepEqual(t.revoked, []);
});

test('after Revoke this token the focus is on the message line, without a scroll', async () => {
  const t = await setUp();
  const message = t.root.children[1];
  assert.equal(message.tabIndex, -1, 'the line can take the focus and is no Tab stop');
  t.revoke(1).click();
  t.confirm.click();
  assert.equal(focused, message, 'the focus is not left in the hidden question');
  assert.deepEqual(focusOptions, { preventScroll: true });
  await flush();
  assert.equal(focused, message, 'the list that follows moves no focus');
});

test('a list that is drawn again and a sign-out move no focus', async () => {
  for (const leave of [(t) => t.render.showTokens([]), (t) => t.render.showSignedOut()]) {
    const t = await setUp();
    t.revoke(0).click();
    leave(t);
    assert.equal(focused, t.cancel);
  }
});

test('the look sheet gives the question in a row the whole width and a gap above', () => {
  const url = new URL('../../main/resources/web/css/admin-tokens-look.css', import.meta.url);
  const flat = readFileSync(url, 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
  const rule = '.admin-tokens-row > .actions:has(> .admin-tokens-confirm-text) {';
  const start = flat.indexOf(rule);
  assert.notEqual(start, -1, 'no rule for the question in a row');
  const block = flat.substring(start, flat.indexOf('}', start));
  assert.match(block, /flex:\s*1 1 100%/, 'the question takes the whole width of the row');
  assert.match(block, /margin-top:\s*var\(--space-s\)/, 'the question has a gap above');
});
