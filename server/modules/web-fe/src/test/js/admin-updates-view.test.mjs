import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { mountAdminUpdates } from '../../main/resources/web/js/admin-updates-view.js';
import { UPDATES_TEXTS } from '../../main/resources/web/js/admin-updates.js';
import { HEALTH_TEXTS } from '../../main/resources/web/js/admin-health.js';
import { ADMIN_SETTINGS_TEXTS } from '../../main/resources/web/js/admin-settings.js';

const HOSTILE = '<img src=x onerror=alert(1)>';

globalThis.document = {
  createElement(tag) {
    return fakeElement(tag);
  },
};

function fakeElement(tag) {
  const element = {
    tag,
    children: [],
    listeners: [],
    writes: [],
    text: '',
    disabled: false,
    hidden: false,
    checked: false,
    value: '',
    type: '',
    autocomplete: '',
  };
  Object.defineProperty(element, 'textContent', {
    enumerable: true,
    get() { return element.text; },
    set(next) {
      element.writes.push(next);
      element.text = next;
      element.children = []; // Clear children when textContent is set (real DOM behavior)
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
  element.appendChild = (child) => { element.children.push(child); return child; };
  Object.defineProperty(element, 'firstChild', {
    get() { return element.children[0] ?? null; },
  });
  element.removeChild = (child) => {
    const index = element.children.indexOf(child);
    if (index >= 0) element.children.splice(index, 1);
    return child;
  };
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  element.click = () => {
    for (const listener of element.listeners) {
      if (listener.type === 'click') listener.fn();
    }
  };
  element.change = () => {
    for (const listener of element.listeners) {
      if (listener.type === 'change') listener.fn();
    }
  };
  element.fire = async (type) => {
    for (const listener of element.listeners) {
      if (listener.type === type) await listener.fn();
    }
  };
  return element;
}

function netOf(answers = {}) {
  const calls = [];
  const make = (op) => async (...args) => {
    calls.push({ op, args });
    return answers[op] ?? { status: 200, body: { version: '1.0.0', version_code: 1, notes: 'Initial release' } };
  };
  return {
    calls,
    getLatest: make('getLatest'),
  };
}

async function flush() {
  for (let i = 0; i < 30; i += 1) await Promise.resolve();
}

function mount(options = {}) {
  const net = options.net ?? netOf();
  const root = fakeElement('root');
  const view = mountAdminUpdates(root, { net });
  return { root, net, view };
}

function messageEl(root) {
  return root.children[2]; // message element (div)
}

function getMessageText(root) {
  // Get all text from message element children
  const msgEl = messageEl(root);
  return msgEl.children.map(c => c.textContent).join(' ');
}

function getMessageChildren(root) {
  return messageEl(root).children;
}

test('the view builds heading, one button "Check now" and a message element', async () => {
  const { root } = mount();
  await flush();
  assert.equal(root.children.length, 3);
  // heading
  assert.equal(root.children[0].tag, 'h2');
  assert.equal(root.children[0].textContent, UPDATES_TEXTS.heading);
  // button
  assert.equal(root.children[1].tag, 'button');
  assert.equal(root.children[1].textContent, UPDATES_TEXTS.button);
  assert.equal(root.children[1].disabled, false);
  // message element (div)
  assert.equal(root.children[2].tag, 'div');
});

test('a hostile message renders as literal text and the markup setters are never called', async () => {
  const { root, view } = mount();
  await flush();
  view.render.showMessage(HOSTILE);
  const msgEl = messageEl(root);
  assert.equal(msgEl.children.length, 1);
  assert.equal(msgEl.children[0].textContent, HOSTILE);
});

test('clicking "Check now" shows busy, then result with version and version_code', async () => {
  const { root, net } = mount({
    net: netOf({ getLatest: { status: 200, body: { version: '1.2.3', version_code: 42, notes: '' } } }),
  });
  await flush();
  root.children[1].click(); // Check now
  await flush();
  const msgEl = messageEl(root);
  // After result - should show version line
  assert.equal(msgEl.children.length, 1);
  assert.match(msgEl.children[0].textContent, /Latest app version: 1\.2\.3 \(build 42\)\./);
  assert.equal(root.children[1].disabled, false); // re-enabled after
});

test('clicking "Check now" with notes shows Release notes: and the notes text', async () => {
  const { root, net } = mount({
    net: netOf({ getLatest: { status: 200, body: { version: '1.2.3', version_code: 42, notes: 'Bug fixes and improvements' } } }),
  });
  await flush();
  root.children[1].click(); // Check now
  await flush();
  const msgEl = messageEl(root);
  // Should have version div and notes div
  assert.equal(msgEl.children.length, 2);
  // Version line
  assert.match(msgEl.children[0].textContent, /Latest app version: 1\.2\.3 \(build 42\)\./);
  // Notes div with Release notes: and pre
  const notesDiv = msgEl.children[1];
  assert.equal(notesDiv.tag, 'div');
  // The notes div contains a span with "Release notes:" and a pre with the notes
  assert.equal(notesDiv.children.length, 2);
  const labelSpan = notesDiv.children[0];
  const preEl = notesDiv.children[1];
  assert.equal(labelSpan.tag, 'span');
  assert.equal(labelSpan.textContent, UPDATES_TEXTS.result_notes);
  assert.equal(preEl.tag, 'pre');
  assert.equal(preEl.textContent, 'Bug fixes and improvements');
});

test('notes empty string shows result line and NO Release notes: line', async () => {
  const { root, net } = mount({
    net: netOf({ getLatest: { status: 200, body: { version: '1.2.3', version_code: 42, notes: '' } } }),
  });
  await flush();
  root.children[1].click(); // Check now
  await flush();
  const msgEl = messageEl(root);
  assert.equal(msgEl.children.length, 1, 'should only have version div, no notes div');
  assert.match(msgEl.children[0].textContent, /Latest app version: 1\.2\.3 \(build 42\)\./);
});

test('a hostile notes string appears as literal text (textContent only, never as element)', async () => {
  const { root, net } = mount({
    net: netOf({ getLatest: { status: 200, body: { version: '1.2.3', version_code: 42, notes: HOSTILE } } }),
  });
  await flush();
  root.children[1].click(); // Check now
  await flush();
  const msgEl = messageEl(root);
  assert.equal(msgEl.children.length, 2);
  const notesDiv = msgEl.children[1];
  const preEl = notesDiv.children[1];
  assert.equal(preEl.tag, 'pre');
  assert.equal(preEl.textContent, HOSTILE);
});

test('a hostile version string is ACCEPTED and appears as literal text in result', async () => {
  const { root, net } = mount({
    net: netOf({ getLatest: { status: 200, body: { version: HOSTILE, version_code: 42, notes: 'x' } } }),
  });
  await flush();
  root.children[1].click(); // Check now
  await flush();
  const msgEl = messageEl(root);
  assert.ok(msgEl.children[0].textContent.includes(HOSTILE), 'hostile version appears as literal text in result line');
});

test('button is disabled while busy, re-enabled after', async () => {
  let resolveGet = null;
  const { root, net } = mount({
    net: netOf({
      getLatest: { status: 200, body: { version: '1.0.0', version_code: 1, notes: 'x' } },
    }),
  });
  net.getLatest = async () => {
    net.calls.push({ op: 'getLatest' });
    return new Promise((resolve) => { resolveGet = resolve; });
  };
  await flush();
  root.children[1].click(); // Check now
  await flush();
  assert.equal(root.children[1].disabled, true, 'button should be disabled while busy');
  resolveGet({ status: 200, body: { version: '1.0.0', version_code: 1, notes: 'x' } });
  await flush();
  assert.equal(root.children[1].disabled, false, 'button should be re-enabled after');
});

test('404 shows not_found sentence', async () => {
  const { root, net } = mount({
    net: netOf({ getLatest: { status: 404, body: null } }),
  });
  await flush();
  root.children[1].click(); // Check now
  await flush();
  const msgEl = messageEl(root);
  assert.equal(msgEl.children.length, 1);
  assert.equal(msgEl.children[0].textContent, UPDATES_TEXTS.not_found);
});

test('503 shows unavailable sentence', async () => {
  const { root, net } = mount({
    net: netOf({ getLatest: { status: 503, body: null } }),
  });
  await flush();
  root.children[1].click(); // Check now
  await flush();
  const msgEl = messageEl(root);
  assert.equal(msgEl.children.length, 1);
  assert.equal(msgEl.children[0].textContent, UPDATES_TEXTS.unavailable);
});

test('other status (500) shows unknown_status from admin-settings', async () => {
  const { root, net } = mount({
    net: netOf({ getLatest: { status: 500, body: null } }),
  });
  await flush();
  root.children[1].click(); // Check now
  await flush();
  const msgEl = messageEl(root);
  await flush();
  assert.equal(msgEl.children[0].textContent, ADMIN_SETTINGS_TEXTS.unknown_status);
});

test('thrown fetch shows network_failed from admin-settings', async () => {
  const { root, net } = mount();
  net.getLatest = async () => { throw new Error('down'); };
  await flush();
  root.children[1].click(); // Check now
  await flush();
  const msgEl = messageEl(root);
  await flush();
  assert.equal(msgEl.children[0].textContent, ADMIN_SETTINGS_TEXTS.network_failed);
});

test('the three view source files contain no forbidden tokens', () => {
  const files = [
    new URL('../../main/resources/web/js/admin-updates.js', import.meta.url),
    new URL('../../main/resources/web/js/admin-updates-net.js', import.meta.url),
    new URL('../../main/resources/web/js/admin-updates-view.js', import.meta.url),
  ];
  const tokens = ['innerHTML', 'outerHTML', 'insertAdjacentHTML', 'localStorage', 'sessionStorage', 'document.cookie', 'window.confirm', 'console.'];
  for (const file of files) {
    const source = readFileSync(file, 'utf8');
    for (const token of tokens) {
      assert.equal(source.includes(token), false, file.pathname + ' contains forbidden token: ' + token);
    }
  }
});
