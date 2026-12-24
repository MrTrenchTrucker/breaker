import test from 'node:test';
import assert from 'node:assert/strict';
import { mountAdminTokens } from '../../main/resources/web/js/admin-tokens-view.js';

// The expiry box inside the create form of the agent tokens: what a click on the create button sends for it, and what
// it refuses before anything is sent.

const PAST = 'That day is already over in UTC time. Pick a later day, or leave the box empty.';
const INCOMPLETE = 'The date is not complete. Pick a day, or leave the box empty.';
const NOON = Date.parse('2027-03-15T12:00:00Z');

function fakeElement(tag) {
  const element = {
    tag, children: [], listeners: [], textContent: '', value: '', disabled: false, hidden: false, type: '',
    className: '', id: '',
  };
  Object.defineProperty(element, 'firstChild', { get() { return element.children[0] ?? null; } });
  element.appendChild = (child) => { element.children.push(child); return child; };
  element.removeChild = (child) => {
    const index = element.children.indexOf(child);
    if (index >= 0) element.children.splice(index, 1);
    return child;
  };
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  element.click = () => {
    for (const listener of element.listeners) if (listener.type === 'click') listener.fn();
  };
  return element;
}

globalThis.document = { createElement: (tag) => fakeElement(tag) };

function find(node, id) {
  if (node.id === id) return node;
  for (const child of node.children) {
    const found = find(child, id);
    if (found !== null) return found;
  }
  return null;
}

async function flush() {
  for (let index = 0; index < 30; index += 1) await Promise.resolve();
}

async function mount(clock = () => NOON) {
  const sent = [];
  const root = fakeElement('root');
  mountAdminTokens(root, {
    getToken: () => 'tok',
    onSignedOut() {},
    net: {
      listTokens: async () => ({ status: 200, body: [] }),
      createToken: async (token, request) => {
        sent.push(request);
        return { status: 201, body: { token: 'made-up-token' } };
      },
      revokeToken: async () => ({ status: 204, body: null }),
    },
    format: (value) => String(value),
    now: clock,
  });
  await flush();
  find(root, 'token-name').value = 'agent';
  // With no list of users the owner is typed.
  find(root, 'token-owner-typed').value = 'alice';
  const button = root.children[7];
  assert.equal(button.textContent, 'Create agent token');
  const expiry = find(root, 'token-expiry');
  const press = async () => { button.click(); await flush(); };
  return { sent, button, expiry, press, message: root.children[1] };
}

test('a picked day is sent as the end of that day in UTC', async () => {
  const form = await mount();
  form.expiry.value = '2027-04-01';
  await form.press();
  assert.equal(form.sent.length, 1);
  assert.equal(form.sent[0].expires_at, '2027-04-01T23:59:59Z');
});

test('an empty date box is sent as null', async () => {
  const form = await mount();
  await form.press();
  assert.equal(form.sent.length, 1);
  assert.equal(form.sent[0].expires_at, null);
});

test('a past day sends nothing and shows the sentence', async () => {
  const form = await mount();
  form.expiry.value = '2027-03-14';
  await form.press();
  assert.equal(form.sent.length, 0, 'nothing is sent');
  assert.equal(form.message.textContent, PAST);
});

test('a half typed date sends nothing and shows the sentence', async () => {
  const form = await mount();
  form.expiry.validity = { badInput: true };
  await form.press();
  assert.equal(form.sent.length, 0, 'nothing is sent');
  assert.equal(form.message.textContent, INCOMPLETE);
});

test('a year of five digits sends nothing and shows the sentence', async () => {
  const form = await mount();
  form.expiry.value = '12027-01-31';
  await form.press();
  assert.equal(form.sent.length, 0, 'nothing is sent');
  assert.equal(form.message.textContent, INCOMPLETE);
});

test('after a refused day the create button is free and a good day is sent', async () => {
  const form = await mount();
  form.expiry.value = '2027-03-14';
  await form.press();
  assert.equal(form.button.disabled, false, 'the button stays available');
  form.expiry.value = '2027-03-15';
  await form.press();
  assert.deepEqual(form.sent.map((request) => request.expires_at), ['2027-03-15T23:59:59Z']);
});

test('the day is judged by the clock of the click, not of the mount', async () => {
  let time = NOON;
  const form = await mount(() => time);
  form.expiry.value = '2027-03-15';
  time = Date.parse('2027-03-16T00:00:00Z');
  await form.press();
  assert.equal(form.sent.length, 0, 'nothing is sent');
  assert.equal(form.message.textContent, PAST);
});
