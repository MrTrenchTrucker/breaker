import test from 'node:test';
import assert from 'node:assert/strict';
import { PAGE_MESSAGES, initSigninPage } from '../../main/resources/web/js/signin-page.js';
import {
  CLEAN_URL, fakeCrypto, fakeDocument, fakeFetch, fakeHistory, fakeLocation, fakeWindow, fillForm, happyRoutes,
  submitEvent, submitHandler,
} from './signin-page-fixtures.mjs';
import { CODE_TEXT, VALID_HASH } from './signin-fixtures.mjs';
import { refusingStorage } from './signin-page-env.mjs';

const URL = 'breaker://handoff?code=' + CODE_TEXT;

// A plain element for the confirmation block: the page sets its class, text and attributes.
function makeNode(tag) {
  return {
    tag, className: '', type: '', textContent: '', attrs: {},
    setAttribute(name, value) { this.attrs[name] = String(value); },
    addEventListener() {},
    appendChild() {},
  };
}

// Options: storage sets the window's sessionStorage; without it the window has no sessionStorage property at all.
function mount(options = {}) {
  const log = [];
  const doc = fakeDocument();
  const blocks = [];
  doc.elements['signin-form'].parentNode = { appendChild: (child) => { blocks.push(child); } };
  doc.createElement = (tag) => makeNode(tag);
  const win = fakeWindow();
  if ('storage' in options) win.sessionStorage = options.storage;
  const loc = fakeLocation(VALID_HASH, log);
  const net = fakeFetch(happyRoutes(), log);
  initSigninPage({
    document: doc, window: win, location: loc, history: fakeHistory(), fetch: net.fn,
    crypto: fakeCrypto(log), cleanUrl: CLEAN_URL,
  });
  return { els: doc.elements, loc, blocks };
}

test('a storage whose methods throw does not stop the page from loading and shows no interrupted line', () => {
  const m = mount({ storage: refusingStorage() });
  const status = m.els['signin-status'];
  assert.equal(m.els['signin-submit'].disabled, false);
  assert.equal(status.textContent, '');
  assert.notEqual(status.textContent, PAGE_MESSAGES.interrupted);
  assert.notEqual(status.getAttribute('role'), 'alert');
});

test('a storage whose methods throw does not stop a sign-in run, and the confirmation block shows', async () => {
  const m = mount({ storage: refusingStorage() });
  fillForm(m, 'alice');
  await submitHandler(m)(submitEvent());
  assert.equal(m.blocks.length, 1);
  assert.equal(m.blocks[0].className, 'signin-done');
  assert.equal(m.els['signin-status'].textContent, '');
  assert.deepEqual(m.loc.replaced, [URL]);
});

test('a missing sessionStorage property does not stop the page', async () => {
  const m = mount({});
  assert.equal(m.els['signin-submit'].disabled, false);
  assert.notEqual(m.els['signin-status'].textContent, PAGE_MESSAGES.interrupted);
  fillForm(m, 'alice');
  await submitHandler(m)(submitEvent());
  assert.deepEqual(m.loc.replaced, [URL]);
});
