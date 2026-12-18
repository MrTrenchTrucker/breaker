import test from 'node:test';
import assert from 'node:assert/strict';
import { MESSAGES } from '../../main/resources/web/js/signin.js';
import { PAGE_MESSAGES, initSigninPage } from '../../main/resources/web/js/signin-page.js';
import {
  CLEAN_URL, fakeCrypto, fakeElement, fakeFetch, fakeHistory, fakeLocation, fakeWindow, fillForm, happyRoutes,
  mountPage, response, submitEvent, submitHandler,
} from './signin-page-fixtures.mjs';
import { VALID_HASH } from './signin-fixtures.mjs';

const PAGE_IDS = ['signin-form', 'signin-username', 'signin-password', 'signin-submit', 'signin-status'];

// A parent that records the children appended to it.
function container() {
  const node = { children: [] };
  node.appendChild = (child) => { node.children.push(child); return child; };
  return node;
}

// An element for the confirmation block: a plain element that also takes children.
function blockElement(tag) {
  const made = fakeElement(tag);
  made.children = [];
  made.appendChild = (child) => { made.children.push(child); return child; };
  return made;
}

// Mounts the page on a document that builds the confirmation block when buildBlock is true. When it is false,
// createElement throws, so the confirmation fails at its first step and the hand-off opens from the fallback.
function mountConfirmation({ buildBlock }) {
  const log = [];
  const elements = {};
  for (const id of PAGE_IDS) elements[id] = fakeElement(id);
  const main = container();
  elements['signin-form'].parentNode = main;
  const doc = {
    getElementById: (id) => (Object.hasOwn(elements, id) ? elements[id] : null),
    createElement: (tag) => {
      if (!buildBlock) throw new Error('createElement refused');
      return blockElement(tag);
    },
  };
  const win = fakeWindow();
  const loc = fakeLocation(VALID_HASH, log);
  const net = fakeFetch(happyRoutes(), log);
  initSigninPage({
    document: doc,
    window: win,
    location: loc,
    history: fakeHistory(),
    fetch: net.fn,
    crypto: fakeCrypto(log),
    cleanUrl: CLEAN_URL,
  });
  return { els: elements, win, loc, calls: net.calls, main };
}

test('a success whose confirmation throws opens the hand-off with exactly 1 location.replace call', async () => {
  const m = mountConfirmation({ buildBlock: false });
  fillForm(m);
  await submitHandler(m)(submitEvent());
  assert.equal(m.main.children.length, 0, 'signin-page: the throw happens before any block is appended');
  assert.equal(m.loc.replaced.length, 1, 'signin-page: the hand-off is opened exactly 1 time');
  assert.equal(
    m.loc.replaced[0].startsWith('breaker://handoff?code='), true,
    'signin-page: the hand-off link is the app link',
  );
});

test('a success whose confirmation throws shows the signed in line as a status and not as an error', async () => {
  const m = mountConfirmation({ buildBlock: false });
  fillForm(m);
  await submitHandler(m)(submitEvent());
  const status = m.els['signin-status'];
  assert.equal(
    status.textContent.startsWith(PAGE_MESSAGES.signed_in), true,
    'signin-page: the status line starts with the signed in line',
  );
  assert.equal(status.getAttribute('role'), 'status', 'signin-page: the status line is a status, not an alert');
  assert.equal(status.classList.contains('is-error'), false, 'signin-page: the status line is not styled as an error');
});

test('a success whose confirmation throws returns the submit to the Sign in label without the busy look', async () => {
  const m = mountConfirmation({ buildBlock: false });
  fillForm(m);
  await submitHandler(m)(submitEvent());
  const button = m.els['signin-submit'];
  assert.equal(button.textContent, PAGE_MESSAGES.submit, 'signin-page: the submit reads the Sign in label');
  assert.equal(button.getAttribute('aria-busy'), null, 'signin-page: the submit carries no aria-busy attribute');
  assert.equal(button.classList.contains('is-busy'), false, 'signin-page: the submit carries no is-busy class');
});

test('a success whose confirmation throws does not leave the submit reading the busy label', async () => {
  const m = mountConfirmation({ buildBlock: false });
  fillForm(m);
  await submitHandler(m)(submitEvent());
  const button = m.els['signin-submit'];
  assert.notEqual(button.textContent, PAGE_MESSAGES.busy, 'signin-page: the submit does not read the busy label');
  assert.equal(button.disabled, true, 'signin-page: the submit stays disabled after a success');
});

test('control: a success with the confirmation block built leaves the status line empty and the form hidden', async () => {
  const m = mountConfirmation({ buildBlock: true });
  fillForm(m);
  await submitHandler(m)(submitEvent());
  assert.equal(m.main.children.length, 1, 'signin-page: the confirmation block is appended as 1 child');
  assert.equal(m.els['signin-status'].textContent, '', 'signin-page: the status line is empty when the block is shown');
  assert.equal(m.els['signin-form'].hidden, true, 'signin-page: the form is hidden when the block is shown');
  assert.equal(m.loc.replaced.length, 1, 'signin-page: the hand-off is opened exactly 1 time from the block');
});

test('a failed run restores the submit label, removes the busy look and enables the submit', async () => {
  const m = mountPage({ answers: happyRoutes({ '/v1/auth/login': async () => response(401) }) });
  fillForm(m);
  await submitHandler(m)(submitEvent());
  const button = m.els['signin-submit'];
  assert.equal(button.textContent, PAGE_MESSAGES.submit, 'signin-page: a failed run reads the Sign in label');
  assert.equal(button.getAttribute('aria-busy'), null, 'signin-page: a failed run leaves no aria-busy attribute');
  assert.equal(button.classList.contains('is-busy'), false, 'signin-page: a failed run leaves no is-busy class');
  assert.equal(button.disabled, false, 'signin-page: a failed run enables the submit');
  assert.equal(
    m.els['signin-status'].textContent, MESSAGES.bad_credentials,
    'signin-page: a failed run shows the failure line',
  );
});
