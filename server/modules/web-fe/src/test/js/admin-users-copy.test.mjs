import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';
import { mountAdminUsers } from '../../main/resources/web/js/admin-users-view.js';

// The one-time reset code has a Copy button: it hands over the code exactly, and its status line goes with the code.

globalThis.document = fakeDocument();

const CODE = 'Reset-Code_0123456789-abcdefghijklmnopqrstuvwxyz-ABCD';
const SECOND = 'second_Code-9876543210-zyxwvutsrqponmlkjihgfedcba';
const HOSTILE = ' <img src=x onerror=alert(1)> $& "\n ';
const FAILED = 'Could not copy. Mark the code and copy it by hand.';

async function flush() {
  for (let i = 0; i < 30; i += 1) await Promise.resolve();
}

// A mounted users view whose reset answers come from a list, one for each reset.
function mount({ resets = [CODE], copy } = {}) {
  const queue = [...resets];
  const seen = { copied: [], signedOut: 0 };
  const net = {
    listUsers: async () => ({ status: 200, body: { users: [{ username: 'alice' }], truncated: false } }),
    setRole: async () => ({ status: 503, body: null }),
    resetAccount: async () => {
      const next = queue.shift();
      return typeof next === 'number' ? { status: next, body: null } : { status: 200, body: { reset_code: next } };
    },
  };
  const deps = { getToken: () => 'tok', onSignedOut: () => { seen.signedOut += 1; }, net };
  if (copy !== null) deps.copy = copy ?? (async (text) => { seen.copied.push(text); return 'COPIED'; });
  const root = fakeElement('div');
  mountAdminUsers(root, deps);
  const box = () => root.children[7];
  return {
    root,
    seen,
    box,
    code: () => box().children[0],
    dismiss: () => box().children[1],
    button: () => box().children[2],
    line: () => box().children[3],
  };
}

// Reset the account through the page, as the admin does.
async function reset(view) {
  await flush();
  view.root.children[0].value = 'alice';
  await walk(view.root).find((element) => element.textContent === 'Reset account').click();
  await walk(view.root).find((element) => element.textContent === 'Reset this account').click();
  await flush();
}

async function press(element) {
  element.click();
  await flush();
}

const holds = (root, text) => walk(root).some((element) => [element.textContent, element.value]
  .some((held) => typeof held === 'string' && held.includes(text)));

test('the code box holds the code, Dismiss, then Copy and its empty line', async () => {
  const view = mount();
  await reset(view);
  assert.equal(view.box().children.length, 4);
  assert.equal(view.dismiss().textContent, 'Dismiss the code');
  assert.equal(view.button().tag, 'button', 'Copy stands after Dismiss the code');
  assert.equal(view.button().textContent, 'Copy');
  assert.equal(view.button().type, 'button');
  assert.equal(view.line().tag, 'div', 'the line is a div: a span in this box takes the mono face of the code');
  assert.equal(view.line().textContent, '');
});

test('Copy hands over exactly the code the server gave and says Copied', async () => {
  const view = mount();
  await reset(view);
  await press(view.button());
  assert.deepEqual(view.seen.copied, [CODE]);
  assert.equal(view.line().textContent, 'Copied.');
  assert.equal(view.code().textContent, CODE, 'the code stays in view');
});

test('a hostile code is copied as it is', async () => {
  const view = mount({ resets: [HOSTILE] });
  await reset(view);
  await press(view.button());
  assert.deepEqual(view.seen.copied, [HOSTILE]);
  assert.equal(view.line().textContent, 'Copied.');
});

test('a copy that does not work says so in the words of the code', async () => {
  for (const copy of [async () => 'FAILED', async () => { throw new Error('no clipboard'); }, null]) {
    const view = mount({ copy });
    await reset(view);
    await press(view.button());
    assert.equal(view.line().textContent, FAILED);
    assert.equal(view.code().textContent, CODE);
  }
});

test('Dismiss empties the line, and no node under the root holds the code', async () => {
  const view = mount();
  await reset(view);
  await press(view.button());
  await press(view.dismiss());
  assert.equal(view.line().textContent, '', 'Dismiss empties the copy line');
  assert.equal(holds(view.root, CODE), false, 'a node under the root still holds the code');
  await press(view.button());
  assert.deepEqual(view.seen.copied, [CODE], 'there is nothing left to copy');
});

test('an answer that comes after Dismiss writes no line', async () => {
  let answer = null;
  const view = mount({ copy: () => new Promise((resolve) => { answer = resolve; }) });
  await reset(view);
  await press(view.button());
  await press(view.dismiss());
  answer('COPIED');
  await flush();
  assert.equal(view.line().textContent, '');
});

test('a sign-out empties the copy line and the code', async () => {
  const view = mount({ resets: [CODE, 401] });
  await reset(view);
  await press(view.button());
  assert.equal(view.line().textContent, 'Copied.');
  await reset(view);
  assert.equal(view.seen.signedOut, 1);
  assert.equal(view.line().textContent, '', 'a sign-out empties the copy line');
  assert.equal(holds(view.root, CODE), false);
});

test('a new code empties the line of the code before it, and Copy takes the new one', async () => {
  const view = mount({ resets: [CODE, SECOND] });
  await reset(view);
  await press(view.button());
  await reset(view);
  assert.equal(view.code().textContent, SECOND);
  assert.equal(view.line().textContent, '', 'a new code empties the copy line');
  await press(view.button());
  assert.deepEqual(view.seen.copied, [CODE, SECOND]);
});

test('the code stands on its own line and the two buttons side by side have a gap', async () => {
  const view = mount();
  await reset(view);
  assert.equal(view.box().className, 'admin-users-code');
  const css = readFileSync(new URL('../../main/resources/web/css/admin-users-look.css', import.meta.url), 'utf8');
  const body = (selector) => css.split('}').find((rule) => rule.trim().startsWith(selector + ' {')) ?? '';
  assert.match(body('.admin-users > .admin-users-code > span'), /display: block;/, 'the code takes its own line');
  assert.match(body('.admin-users > .admin-users-code > button'), /margin-right: var\(--space-m\);/, 'the buttons have a gap');
});

test('the shown code breaks at any sign, not only after a hyphen, and gets no hyphen of the browser', () => {
  const css = readFileSync(new URL('../../main/resources/web/css/admin-users-look.css', import.meta.url), 'utf8');
  const rule = css.split('}').find((part) => part.trim().startsWith('.admin-users > .admin-users-code > span {')) ?? '';
  assert.match(rule, /^\s*word-break: break-all;$/m, 'the code breaks at any sign');
  assert.match(rule, /^\s*hyphens: none;$/m, 'no hyphen is added to the code');
});
