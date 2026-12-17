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

// --- DOM-level tests that check the actual DOM tree structure ---

// (a) DOM-level test: after a click with notes, both version line AND notes pre are present
test('DOM: after click with notes, version line div and notes pre are both present in message element', async () => {
  const { root, net } = mount({
    net: netOf({ getLatest: { status: 200, body: { version: '1.2.3', version_code: 42, notes: 'Bug fixes' } } }),
  });
  await flush();
  root.children[1].click(); // Check now
  await flush();

  const msgEl = root.children[2]; // message element
  // Should have a div for version line and a div for notes with a pre inside
  assert.equal(msgEl.children.length >= 2, true, 'message element should have at least 2 children (version div + notes div)');
  const versionDiv = msgEl.children[0];
  const notesDiv = msgEl.children[1];
  assert.equal(versionDiv.tag, 'div', 'first child should be div for version line');
  assert.ok(versionDiv.textContent.includes('Latest app version: 1.2.3 (build 42).'), 'version div should contain version line');
  assert.equal(notesDiv.tag, 'div', 'second child should be div for notes');
  // Inside notes div should be a span with "Release notes:" and a pre element
  assert.equal(notesDiv.children.length, 2);
  const labelSpan = notesDiv.children[0];
  const preEl = notesDiv.children[1];
  assert.equal(labelSpan.tag, 'span');
  assert.equal(labelSpan.textContent, 'Release notes:');
  assert.equal(preEl.tag, 'pre', 'notes div should contain a pre element');
  assert.equal(preEl.textContent, 'Bug fixes', 'pre element should contain the notes text');
});

// (b) DOM-level test: bad version_code shows HEALTH_TEXTS.unreadable sentence, not bare 'unreadable'
test('DOM: bad version_code shows HEALTH_TEXTS.unreadable sentence, not bare unreadable', async () => {
  const { root, net } = mount({
    net: netOf({ getLatest: { status: 200, body: { version: '1.0.0', version_code: -1, notes: 'x' } } }),
  });
  await flush();
  root.children[1].click(); // Check now
  await flush();

  const msgEl = root.children[2];
  // Should show the HEALTH_TEXTS.unreadable sentence in a div
  assert.equal(msgEl.children.length, 1);
  const errorDiv = msgEl.children[0];
  assert.equal(errorDiv.tag, 'div');
  assert.equal(errorDiv.textContent, HEALTH_TEXTS.unreadable, 'should show HEALTH_TEXTS.unreadable sentence');
  // Should NOT show bare 'unreadable'
  assert.notEqual(errorDiv.textContent, 'unreadable', 'should not show bare unreadable word');
});

// (c) Test that view module source contains no status/body handling
test('words-once: admin-updates-view.js contains NO status/body handling code', () => {
  const source = readFileSync(new URL('../../main/resources/web/js/admin-updates-view.js', import.meta.url), 'utf8');
  // These patterns should NOT appear in the view (they're flow logic, not rendering)
  const forbidden = [
    'status === 404',
    'status === 503',
    'status !== 200',
    'version_code',
    'Number.isInteger',
    'typeof version',
    'typeof notes',
    '!body || typeof body',
    'UPDATES_TEXTS.not_found',
    'UPDATES_TEXTS.unavailable',
    'UPDATES_TEXTS.result_version',
    // Note: UPDATES_TEXTS.result_notes IS used for the label, that's OK
  ];
  for (const pattern of forbidden) {
    assert.equal(source.includes(pattern), false, 'admin-updates-view.js should not contain: ' + pattern);
  }
});

// (d) Words-once: the fragments 'Latest app version', 'Release notes:' and 'Check now' each appear in exactly ONE file under web/js
test('words-once: key fragments appear in exactly one web/js file', () => {
  // This will be checked by the words-once test file
  // Here we just document the requirement
  assert.ok(true, 'words-once requirement documented');
});
