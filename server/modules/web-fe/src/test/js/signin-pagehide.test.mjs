import test from 'node:test';
import assert from 'node:assert/strict';
import { fakeCrypto, fillForm, happyRoutes, pagehideHandler, response, submitEvent, submitHandler, until } from './signin-page-fixtures.mjs';
import { BOX_PUB, deferred, saltAnswer, sessionText } from './signin-fixtures.mjs';
import { mountEnv } from './signin-page-env.mjs';

const LOGOUT = '/v1/auth/logout';
const logoutCalls = (m) => m.calls.filter((call) => call.url === LOGOUT);

// A run held inside the session: the login is answered and the box key step waits on a deferred.
function heldInSession() {
  const hold = deferred();
  let reached = 0;
  const crypto = fakeCrypto([], { boxPublicKey: () => { reached += 1; return hold.promise; } });
  const m = mountEnv({ crypto });
  fillForm(m, 'alice');
  const pending = submitHandler(m)(submitEvent());
  return { m, pending, release: () => hold.resolve(new Uint8Array(BOX_PUB)), reached: () => reached };
}

test('pagehide during a session sends exactly one keepalive logout, with the token in the header only', async () => {
  const { m, pending, release, reached } = heldInSession();
  await until(() => reached() === 1);
  pagehideHandler(m)();
  const logouts = logoutCalls(m);
  assert.equal(logouts.length, 1);
  assert.equal(logouts[0].init.headers.Authorization, 'Bearer ' + sessionText);
  assert.equal(logouts[0].init.keepalive, true);
  assert.equal(logouts[0].url.includes(sessionText), false, 'the token must not be in the URL');
  release();
  await pending;
});

test('pagehide during a session, then the normal logout of the run, sends one logout in total', async () => {
  const { m, pending, release, reached } = heldInSession();
  await until(() => reached() === 1);
  pagehideHandler(m)();
  release();
  await pending;
  assert.equal(logoutCalls(m).length, 1);
});

test('pagehide before the login is answered sends no logout', async () => {
  const hold = deferred();
  const m = mountEnv({ answers: happyRoutes({ '/v1/auth/salt': () => hold.promise }) });
  fillForm(m, 'alice');
  const pending = submitHandler(m)(submitEvent());
  await until(() => m.calls.length === 1);
  pagehideHandler(m)();
  hold.resolve(response(200, saltAnswer().body));
  await pending;
  assert.equal(logoutCalls(m).length, 0);
});

test('pagehide after the run finished sends no logout beyond the normal one', async () => {
  const m = mountEnv();
  fillForm(m, 'alice');
  await submitHandler(m)(submitEvent());
  const before = logoutCalls(m).length;
  assert.equal(before, 1);
  pagehideHandler(m)();
  assert.equal(logoutCalls(m).length, before);
});
