import test from 'node:test';
import assert from 'node:assert/strict';
import { mountRegister, VIEW_TEXTS } from '../../main/resources/web/js/register-view.js';

const REFUSAL = 'That username is taken. Choose another one.';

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
    set: () => { throw new Error('innerHTML write attempted'); },
  });
  Object.defineProperty(element, 'outerHTML', {
    get: () => '',
    set: () => { throw new Error('outerHTML write attempted'); },
  });
  element.insertAdjacentHTML = () => { throw new Error('insertAdjacentHTML call attempted'); };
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

// A fake register flow that records the input it receives and answers with `answer`.
function fakeRegister(answer) {
  const calls = [];
  return {
    calls,
    run: async (input) => {
      calls.push(input);
      return typeof answer === 'function' ? answer(input) : answer;
    },
  };
}

function mount(options = {}) {
  const root = fakeElement('root');
  const registered = [];
  const control = mountRegister(root, {
    register: options.register ?? fakeRegister({ ok: true, username: 'account-one', role: 'admin', keyVersion: 1 }),
    onRegistered: options.onRegistered ?? ((result) => registered.push(result)),
    installCodeField: options.installCodeField,
  });
  return { root, registered, ...control };
}

// While a run is held, the status line carries the busy sentence and the button is marked busy.
test('while a registration run is held, the status line reads the busy sentence and the button is busy', async () => {
  let release;
  const pending = new Promise((resolve) => { release = resolve; });
  const register = { calls: [], run: async (input) => { register.calls.push(input); return pending; } };
  const view = mount({ register });
  try {
    view.submit.click();
    await flush();
    assert.equal(register.calls.length, 1);
    assert.equal(view.message.textContent, VIEW_TEXTS.busy);
    assert.equal(view.submit.labels['aria-busy'], 'true');
    assert.equal(view.submit.disabled, true);
  } finally {
    release({ ok: false, code: 'username_taken', message: REFUSAL });
    await flush();
  }
});

// The run's own answer replaces the busy line, and the button is released from busy.
test('after a refusal, the status line reads the refusal and the button is not busy', async () => {
  const view = mount({ register: fakeRegister({ ok: false, code: 'username_taken', message: REFUSAL }) });
  view.submit.click();
  await flush();
  assert.equal(view.message.textContent, REFUSAL);
  assert.deepEqual(view.message.writes, [VIEW_TEXTS.busy, REFUSAL]);
  assert.equal(view.submit.labels['aria-busy'], 'false');
  assert.equal(view.submit.disabled, false);
});

test('after success, the status line reads the created sentence and the button is not busy', async () => {
  const view = mount({ register: fakeRegister({ ok: true, username: 'account-one', role: 'admin', keyVersion: 1 }) });
  view.submit.click();
  await flush();
  assert.equal(view.message.textContent, VIEW_TEXTS.created);
  assert.deepEqual(view.message.writes, [VIEW_TEXTS.busy, VIEW_TEXTS.created]);
  assert.equal(view.submit.labels['aria-busy'], 'false');
});

// A run that throws leaves the button enabled and not busy. The submit listener is awaited
// directly, so the rejection is caught here and does not surface as an unhandled rejection.
test('a run that throws leaves the button enabled and not busy', async () => {
  const register = { calls: [], run: async () => { throw new Error('network sample failure'); } };
  const view = mount({ register });
  view.username.value = 'account-one';
  view.password.value = 'typed sample text long enough';
  const submitListener = view.form.listeners.find((listener) => listener.type === 'submit');
  await submitListener.fn({ preventDefault: () => {} }).catch(() => {});
  assert.equal(view.submit.labels['aria-busy'], 'false');
  assert.equal(view.submit.disabled, false);
});

test('a second submit while the first run is held makes no second run call', async () => {
  let release;
  const pending = new Promise((resolve) => { release = resolve; });
  const register = { calls: [], run: async (input) => { register.calls.push(input); return pending; } };
  const view = mount({ register });
  try {
    view.submit.click();
    view.submit.click();
    await flush();
    assert.equal(register.calls.length, 1);
    assert.equal(view.submit.labels['aria-busy'], 'true');
  } finally {
    release({ ok: false, code: 'username_taken', message: REFUSAL });
    await flush();
  }
});

// The busy sentence goes through the textContent setter, so the fake element records it as a write.
test('the busy sentence is written through textContent while the run is held', async () => {
  let release;
  const pending = new Promise((resolve) => { release = resolve; });
  const register = { calls: [], run: async () => pending };
  const view = mount({ register });
  try {
    view.submit.click();
    await flush();
    assert.deepEqual(view.message.writes, [VIEW_TEXTS.busy]);
  } finally {
    release({ ok: false, code: 'username_taken', message: REFUSAL });
    await flush();
  }
});
