import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { mountPasswordChange, VIEW_TEXTS } from '../../main/resources/web/js/password-change-view.js';
import { fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';

// The outcome keys of the change flow, then the three labels and the button text. The words are fakes,
// one distinct sentence per outcome, so a wrong lookup shows up as a wrong sentence.
const OUTCOMES = [
  'signed_out', 'too_short', 'kdf_refused', 'derive_refused', 'keys_failed', 'wrong_password',
  'reset_pending', 'held', 'refused', 'locked', 'rate_limited', 'unavailable', 'server_error',
  'network', 'changed', 'changed_rows_pending', 'too_many_rows', 'unreachable_before',
];
const DONE = ['changed', 'changed_rows_pending'];
const MESSAGES = Object.freeze(Object.fromEntries([
  ...OUTCOMES.map((key) => [key, 'Sentence for ' + key + '.']),
  ['label_current', 'Current password'],
  ['label_new', 'New password'],
  ['label_confirm', 'Type the new password again'],
  ['button', 'Change password'],
]));

const HOSTILE = '<img src=x onerror=alert(1)>';
const VIEW_FILE = new URL('../../main/resources/web/js/password-change-view.js', import.meta.url);
const FORBIDDEN = /innerHTML|outerHTML|insertAdjacentHTML|document\.write|\beval\(|new Function/;

// Mounts the view on a fake root with the fake document and the fake words; returns the parts the tests drive.
function setup(run, onDone = () => {}) {
  globalThis.document = fakeDocument();
  const root = fakeElement('div');
  mountPasswordChange(root, { run, onDone, messages: MESSAGES });
  const nodes = walk(root);
  const byId = (id) => nodes.find((el) => el.getAttribute('id') === id);
  return {
    root,
    form: nodes.find((el) => el.tag === 'form'),
    button: nodes.find((el) => el.tag === 'button'),
    status: nodes.find((el) => el.getAttribute('role') === 'status'),
    f: { current: byId('password-change-current'), next: byId('password-change-new'), repeat: byId('password-change-repeat') },
  };
}

function fill(f, current = 'old-test-value', next = 'new-test-value-1', repeat = next) {
  f.current.value = current;
  f.next.value = next;
  f.repeat.value = repeat;
}

test('the three inputs are password fields with autocomplete, and all are cleared after a run', async () => {
  const calls = [];
  const { form, f } = setup(async (args) => { calls.push(args); return 'wrong_password'; });
  assert.equal(f.current.getAttribute('type'), 'password');
  assert.equal(f.next.getAttribute('type'), 'password');
  assert.equal(f.repeat.getAttribute('type'), 'password');
  assert.equal(f.current.getAttribute('autocomplete'), 'current-password');
  assert.equal(f.next.getAttribute('autocomplete'), 'new-password');
  assert.equal(f.repeat.getAttribute('autocomplete'), 'new-password');
  fill(f, 'old-test-value', 'new-test-value-1');
  await form.fire('submit');
  assert.deepEqual(calls, [{ oldText: 'old-test-value', newText: 'new-test-value-1' }], 'run gets the typed texts');
  assert.equal(f.current.value, '', 'current input not cleared after a refused run');
  assert.equal(f.next.value, '', 'new input not cleared after a refused run');
  assert.equal(f.repeat.value, '', 'repeat input not cleared after a refused run');
});

test('the inputs are cleared after a successful run and after a refused one', async () => {
  for (const outcome of ['changed', 'wrong_password']) {
    const { form, f } = setup(async () => outcome);
    fill(f);
    await form.fire('submit');
    assert.equal(f.current.value, '', outcome + ': current input kept its text');
    assert.equal(f.next.value, '', outcome + ': new input kept its text');
    assert.equal(f.repeat.value, '', outcome + ': repeat input kept its text');
  }
});

test('the inputs are cleared when the run throws', async () => {
  const { form, f, status } = setup(async () => { throw new Error('run failed'); });
  fill(f);
  await form.fire('submit');
  assert.equal(f.current.value, '', 'current input kept its text after a throw');
  assert.equal(f.next.value, '', 'new input kept its text after a throw');
  assert.equal(f.repeat.value, '', 'repeat input kept its text after a throw');
  assert.equal(status.textContent, MESSAGES.server_error, 'a throw shows the server_error sentence');
});

test('the submit button is disabled during a run and enabled after it', async () => {
  let release;
  const held = new Promise((resolve) => { release = resolve; });
  const { form, button, f } = setup(() => held);
  fill(f);
  const pending = form.fire('submit');
  assert.equal(button.disabled, true, 'button not disabled while the run goes');
  release('wrong_password');
  await pending;
  assert.equal(button.disabled, false, 'button not enabled after the run');
});

test('each outcome shows its own sentence', async () => {
  for (const outcome of OUTCOMES) {
    const { form, f, status } = setup(async () => outcome);
    fill(f);
    await form.fire('submit');
    assert.equal(status.textContent, MESSAGES[outcome], outcome + ' did not show its sentence');
  }
});

test('changed and changed_rows_pending call onDone once; no other outcome does', async () => {
  for (const outcome of OUTCOMES) {
    let count = 0;
    const { form, f } = setup(async () => outcome, () => { count += 1; });
    fill(f);
    await form.fire('submit');
    const expected = DONE.includes(outcome) ? 1 : 0;
    assert.equal(count, expected, outcome + ': onDone called ' + count + ' times');
  }
});

test('a hostile outcome string stays literal text and writes no markup', async () => {
  for (const hostile of [HOSTILE, 'constructor', '__proto__', 'toString']) {
    const { root, form, f, status } = setup(async () => hostile);
    fill(f);
    await form.fire('submit');
    assert.equal(status.textContent, MESSAGES.server_error, hostile + ': not the fallback sentence');
    assert.equal(status.children.length, 0, hostile + ': markup was created');
    assert.equal(walk(root).some((el) => el.text.includes('<img')), false, hostile + ': the markup text appears');
  }
});

test('mismatched new passwords: no run, the mismatch sentence, and both inputs cleared', async () => {
  const calls = [];
  const { form, f, status } = setup(async (args) => { calls.push(args); return 'changed'; });
  fill(f, 'old-test-value', 'new-test-value-1', 'new-test-value-2');
  await form.fire('submit');
  assert.equal(calls.length, 0, 'a run was started on a mismatch');
  assert.equal(status.textContent, VIEW_TEXTS.mismatch, 'the mismatch sentence is not shown');
  assert.equal(f.next.value, '', 'new input kept its text after a mismatch');
  assert.equal(f.repeat.value, '', 'repeat input kept its text after a mismatch');
});

test('a second submit while a run is going is ignored', async () => {
  let release;
  const held = new Promise((resolve) => { release = resolve; });
  const calls = [];
  const { form, f } = setup(async (args) => { calls.push(args); return held; });
  fill(f);
  const first = form.fire('submit');
  await form.fire('submit');
  release('changed');
  await first;
  assert.equal(calls.length, 1, 'the second submit started a second run');
});

test('the status line has role status and aria-live polite, and is the only status', () => {
  const { root, status } = setup(async () => 'changed');
  assert.equal(status.getAttribute('aria-live'), 'polite');
  assert.equal(walk(root).filter((el) => el.getAttribute('role') === 'status').length, 1);
});

test('the labels and the button come from the words table', () => {
  const { root, button } = setup(async () => 'changed');
  assert.equal(button.textContent, MESSAGES.button);
  const labels = walk(root).filter((el) => el.tag === 'label').map((el) => el.textContent);
  assert.deepEqual(labels, [MESSAGES.label_current, MESSAGES.label_new, MESSAGES.label_confirm]);
});

test('the view file writes no markup (text scan, with a firing control)', () => {
  assert.equal(FORBIDDEN.test('node.innerHTML = text;'), true, 'the scan does not fire on a control');
  const source = readFileSync(VIEW_FILE, 'utf8');
  assert.equal(FORBIDDEN.test(source), false, 'the view file contains a markup write');
  assert.match(source, /createElement/);
  assert.match(source, /textContent/);
});
