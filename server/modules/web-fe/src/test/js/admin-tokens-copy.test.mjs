import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { mountAdminTokens } from '../../main/resources/web/js/admin-tokens-view.js';

// The new token in the one-time panel: the Copy button hands over exactly the value the server answered, Dismiss,
// sign-out and a new token empty the copy line, and the look keeps the value from breaking at a hyphen first.

const FAILED = 'Could not copy. Mark the token and copy it by hand.';
const SECRET = 'F3-made_up-token_for-tests_AAAAAAAAAA';
const SECOND = 'Q7-made_up-second_BBBBBBBBBB';

function fakeElement(tag) {
  const element = { tag, children: [], listeners: [], textContent: '', value: '', className: '', hidden: false };
  Object.defineProperty(element, 'firstChild', { get: () => element.children[0] ?? null });
  element.appendChild = (child) => { element.children.push(child); return child; };
  element.removeChild = (child) => { element.children.splice(element.children.indexOf(child), 1); return child; };
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  element.click = () => { for (const l of element.listeners) if (l.type === 'click') l.fn(); };
  return element;
}
globalThis.document = { createElement: fakeElement };

async function flush() {
  for (let index = 0; index < 30; index += 1) await Promise.resolve();
}

// The view with a server that answers the given tokens one after another, and one token already shown.
async function shown({ tokens = [SECRET], ...options } = {}) {
  const copied = [];
  const copy = Object.hasOwn(options, 'copy') ? options.copy : async (text) => { copied.push(text); return 'COPIED'; };
  const answers = [...tokens];
  const root = fakeElement('root');
  const { flow, render } = mountAdminTokens(root, {
    getToken: () => 'sample-session',
    onSignedOut() {},
    net: {
      listTokens: async () => ({ status: 200, body: [] }),
      createToken: async () => ({ status: 201, body: { token: answers.shift() } }),
      revokeToken: async () => ({ status: 204, body: null }),
    },
    format: String,
    copy,
  });
  const create = async () => {
    await flow.createToken({ name: 'made up', owner_username: 'alice' });
    await flush();
  };
  await create();
  const panel = root.children[2];
  const [label, value, dismiss, copyButton, line] = panel.children;
  return { root, panel, label, value, dismiss, copyButton, line, copied, create, render };
}

const holders = (node, text) => [
  ...(Object.values(node).some((v) => typeof v === 'string' && v.includes(text)) ? [node] : []),
  ...node.children.flatMap((child) => holders(child, text)),
];

async function press(button) {
  button.click();
  await flush();
}

test('the panel keeps its first three children and adds the Copy button and its line', async () => {
  const { panel, label, value, dismiss, copyButton, line } = await shown();
  assert.equal(panel.children.length, 5);
  assert.equal(label.className, 'admin-tokens-secret-label');
  assert.equal(value.className, 'admin-tokens-secret-value');
  assert.equal(dismiss.textContent, 'Dismiss');
  assert.equal(copyButton.textContent, 'Copy');
  assert.equal(line.className, 'note');
});

test('Copy copies exactly the token the server answered and the line says Copied.', async () => {
  const { copyButton, line, copied } = await shown();
  await press(copyButton);
  assert.deepEqual(copied, [SECRET]);
  assert.equal(line.textContent, 'Copied.');
});

test('a copy that does not work, and a page with no copy helper, say to mark the token by hand', async () => {
  for (const copy of [async () => 'FAILED', null]) {
    const { copyButton, line } = await shown({ copy });
    await press(copyButton);
    assert.equal(line.textContent, FAILED);
  }
});

test('after Dismiss no node holds the token, the line is empty and Copy copies nothing', async () => {
  const { root, dismiss, copyButton, line, copied } = await shown();
  await press(copyButton);
  await press(dismiss);
  assert.deepEqual(holders(root, SECRET), []);
  assert.equal(line.textContent, '');
  await press(copyButton);
  assert.deepEqual(copied, [SECRET], 'no second call');
  assert.equal(line.textContent, '');
});

test('an answer that comes after Dismiss writes nothing', async () => {
  let release;
  const { dismiss, copyButton, line } = await shown({ copy: () => new Promise((resolve) => { release = resolve; }) });
  await press(copyButton);
  await press(dismiss);
  release('COPIED');
  await flush();
  assert.equal(line.textContent, '');
});

test('a new token empties the line and Copy then copies the new one', async () => {
  const { copyButton, line, copied, create } = await shown({ tokens: [SECRET, SECOND] });
  await press(copyButton);
  await create();
  assert.equal(line.textContent, '', 'the line spoke of the token before');
  await press(copyButton);
  assert.deepEqual(copied, [SECRET, SECOND]);
});

test('a sign-out empties the copy line', async () => {
  const { copyButton, line, render } = await shown();
  await press(copyButton);
  assert.equal(line.textContent, 'Copied.');
  render.showSignedOut();
  assert.equal(line.textContent, '');
});

const SHEET = readFileSync(new URL('../../main/resources/web/css/admin-tokens-look.css', import.meta.url), 'utf8')
  .replace(/\/\*[\s\S]*?\*\//g, '');

function declarations(selector) {
  const rules = SHEET.split('}').map((chunk) => chunk.split('{').map((part) => part.trim()));
  const found = rules.filter(([name]) => name === selector);
  assert.equal(found.length, 1, 'one rule for ' + selector);
  return found[0][1].split(';').map((line) => line.trim()).filter((line) => line !== '');
}

test('the look breaks the token anywhere and never adds a hyphen', () => {
  const rule = declarations('.admin-tokens-secret-value');
  assert.ok(rule.includes('word-break: break-all'), 'the line fills to the edge');
  assert.ok(rule.includes('hyphens: none'), 'no hyphen is made or preferred');
});

test('the look puts the two buttons side by side and gives the rest of the panel the whole width', () => {
  const panel = declarations('.admin-tokens-secret');
  assert.ok(panel.includes('flex-wrap: wrap'));
  assert.equal(panel.includes('flex-direction: column'), false);
  assert.ok(declarations('.admin-tokens-secret > :not(button)').includes('flex: 1 0 100%'));
});
