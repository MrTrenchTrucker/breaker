import test from 'node:test';
import assert from 'node:assert/strict';
import { mountDevices } from '../../main/resources/web/js/devices-view.js';
import { MESSAGES } from '../../main/resources/web/js/devices.js';
import { mountSettings, SETTINGS_MESSAGES } from '../../main/resources/web/js/settings-view.js';

const DEVICES_SENTENCE = "Closing a tab keeps you signed in. Use Sign out to end this browser's session.";
const SETTINGS_SENTENCE = "Signing out ends this browser's session and removes what the browser stored.";

// The devices view builds its elements with the global document, so the test installs a plain element
// whose textContent records what it is given. Markup setters are absent, so a view that writes markup fails.
function fakeElement(tag) {
  const element = { tag, children: [], listeners: [], writes: [], text: '', disabled: false, hidden: false };
  Object.defineProperty(element, 'textContent', {
    enumerable: true,
    get() { return element.text; },
    set(next) {
      element.writes.push(next);
      element.text = next;
    },
  });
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
  return element;
}

// A device-calls object that is never reached: the test mounts with no token, so no call is sent.
function netStub() {
  return {
    listDevices: async () => ({ status: 200, body: { devices: [] } }),
    signOutDevice: async () => ({ status: 204, body: null }),
    signOutAllDevices: async () => ({ status: 204, body: null }),
    renameDevice: async () => ({ status: 204, body: null }),
  };
}

// The settings view builds elements with the document it is given and reads their textContent back.
function makeNode(tag) {
  const node = {
    tag,
    _children: [],
    _attributes: new Map(),
    classList: {
      _set: new Set(),
      add(c) { this._set.add(c); },
      remove(c) { this._set.delete(c); },
      contains(c) { return this._set.has(c); },
    },
    appendChild(child) { this._children.push(child); return child; },
    setAttribute(name, value) { this._attributes.set(name, value); },
    getAttribute(name) { return this._attributes.get(name) ?? null; },
    addEventListener() {},
    get textContent() { return this._children.map((c) => c.textContent).join(''); },
    set textContent(v) { this._children = [{ textContent: v }]; },
  };
  return node;
}

function makeDocument() {
  return { createElement(tag) { return makeNode(tag); } };
}

// Every element under the node that carries the help-text class, in document order.
function helpParagraphs(node, out = []) {
  if (node.classList && node.classList.contains('help-text')) out.push(node);
  for (const child of node._children || []) helpParagraphs(child, out);
  return out;
}

test('devices view puts the closing-a-tab sentence in its DOM text', () => {
  globalThis.document = { createElement: fakeElement };
  const root = fakeElement('div');
  // The sentence shows only for a kept sign-in, so this direct mount passes a kept getter that answers true.
  mountDevices(root, { getToken: () => null, onSignedOut: () => {}, net: netStub(), format: (iso) => iso, kept: () => true });
  assert.equal(MESSAGES.session_note, DEVICES_SENTENCE, 'the devices words table holds the closing-a-tab sentence');
  const texts = root.children.map((child) => child.textContent);
  assert.ok(texts.includes(DEVICES_SENTENCE), 'no element directly under the devices root holds the closing-a-tab sentence');
});

test('settings view puts the sign-out sentence in its DOM text', () => {
  const root = makeNode('div');
  mountSettings(root, { setTheme: () => {}, document: makeDocument(), initial: null });
  assert.equal(SETTINGS_MESSAGES.session, SETTINGS_SENTENCE, 'the settings words table holds the sign-out sentence');
  const texts = helpParagraphs(root).map((el) => el.textContent);
  assert.ok(texts.includes(SETTINGS_SENTENCE), 'no help paragraph of the settings view holds the sign-out sentence');
});
