import test from 'node:test';
import assert from 'node:assert/strict';
import { PAGE_MESSAGES, RUN_FLAG_KEY, initSigninPage } from '../../main/resources/web/js/signin-page.js';
import { BOX_PUB, CODE_TEXT, VALID_HASH, deferred } from './signin-fixtures.mjs';
import {
  CLEAN_URL, fakeCrypto, fakeDocument, fakeFetch, fakeHistory, fakeLocation, fakeWindow, fillForm, happyRoutes,
  pagehideHandler, submitEvent, submitHandler, until,
} from './signin-page-fixtures.mjs';
import { fakeStorage, mountEnv } from './signin-page-env.mjs';

const APP_LINK = 'breaker://handoff?code=' + CODE_TEXT;

// A minimal element for the confirmation block the page builds at run time. A click listener is kept for the test to fire.
function makeNode(tag) {
  const node = {
    tag, id: '', className: '', type: '', value: '', textContent: '', parentNode: null,
    children: [], listeners: [], attrs: {},
  };
  node.appendChild = (child) => { child.parentNode = node; node.children.push(child); return child; };
  node.setAttribute = (name, value) => { node.attrs[name] = String(value); };
  node.getAttribute = (name) => (Object.hasOwn(node.attrs, name) ? node.attrs[name] : null);
  node.removeAttribute = (name) => { delete node.attrs[name]; };
  node.addEventListener = (type, fn) => { node.listeners.push({ type, fn }); };
  node.classList = { add() {}, remove() {}, contains: () => false };
  return node;
}

// A sign-in page whose confirmation block lands in blocks and whose window records each timer, so a test fires them by hand.
function mountWithTimers() {
  const log = [];
  const doc = fakeDocument();
  const blocks = [];
  doc.elements['signin-form'].parentNode = { appendChild: (child) => { blocks.push(child); return child; } };
  doc.createElement = makeNode;
  const win = fakeWindow();
  win.sessionStorage = fakeStorage();
  win.timers = [];
  win.setTimeout = (fn, delay) => { win.timers.push({ fn, delay }); return win.timers.length; };
  win.clearTimeout = () => {};
  const loc = fakeLocation(VALID_HASH, log);
  const net = fakeFetch(happyRoutes(), log);
  initSigninPage({
    document: doc, window: win, location: loc, history: fakeHistory(), fetch: net.fn,
    crypto: fakeCrypto(log), cleanUrl: CLEAN_URL,
  });
  return { els: doc.elements, win, loc, blocks };
}

function pressOpen(m) {
  const button = m.blocks[0].children.find((child) => child.tag === 'button');
  const click = button.listeners.find((entry) => entry.type === 'click');
  assert.ok(click, 'the Open Breaker button has a click handler');
  click.fn(submitEvent());
}

function pageshowHandler(m) {
  const found = m.win.listeners.find((entry) => entry.type === 'pageshow');
  assert.ok(found, 'the page listens for pageshow');
  return found.fn;
}

// A run held inside the session: the box key step waits on a deferred, so a test can hide and restore the page mid-run.
function heldRun() {
  const hold = deferred();
  let reached = 0;
  const crypto = fakeCrypto([], { boxPublicKey: () => { reached += 1; return hold.promise; } });
  const m = mountEnv({ crypto });
  fillForm(m, 'alice');
  const pending = submitHandler(m)(submitEvent());
  return { m, pending, release: () => hold.resolve(new Uint8Array(BOX_PUB)), reached: () => reached };
}

test('the Open Breaker button opens the app link again after the hand-off timer has fired', async () => {
  const m = mountWithTimers();
  fillForm(m, 'alice');
  await submitHandler(m)(submitEvent());
  assert.equal(m.blocks.length, 1);
  m.win.timers[0].fn();
  assert.deepEqual(m.loc.replaced, [APP_LINK]);
  pressOpen(m);
  assert.deepEqual(m.loc.replaced, [APP_LINK, APP_LINK]);
});

test('a press before the timer opens once, and the timer after it adds no second open', async () => {
  const m = mountWithTimers();
  fillForm(m, 'alice');
  await submitHandler(m)(submitEvent());
  pressOpen(m);
  m.win.timers[0].fn();
  assert.deepEqual(m.loc.replaced, [APP_LINK]);
});

test('a pagehide during a run and a pageshow after it clear the hidden flag, so the run removes its run flag', async () => {
  const { m, pending, release, reached } = heldRun();
  await until(() => reached() === 1);
  pagehideHandler(m)();
  pageshowHandler(m)();
  release();
  await pending;
  assert.equal(m.storage.map.has(RUN_FLAG_KEY), false);
});

test('a page loaded after a restore shows no interrupted line when the held run finished in the restored page', async () => {
  const { m, pending, release, reached } = heldRun();
  await until(() => reached() === 1);
  pagehideHandler(m)();
  pageshowHandler(m)();
  release();
  await pending;
  const next = mountEnv({ storage: m.storage });
  assert.notEqual(next.els['signin-status'].textContent, PAGE_MESSAGES.interrupted);
});
