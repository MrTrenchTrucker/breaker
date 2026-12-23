// The question before a password change that would lose agent results, in the mounted form over the fake server. Each
// kind of copy that can never be saved is counted, the page names the number, and nothing is sent until the person
// goes on.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { MESSAGES as WORDS, lossQuestion } from '../../main/resources/web/js/password-change-words.js';
import { mountPasswordChange } from '../../main/resources/web/js/password-change-view.js';
import { fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';
import { NEW_TEXT, OLD_TEXT, createServer, crypto } from './password-change-waiting-fixtures.mjs';
import {
  ANYWAY, OTHER_KEY, bodyOfBytes, changeThroughForm, count, otherKey, refusedWith,
} from './password-change-waiting-form.mjs';

const LEAVE = 'Leave it';
const LEFT = 'Your password was not changed.';
const ONE = '1 agent result cannot be saved and would be lost.';
const many = (n) => n + ' agent results cannot be saved and would be lost.';

// A list entry that replaces what the server holds for the second copy.
function entryAs(change) {
  return (server) => {
    const id = server.addCopy(2);
    server.pending.set(id, change(server.pending.get(id)));
  };
}

// Each kind of copy that can never be saved: its name, and a function that puts one on the server.
const NEVER = [
  ['a copy for another key', otherKey],
  ['the raw service answer sealed', (s) => { s.addCopy(2, { body: '{"text":"raw words","duration_ms":10}' }); }],
  ['a body that is not a record', (s) => { s.addCopy(2, { body: 'not a record body' }); }],
  ['a body one byte over the limit', (s) => { s.addCopy(2, { body: bodyOfBytes(524289) }); }],
  ['an entry with no sealed box', entryAs(({ id, created_at }) => ({ id, created_at }))],
  ['an entry whose box is not base64', entryAs((entry) => ({ ...entry, sealed_box: '!!!!' }))],
  ['an entry whose id is not a client id', entryAs((entry) => ({ ...entry, id: 'not an id' }))],
  ['an entry that is not an object', entryAs(() => 7)],
  ['an upload refused with 400', refusedWith(400)],
  ['an upload refused with 413', refusedWith(413)],
];

for (const [name, add] of NEVER) {
  test(name + ' is counted and asked about; leaving sends no change request and keeps the copy', async () => {
    const server = await createServer();
    const good = server.addCopy(1, { text: 'kept words' });
    add(server);
    const ui = await changeThroughForm(server);
    assert.equal(ui.status, ONE);
    assert.equal(server.changes.length, 0, 'a change request went out');
    assert.equal(server.pending.size, 1, 'the copy is gone');
    assert.ok(server.rows.has(good), 'the good copy has no row');
    await ui.press(LEAVE);
    assert.equal(ui.status, LEFT);
    assert.equal(server.changes.length, 0);
    assert.equal(server.pending.size, 1);
    assert.deepEqual(ui.lost, []);
    assert.deepEqual(ui.boxes.map((box) => box.value), ['', '', '']);
    assert.deepEqual(ui.boxes.map((box) => box.disabled), [false, false, false]);
    assert.equal(ui.find(ANYWAY), undefined);
    assert.equal(ui.find(LEAVE), undefined);
  });

  test(name + ' does not stop the change once the person goes on', async () => {
    const server = await createServer();
    const good = server.addCopy(1, { text: 'kept words' });
    add(server);
    const ui = await changeThroughForm(server);
    await ui.press(ANYWAY);
    assert.equal(server.changes.length, 1);
    assert.equal(ui.status, WORDS.changed);
    assert.equal(await server.textUnderNewKey(good), 'kept words');
    assert.deepEqual(ui.lost, [1]);
  });
}

test('while the question stands the values are locked, the two buttons replace submit, and no session is open', async () => {
  const server = await createServer();
  otherKey(server);
  server.addCopy(3, { publicKey: crypto.boxPublicKey(OTHER_KEY) });
  const ui = await changeThroughForm(server);
  assert.equal(ui.status, many(2));
  assert.equal(ui.statusLine.focused, true, 'focus is not on the question');
  assert.equal(ui.statusLine.getAttribute('tabindex'), '-1');
  assert.deepEqual(ui.boxes.map((box) => box.value), [OLD_TEXT, NEW_TEXT, NEW_TEXT]);
  assert.deepEqual(ui.boxes.map((box) => box.disabled), [true, true, true]);
  assert.equal(walk(ui.form).find((el) => el.children.includes(ui.submitButton)).hidden, true);
  assert.equal(ui.find(ANYWAY).getAttribute('type'), 'button');
  assert.equal(ui.find(LEAVE).getAttribute('type'), 'button');
  assert.equal(count(server, 'login'), 1);
  assert.equal(count(server, 'logout'), 1);
  const events = server.events.length;
  await ui.form.fire('submit');
  assert.equal(server.events.length, events, 'a submit ran while the question stood');
});

test('a double click on going on runs once', async () => {
  const server = await createServer();
  otherKey(server);
  const ui = await changeThroughForm(server);
  const anyway = ui.find(ANYWAY);
  const leave = ui.find(LEAVE);
  await Promise.all([anyway.click(), anyway.click(), leave.click()]);
  assert.equal(server.changes.length, 1);
  assert.equal(count(server, 'list'), 2);
  assert.deepEqual(ui.lost, [1]);
});

test('a number that grew asks again with the new number', async () => {
  const server = await createServer();
  otherKey(server);
  const ui = await changeThroughForm(server);
  assert.equal(ui.status, ONE);
  server.addCopy(3, { publicKey: crypto.boxPublicKey(OTHER_KEY) });
  await ui.press(ANYWAY);
  assert.equal(ui.status, many(2));
  assert.equal(server.changes.length, 0);
  await ui.press(ANYWAY);
  assert.equal(server.changes.length, 1);
  assert.deepEqual(ui.lost, [2]);
});

for (const [name, left, lost] of [['shrank', 1, 1], ['fell to nothing', 0, 0]]) {
  test('a number that ' + name + ' goes on', async () => {
    const server = await createServer();
    otherKey(server);
    const second = server.addCopy(3, { publicKey: crypto.boxPublicKey(OTHER_KEY) });
    const ui = await changeThroughForm(server);
    server.pending.delete(second);
    if (left === 0) server.pending.clear();
    await ui.press(ANYWAY);
    assert.equal(server.changes.length, 1);
    assert.deepEqual(ui.lost, [lost]);
  });
}

test('the two buttons of the question have the space under them that the submit button has', async () => {
  globalThis.document = fakeDocument();
  const root = fakeElement('div');
  mountPasswordChange(root, { run: async () => 'ask_lost', lost: () => 1, onDone() {} });
  const form = walk(root).find((node) => node.tag === 'form');
  const boxes = walk(root).filter((node) => node.tag === 'input');
  [boxes[0].value, boxes[1].value, boxes[2].value] = [OLD_TEXT, NEW_TEXT, NEW_TEXT];
  await form.fire('submit');
  const [line, row] = form.children.slice(-2);
  assert.equal(line.textContent, lossQuestion(1));
  assert.deepEqual([form.className, line.className, row.className], ['settings-form', 'settings-help', 'actions']);
  // Under the submit button stands the empty status line, so its margin is the space there.
  const css = readFileSync(new URL('../../main/resources/web/css/settings-look.css', import.meta.url), 'utf8');
  const bodyOf = (selector) => css.split('\n' + selector + ' {')[1]?.split('}')[0].replace(/\s+/g, ' ').trim();
  assert.match(bodyOf('.settings-help'), /^margin: var\(--space-s\) 0 0;/);
  assert.equal(bodyOf('.settings-form .settings-help + .actions'), 'margin-bottom: var(--space-s);');
});
