import test from 'node:test';
import assert from 'node:assert/strict';
import { initSigninPage } from '../../main/resources/web/js/signin-page.js';
import {
  CLEAN_URL, fakeCrypto, fakeDocument, fakeFetch, fakeHistory, fakeLocation, fakeWindow, fillForm, happyRoutes,
  pagehideHandler, submitEvent, submitHandler,
} from './signin-page-fixtures.mjs';
import { CODE_TEXT, VALID_HASH } from './signin-fixtures.mjs';

const URL = 'breaker://handoff?code=' + CODE_TEXT;
const TIMER_ID = 42;

// A plain element for the confirmation block: the page sets its class, text and attributes.
function makeNode(tag) {
  return {
    tag, className: '', type: '', textContent: '', attrs: {},
    setAttribute(name, value) { this.attrs[name] = String(value); },
    addEventListener() {},
    appendChild() {},
  };
}

// A page whose window records every timer: setTimeout returns TIMER_ID and clearTimeout records its argument.
function mount() {
  const log = [];
  const doc = fakeDocument();
  const blocks = [];
  doc.elements['signin-form'].parentNode = { appendChild: (child) => { blocks.push(child); } };
  doc.createElement = (tag) => makeNode(tag);
  const win = fakeWindow();
  win.timers = [];
  win.cleared = [];
  win.setTimeout = (fn, delay) => { win.timers.push({ fn, delay }); return TIMER_ID; };
  win.clearTimeout = (id) => { win.cleared.push(id); };
  const loc = fakeLocation(VALID_HASH, log);
  const net = fakeFetch(happyRoutes(), log);
  initSigninPage({
    document: doc, window: win, location: loc, history: fakeHistory(), fetch: net.fn,
    crypto: fakeCrypto(log), cleanUrl: CLEAN_URL,
  });
  return { els: doc.elements, win, loc, blocks };
}

test('pagehide during the hand-off wait clears the hand-off timer once, with the recorded id', async () => {
  const m = mount();
  fillForm(m, 'alice');
  await submitHandler(m)(submitEvent());
  assert.equal(m.blocks.length, 1, 'the confirmation block is shown, so the wait is armed');
  assert.equal(m.win.timers.length, 1);
  assert.equal(m.win.timers[0].delay, 1000);
  pagehideHandler(m)();
  assert.deepEqual(m.win.cleared, [TIMER_ID]);
});

test('without pagehide the timer is not cleared and the hand-off opens when the timer fires', async () => {
  const m = mount();
  fillForm(m, 'alice');
  await submitHandler(m)(submitEvent());
  assert.deepEqual(m.win.cleared, []);
  assert.deepEqual(m.loc.replaced, []);
  m.win.timers[0].fn();
  assert.deepEqual(m.loc.replaced, [URL]);
});
