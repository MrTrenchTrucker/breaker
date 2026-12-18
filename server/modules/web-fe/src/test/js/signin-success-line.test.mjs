import test from 'node:test';
import assert from 'node:assert/strict';
import { PAGE_MESSAGES, initSigninPage } from '../../main/resources/web/js/signin-page.js';
import {
  CLEAN_URL, fakeCrypto, fakeFetch, fakeHistory, fakeLocation, fillForm, happyRoutes, submitEvent, submitHandler,
} from './signin-page-fixtures.mjs';
import { CODE_TEXT, VALID_HASH } from './signin-fixtures.mjs';

const URL = 'breaker://handoff?code=' + CODE_TEXT;
const ZERO_SUMMARY = 'Pending transcriptions: 0 converted, 0 skipped, 0 failed.';
const IDS = ['signin-form', 'signin-username', 'signin-password', 'signin-submit', 'signin-status'];

// The same plain element and document as signin-feedback.test.mjs: every text write is recorded.
function makeElement(tag, all) {
  let text = '';
  const attrs = {};
  const classes = new Set();
  const el = {
    tag, id: '', value: '', disabled: false, hidden: false, type: '', className: '', attrs,
    children: [], parentNode: null, listeners: [], writes: [],
    get textContent() { return text; },
    set textContent(next) { text = String(next); el.writes.push(text); },
    setAttribute(name, value) { attrs[name] = String(value); },
    removeAttribute(name) { delete attrs[name]; },
    getAttribute(name) { return Object.hasOwn(attrs, name) ? attrs[name] : null; },
    classList: {
      add: (name) => { classes.add(name); },
      remove: (name) => { classes.delete(name); },
      contains: (name) => classes.has(name),
    },
    appendChild(child) { child.parentNode = el; el.children.push(child); return child; },
    addEventListener(type, fn) { el.listeners.push({ type, fn }); },
  };
  all.push(el);
  return el;
}

function makeDocument() {
  const all = [];
  const byId = {};
  for (const id of IDS) {
    byId[id] = makeElement('input', all);
    byId[id].id = id;
  }
  const main = makeElement('main', all);
  main.appendChild(byId['signin-form']);
  return {
    all, main, els: byId,
    getElementById: (id) => (Object.hasOwn(byId, id) ? byId[id] : null),
    createElement: (tag) => makeElement(tag, all),
  };
}

function makeWindow() {
  const win = { listeners: [], timers: [] };
  win.addEventListener = (type, fn) => { win.listeners.push({ type, fn }); };
  win.setTimeout = (fn, delay) => { win.timers.push({ fn, delay }); return win.timers.length; };
  win.clearTimeout = () => {};
  return win;
}

// Options: divRefused makes createElement throw for the div tag only, so the confirmation block cannot be built.
function mount(options = {}) {
  const log = [];
  const doc = makeDocument();
  if (options.divRefused) {
    doc.createElement = (tag) => {
      if (tag === 'div') throw new Error('div refused');
      return makeElement(tag, doc.all);
    };
  }
  const win = makeWindow();
  const loc = fakeLocation(VALID_HASH, log);
  const net = fakeFetch(happyRoutes(), log);
  initSigninPage({
    document: doc, window: win, location: loc, history: fakeHistory(), fetch: net.fn,
    crypto: fakeCrypto(log), cleanUrl: CLEAN_URL,
  });
  return { els: doc.els, doc, win, loc, calls: net.calls, log };
}

test('success with the confirmation block leaves the status line empty and no returning sentence anywhere in the page', async () => {
  const m = mount();
  fillForm(m, '  alice  ');
  await submitHandler(m)(submitEvent());
  const status = m.els['signin-status'];
  assert.equal(status.textContent, '');
  assert.equal(status.getAttribute('role'), 'status');
  assert.equal(status.classList.contains('is-error'), false);
  for (const el of m.doc.all) {
    const seen = [el.textContent, ...el.writes];
    assert.equal(seen.some((value) => value.includes('Returning to the app')), false, 'element ' + el.tag + ' names the return');
  }
  const block = m.doc.main.children.find((child) => child.className === 'signin-done');
  assert.ok(block, 'the confirmation block is shown');
  assert.equal(block.children[0].textContent, 'Signed in as alice.');
});

test('without the block (confirmation throws) the status line keeps the signed-in sentence', async () => {
  const m = mount({ divRefused: true });
  fillForm(m, '  alice  ');
  await submitHandler(m)(submitEvent());
  assert.equal(m.els['signin-status'].textContent, PAGE_MESSAGES.signed_in + ' ' + ZERO_SUMMARY);
  assert.deepEqual(m.loc.replaced, [URL]);
  assert.equal(m.win.timers.length, 0);
});
