import test from 'node:test';
import assert from 'node:assert/strict';
import { MESSAGES } from '../../main/resources/web/js/signin.js';
import { PAGE_MESSAGES } from '../../main/resources/web/js/signin-page.js';
import { fillForm, happyRoutes, pagehideHandler, response, submitEvent, submitHandler, until } from './signin-page-fixtures.mjs';
import { deferred, saltAnswer } from './signin-fixtures.mjs';
import { mountEnv } from './signin-page-env.mjs';

test('pagehide during a held run on a live page, then the run ends, shows the generic sentence and not the network sentence', async () => {
  const hold = deferred();
  const m = mountEnv({ answers: happyRoutes({ '/v1/auth/salt': () => hold.promise }) });
  fillForm(m, 'alice');
  const pending = submitHandler(m)(submitEvent());
  await until(() => m.calls.length === 1);
  pagehideHandler(m)();
  hold.resolve(response(200, saltAnswer().body));
  await pending;
  const text = m.els['signin-status'].textContent;
  assert.equal(text, PAGE_MESSAGES.unexpected);
  assert.equal(text, 'Sign-in could not finish. Try again.');
  assert.equal(text.includes(MESSAGES.network), false, 'the connection-failed sentence must not show after a wipe');
});
