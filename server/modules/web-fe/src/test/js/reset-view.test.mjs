import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { mountReset, VIEW_TEXTS } from '../../main/resources/web/js/reset-view.js';

const HOSTILE = '<img src=x onerror=alert(1)>';

// The page this view mounts into installs a minimal document. The view builds its own
// elements with document.createElement and never looks anything up by id.
globalThis.document = {
  createElement(tag) {
    return fakeElement(tag);
  },
};

// A plain element: textContent records every write, the markup setters throw, a field
// carries a value and an attribute bag, and a submit button fires its form's submit.
function fakeElement(tag) {
  const element = {
    tag,
    children: [],
    listeners: [],
    writes: [],
    labels: {},
    text: '',
    value: '',
    disabled: false,
    hidden: false,
    required: true,
    type: '',
    parent: null,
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
    set: () => { throw new Error('innerHTML was set'); },
  });
  Object.defineProperty(element, 'outerHTML', {
    get: () => '',
    set: () => { throw new Error('outerHTML was set'); },
  });
  element.insertAdjacentHTML = () => { throw new Error('insertAdjacentHTML was called'); };
  element.appendChild = (child) => { child.parent = element; element.children.push(child); return child; };
  Object.defineProperty(element, 'firstChild', {
    get() { return element.children[0] ?? null; },
  });
  element.removeChild = (child) => {
    const index = element.children.indexOf(child);
    if (index >= 0) element.children.splice(index, 1);
    return child;
  };
  element.setAttribute = (name, value) => { element.labels[name] = value; };
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  // A submit button submits its form, the way a browser does it.
  element.click = () => {
    for (const listener of element.listeners) {
      if (listener.type === 'click') listener.fn();
    }
    if (element.tag === 'button' && element.type === 'submit' && element.parent !== null) {
      for (const listener of element.parent.listeners) {
        if (listener.type === 'submit') listener.fn({ preventDefault: () => {} });
      }
    }
  };
  // Lets a test drive a form the way the keyboard does.
  element.fire = (type, event) => {
    for (const listener of element.listeners) {
      if (listener.type === type) listener.fn(event);
    }
  };
  return element;
}

async function flush() {
  for (let i = 0; i < 30; i += 1) await Promise.resolve();
}

// A fake reset flow that records the input it was given and answers with `answer`.
function fakeReset(answer) {
  const calls = [];
  const reset = async (input) => {
    calls.push(input);
    return typeof answer === 'function' ? answer(input) : answer;
  };
  return { calls, reset };
}

function mount(options = {}) {
  const root = fakeElement('root');
  const resetDone = [];
  const flow = options.flow ?? fakeReset(options.answer ?? { ok: true });
  const control = mountReset(root, {
    reset: flow.reset,
    onReset: options.onReset ?? ((result) => resetDone.push(result)),
  });
  return { root, resetDone, flow, ...control };
}

test('the view texts are fixed sentences', () => {
  assert.equal(VIEW_TEXTS.username_label, 'Username');
  assert.equal(VIEW_TEXTS.reset_code_label, 'Reset code');
  assert.equal(VIEW_TEXTS.new_password_label, 'New password');
  assert.equal(VIEW_TEXTS.confirm_password_label, 'Confirm new password');
  assert.equal(VIEW_TEXTS.submit, 'Reset password');
  assert.equal(VIEW_TEXTS.done, 'Your password is reset, and your keys are stored.');
  assert.equal(Object.isFrozen(VIEW_TEXTS), true);
});

test('the view builds a form and a live status line inside the given root, in order', () => {
  const { root, form, username, resetCode, newPassword, confirmPassword, submit, message } = mount();
  assert.deepEqual(root.children, [form, message]);
  assert.equal(form.children.length, 5);
  assert.deepEqual(form.children.map((field) => field.children[1]).slice(0, 4), [username, resetCode, newPassword, confirmPassword]);
  assert.equal(form.children[4], submit);
  assert.equal(form.tag, 'form');
  assert.equal(username.tag, 'input');
  assert.equal(resetCode.tag, 'input');
  assert.equal(newPassword.tag, 'input');
  assert.equal(confirmPassword.tag, 'input');
  assert.equal(submit.tag, 'button');
  assert.equal(submit.type, 'submit');
  assert.equal(message.tag, 'div');
  assert.equal(message.labels['role'], 'status');
  assert.equal(message.labels['aria-live'], 'polite');
});

// A visible label sits above each box, the way the Log In card shows its labels: a field block holding a <label>
// whose for names the box's id, then the box. The label is the box's accessible name, so no aria-label repeats it.
test('every box has a visible label above it, tied to the box by for and id, and the ids start with reset-', () => {
  const view = mount();
  const fields = [
    [view.username, 'reset-username', VIEW_TEXTS.username_label, 'text'],
    [view.resetCode, 'reset-code', VIEW_TEXTS.reset_code_label, 'text'],
    [view.newPassword, 'reset-new-password', VIEW_TEXTS.new_password_label, 'password'],
    [view.confirmPassword, 'reset-confirm-password', VIEW_TEXTS.confirm_password_label, 'password'],
  ];
  const ids = new Set();
  for (const [box, id, text, type] of fields) {
    const block = box.parent;
    assert.equal(block.tag, 'div');
    assert.equal(block.className, 'field');
    assert.equal(block.parent, view.form);
    const [label, second] = block.children;
    assert.equal(second, box);
    assert.equal(label.tag, 'label');
    assert.equal(label.text, text);
    assert.equal(box.id, id);
    assert.equal(box.id.startsWith('reset-'), true);
    assert.equal(label.htmlFor, box.id);
    assert.equal(box.labels['aria-label'], undefined);
    assert.equal(box.type, type);
    ids.add(box.id);
  }
  assert.equal(ids.size, 4);
});

test('every field carries an autocomplete hint', () => {
  const { username, resetCode, newPassword, confirmPassword } = mount();
  assert.equal(username.labels['autocomplete'], 'username');
  assert.equal(resetCode.labels['autocomplete'], 'off');
  assert.equal(newPassword.labels['autocomplete'], 'new-password');
  assert.equal(confirmPassword.labels['autocomplete'], 'new-password');
});

test('a click sends the four entered values to the flow', async () => {
  const flow = fakeReset({ ok: true });
  const view = mount({ flow });
  view.username.value = 'account-one';
  view.resetCode.value = 'out-of-band code sample text';
  view.newPassword.value = 'typed sample text long enough';
  view.confirmPassword.value = 'typed sample text long enough';
  view.submit.click();
  await flush();
  assert.deepEqual(flow.calls, [{
    username: 'account-one',
    resetCode: 'out-of-band code sample text',
    newPassword: 'typed sample text long enough',
    confirmPassword: 'typed sample text long enough',
  }]);
});

test('a submit event on the form runs the flow, so the Enter key submits', async () => {
  const flow = fakeReset({ ok: true });
  const view = mount({ flow });
  view.username.value = 'account-one';
  view.resetCode.value = 'out-of-band code sample text';
  view.newPassword.value = 'typed sample text long enough';
  view.confirmPassword.value = 'typed sample text long enough';
  view.form.fire('submit', { preventDefault: () => {} });
  await flush();
  assert.deepEqual(flow.calls, [{
    username: 'account-one',
    resetCode: 'out-of-band code sample text',
    newPassword: 'typed sample text long enough',
    confirmPassword: 'typed sample text long enough',
  }]);
});

test('blank fields are sent as the empty text that is in them', async () => {
  const flow = fakeReset({ ok: true });
  const view = mount({ flow });
  view.submit.click();
  await flush();
  assert.deepEqual(flow.calls, [{
    username: '',
    resetCode: '',
    newPassword: '',
    confirmPassword: '',
  }]);
});

test('a refused reset writes its sentence as literal text', async () => {
  const view = mount({ answer: { ok: false, code: 'reset_refused', message: HOSTILE } });
  view.submit.click();
  await flush();
  assert.equal(view.message.textContent, HOSTILE);
  assert.deepEqual(view.message.writes, [VIEW_TEXTS.busy, HOSTILE]);
});

test('a refused run with an empty message writes the empty string', async () => {
  const view = mount({ answer: { ok: false, code: 'network', message: '' } });
  view.submit.click();
  await flush();
  assert.equal(view.message.textContent, '');
  assert.deepEqual(view.message.writes, [VIEW_TEXTS.busy, '']);
});

test('a successful reset writes the done sentence and reports the hand-off once', async () => {
  const result = { ok: true, username: 'account-one', role: 'admin' };
  const view = mount({ answer: result });
  view.submit.click();
  await flush();
  assert.equal(view.message.textContent, VIEW_TEXTS.done);
  assert.deepEqual(view.resetDone, [result]);
});

test('the hand-off callback is optional: success without it still lands the done sentence', async () => {
  const root = fakeElement('root');
  const flow = fakeReset({ ok: true });
  const control = mountReset(root, { reset: flow.reset });
  control.submit.click();
  await flush();
  assert.equal(control.message.textContent, VIEW_TEXTS.done);
  assert.deepEqual(root.children.length, 2);
});

test('two clicks while the first run is held send exactly one run', async () => {
  let release;
  const pending = new Promise((resolve) => { release = resolve; });
  const flow = { calls: [], reset: async (input) => { flow.calls.push(input); return pending; } };
  const view = mount({ flow });
  view.submit.click();
  view.submit.click();
  await flush();
  assert.equal(flow.calls.length, 1);
  assert.equal(view.submit.disabled, true);
  release({ ok: true });
  await flush();
  assert.equal(flow.calls.length, 1);
  assert.equal(view.submit.disabled, false);
});

test('a failed run clears both passwords and keeps the username and the code so a typo can be fixed', async () => {
  const view = mount({ answer: { ok: false, code: 'network', message: 'The connection failed, so try again later.' } });
  view.username.value = 'account-one';
  view.resetCode.value = 'out-of-band code sample text';
  view.newPassword.value = 'typed sample text long enough';
  view.confirmPassword.value = 'typed sample text long enough';
  view.submit.click();
  await flush();
  assert.equal(view.newPassword.value, '');
  assert.equal(view.confirmPassword.value, '');
  assert.equal(view.username.value, 'account-one');
  assert.equal(view.resetCode.value, 'out-of-band code sample text');
  assert.equal(view.submit.disabled, false);
});

test('a successful run clears the username, the code and both passwords', async () => {
  const view = mount({ answer: { ok: true } });
  view.username.value = 'account-one';
  view.resetCode.value = 'out-of-band code sample text';
  view.newPassword.value = 'typed sample text long enough';
  view.confirmPassword.value = 'typed sample text long enough';
  view.submit.click();
  await flush();
  assert.equal(view.username.value, '');
  assert.equal(view.resetCode.value, '');
  assert.equal(view.newPassword.value, '');
  assert.equal(view.confirmPassword.value, '');
});

test('the reset view source contains no markup or storage tokens and no id lookups', () => {
  const file = new URL('../../main/resources/web/js/reset-view.js', import.meta.url);
  const source = readFileSync(file, 'utf8');
  const tokens = [
    'innerHTML', 'outerHTML', 'insertAdjacentHTML', 'document.write',
    'localStorage', 'sessionStorage', 'indexedDB', 'document.cookie',
    'getElementById', 'querySelector', 'window.', 'fetch(', 'XMLHttpRequest',
  ];
  // Control: the same includes form reports a lookup that is present.
  assert.equal('document.getElementById(id)'.includes('getElementById'), true);
  for (const token of tokens) {
    assert.equal(source.includes(token), false, file.pathname + ' contains forbidden token: ' + token);
  }
});

test('the reset view pulls in no flow module: no import statement and no require', () => {
  const file = new URL('../../main/resources/web/js/reset-view.js', import.meta.url);
  const source = readFileSync(file, 'utf8');
  // Control: the same import pattern and require text are found where they are present.
  assert.equal(/^import\b/m.test("import flow from './reset.js';"), true);
  assert.equal("const flow = require('./reset.js');".includes('require('), true);
  assert.equal(/^import\b/m.test(source), false, file.pathname + ' contains an import statement');
  assert.equal(source.includes('require('), false, file.pathname + ' contains a require call');
});
