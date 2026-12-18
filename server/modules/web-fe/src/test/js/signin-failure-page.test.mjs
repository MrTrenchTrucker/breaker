import test from 'node:test';
import assert from 'node:assert/strict';
import { MESSAGES } from '../../main/resources/web/js/signin.js';
import { PAGE_MESSAGES } from '../../main/resources/web/js/signin-page.js';
import { fakeCrypto, fillForm, happyRoutes, mountPage, response, submitEvent, submitHandler } from './signin-page-fixtures.mjs';
import { loginAnswer } from './signin-fixtures.mjs';

const SIGNED_IN_LINE = PAGE_MESSAGES.signed_in + ' Pending transcriptions: 0 converted, 0 skipped, 0 failed.';

function statusOf(m) { return m.els['signin-status']; }

// The status line is an alert with the error style.
function expectError(m) {
  assert.equal(statusOf(m).getAttribute('role'), 'alert');
  assert.equal(statusOf(m).classList.contains('is-error'), true);
}

// The button is back to its idle state and the password field is empty.
function expectRestored(m) {
  const button = m.els['signin-submit'];
  assert.equal(button.textContent, 'Sign in');
  assert.equal(button.disabled, false);
  assert.equal(button.getAttribute('aria-busy'), null);
  assert.equal(button.classList.contains('is-busy'), false);
  assert.equal(m.els['signin-password'].value, '');
}

test('the generic sentence is the same text on the page and in the flow', () => {
  assert.equal(PAGE_MESSAGES.unexpected, MESSAGES.unexpected);
  assert.equal(MESSAGES.unexpected, 'Sign-in could not finish. Try again.');
});

test('a failed sign-in shows the alert line in the error style and restores the button', async () => {
  const m = mountPage({ answers: happyRoutes({ '/v1/auth/login': async () => response(401) }) });
  fillForm(m);
  await submitHandler(m)(submitEvent());
  assert.equal(statusOf(m).textContent, MESSAGES.bad_credentials);
  expectError(m);
  expectRestored(m);
});

test('a TypeError inside the flow shows the generic line as an alert and restores the button', async () => {
  const crypto = fakeCrypto([], { derive: async () => { throw new TypeError('broke'); } });
  const m = mountPage({ crypto });
  fillForm(m);
  await submitHandler(m)(submitEvent());
  assert.equal(statusOf(m).textContent, PAGE_MESSAGES.unexpected);
  expectError(m);
  expectRestored(m);
});

test('a rejected request shows the network line, not the generic one', async () => {
  const m = mountPage({
    answers: happyRoutes({ '/v1/auth/salt': async () => { throw new TypeError('Failed to fetch'); } }),
  });
  fillForm(m);
  await submitHandler(m)(submitEvent());
  assert.equal(statusOf(m).textContent, MESSAGES.network);
  expectError(m);
  expectRestored(m);
});

test('a success after a failure shows the status role with no error style', async () => {
  let refuse = true;
  const m = mountPage({
    answers: happyRoutes({ '/v1/auth/login': async () => (refuse ? response(401) : response(200, loginAnswer().body)) }),
  });
  fillForm(m);
  await submitHandler(m)(submitEvent());
  expectError(m);
  refuse = false;
  fillForm(m);
  await submitHandler(m)(submitEvent());
  assert.equal(statusOf(m).getAttribute('role'), 'status');
  assert.equal(statusOf(m).classList.contains('is-error'), false);
  assert.equal(statusOf(m).textContent, SIGNED_IN_LINE);
});

test('a throw inside the handler resolves the handler and shows the generic line', async () => {
  const m = mountPage();
  fillForm(m);
  statusOf(m).throwOn = SIGNED_IN_LINE;
  await submitHandler(m)(submitEvent());
  assert.equal(statusOf(m).textContent, PAGE_MESSAGES.unexpected);
  expectError(m);
  expectRestored(m);
});
