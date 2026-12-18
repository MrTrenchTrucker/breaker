import test from 'node:test';
import assert from 'node:assert/strict';
import { HANDOFF_DELAY_MS, initSigninPage } from '../../main/resources/web/js/signin-page.js';
import { MESSAGES } from '../../main/resources/web/js/signin.js';
import {
  CLEAN_URL, fakeCrypto, fakeFetch, fakeHistory, fakeLocation, fillForm, happyRoutes, response, submitEvent,
  submitHandler, until,
} from './signin-page-fixtures.mjs';
import { CODE_TEXT, VALID_HASH, deferred, saltAnswer } from './signin-fixtures.mjs';

const URL = 'breaker://handoff?code=' + CODE_TEXT;
const IDS = ['signin-form', 'signin-username', 'signin-password', 'signin-submit', 'signin-status'];

// A plain element. Its text writes are recorded, and it keeps its attributes and classes in its own maps.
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

// A document with the page elements inside a main element, and a createElement that records what it makes.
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

// A window whose setTimeout only records its callback and delay, so no test waits for real time.
function makeWindow() {
  const win = { listeners: [], timers: [], cleared: [] };
  win.addEventListener = (type, fn) => { win.listeners.push({ type, fn }); };
  win.setTimeout = (fn, delay) => { win.timers.push({ fn, delay }); return win.timers.length; };
  win.clearTimeout = (id) => { win.cleared.push(id); };
  return win;
}

function mount(options = {}) {
  const log = [];
  const doc = makeDocument();
  if (options.noElements) doc.createElement = () => { throw new Error('elements are not available'); };
  const win = makeWindow();
  const loc = fakeLocation(VALID_HASH, log);
  const net = fakeFetch(options.answers ?? happyRoutes(), log);
  initSigninPage({
    document: doc, window: win, location: loc, history: fakeHistory(), fetch: net.fn,
    crypto: fakeCrypto(log), cleanUrl: CLEAN_URL,
  });
  return { els: doc.els, doc, win, loc, calls: net.calls, log };
}

function doneBlock(m) {
  return m.doc.main.children.find((child) => child.className === 'signin-done');
}

test('while a run is pending the submit reads Signing in and is disabled with aria-busy true', async () => {
  const hold = deferred();
  const m = mount({ answers: happyRoutes({ '/v1/auth/salt': () => hold.promise }) });
  fillForm(m, '  alice  ');
  const button = m.els['signin-submit'];
  const pending = submitHandler(m)(submitEvent());
  await until(() => m.calls.length === 1);
  try {
    assert.equal(button.textContent, 'Signing in...');
    assert.equal(button.disabled, true);
    assert.equal(button.getAttribute('aria-busy'), 'true');
    assert.equal(button.classList.contains('is-busy'), true);
  } finally {
    hold.resolve(response(200, saltAnswer().body));
    await pending;
  }
});

test('after a failure the submit reads Sign in, is enabled, and the failure line is unchanged', async () => {
  const m = mount({ answers: happyRoutes({ '/v1/auth/login': async () => response(401) }) });
  fillForm(m, '  alice  ');
  await submitHandler(m)(submitEvent());
  const button = m.els['signin-submit'];
  assert.equal(button.textContent, 'Sign in');
  assert.equal(button.disabled, false);
  assert.equal(button.getAttribute('aria-busy'), null);
  assert.equal(button.classList.contains('is-busy'), false);
  assert.equal(m.els['signin-status'].textContent, MESSAGES.bad_credentials);
});

test('on success the form is hidden and a confirmation block shows the name, the opening line and the button', async () => {
  const m = mount();
  fillForm(m, '  alice  ');
  await submitHandler(m)(submitEvent());
  assert.equal(m.els['signin-form'].hidden, true);
  const block = doneBlock(m);
  assert.ok(block, 'the confirmation block is appended to the main element');
  assert.equal(block.getAttribute('role'), 'status');
  const [title, opening, button, note] = block.children;
  assert.equal(title.className, 'signin-done-name');
  assert.equal(title.textContent, 'Signed in as alice.');
  assert.equal(opening.textContent, 'Opening Breaker.');
  assert.equal(button.tag, 'button');
  assert.equal(button.type, 'button');
  assert.equal(button.className, 'button-primary signin-open');
  assert.equal(button.textContent, 'Open Breaker');
  assert.equal(note.className, 'note');
  assert.equal(note.textContent, 'If Breaker does not open, tap Open Breaker.');
});

test('the hand-off waits for the recorded timer and then opens once with the code', async () => {
  const m = mount();
  fillForm(m, '  alice  ');
  await submitHandler(m)(submitEvent());
  assert.equal(HANDOFF_DELAY_MS, 1000);
  assert.deepEqual(m.loc.replaced, []);
  assert.equal(m.win.timers.length, 1);
  assert.equal(m.win.timers[0].delay, HANDOFF_DELAY_MS);
  m.win.timers[0].fn();
  m.win.timers[0].fn();
  assert.deepEqual(m.loc.replaced, [URL]);
});

test('clicking Open Breaker opens the same URL once, and derive, login and start each ran once overall', async () => {
  const m = mount();
  fillForm(m, '  alice  ');
  await submitHandler(m)(submitEvent());
  const button = doneBlock(m).children.find((child) => child.tag === 'button');
  const click = button.listeners.find((entry) => entry.type === 'click');
  assert.ok(click, 'the Open Breaker button has a click handler');
  click.fn(submitEvent());
  assert.deepEqual(m.loc.replaced, [URL]);
  m.win.timers[0].fn();
  assert.deepEqual(m.loc.replaced, [URL]);
  assert.equal(m.log.filter((entry) => entry === 'derive').length, 1);
  assert.equal(m.log.filter((entry) => entry === 'fetch /v1/auth/login').length, 1);
  assert.equal(m.log.filter((entry) => entry === 'fetch /v1/auth/handoff/start').length, 1);
});

test('the code string is in no text node, attribute or href of the fake document', async () => {
  const m = mount();
  fillForm(m, '  alice  ');
  await submitHandler(m)(submitEvent());
  assert.ok(doneBlock(m), 'the confirmation block exists, so the scan covers the new elements');
  for (const el of m.doc.all) {
    const seen = [el.textContent, el.href, el.value, ...el.writes, ...Object.values(el.attrs)];
    const hits = seen.filter((value) => typeof value === 'string' && value.includes(CODE_TEXT));
    assert.deepEqual(hits, [], 'element ' + el.tag + ' carries the sign-in code');
  }
});

test('a confirmation that throws opens the hand-off at once, once, with no timer', async () => {
  const m = mount({ noElements: true });
  fillForm(m, '  alice  ');
  await submitHandler(m)(submitEvent());
  assert.deepEqual(m.loc.replaced, [URL]);
  assert.equal(m.win.timers.length, 0);
});
