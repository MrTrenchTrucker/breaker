import test from 'node:test';
import assert from 'node:assert/strict';
import { PAGE_MESSAGES, RUN_FLAG_KEY } from '../../main/resources/web/js/signin-page.js';
import { fakeCrypto, fillForm, happyRoutes, response, submitEvent, submitHandler, until } from './signin-page-fixtures.mjs';
import { CODE_TEXT, deferred, saltAnswer } from './signin-fixtures.mjs';
import { fakeStorage, mountEnv, refusingStorage } from './signin-page-env.mjs';

const INTERRUPTED = 'Sign-in was interrupted. Try again.';

test('the interrupted message is the exact contract text', () => {
  assert.equal(PAGE_MESSAGES.interrupted, INTERRUPTED);
});

test('the run flag is written at submit with the value 1 and holds nothing else during the run', async () => {
  const hold = deferred();
  const m = mountEnv({ answers: happyRoutes({ '/v1/auth/salt': () => hold.promise }) });
  fillForm(m, 'alice');
  const pending = submitHandler(m)(submitEvent());
  await until(() => m.calls.length === 1);
  assert.deepEqual([...m.storage.map.entries()], [[RUN_FLAG_KEY, '1']]);
  hold.resolve(response(200, saltAnswer().body));
  await pending;
});

test('the run flag is cleared after a success', async () => {
  const m = mountEnv();
  fillForm(m, 'alice');
  await submitHandler(m)(submitEvent());
  assert.equal(m.storage.map.has(RUN_FLAG_KEY), false);
});

test('the run flag is cleared after a failure', async () => {
  const m = mountEnv({ answers: happyRoutes({ '/v1/auth/login': async () => response(401) }) });
  fillForm(m, 'alice');
  await submitHandler(m)(submitEvent());
  assert.equal(m.storage.map.has(RUN_FLAG_KEY), false);
});

test('the run flag is cleared after a thrown error', async () => {
  const crypto = fakeCrypto([], { derive: async () => { throw new TypeError('x'); } });
  const m = mountEnv({ crypto });
  fillForm(m, 'alice');
  await submitHandler(m)(submitEvent());
  assert.equal(m.storage.map.has(RUN_FLAG_KEY), false);
});

test('a new load with the flag set shows the interrupted line as an alert and clears the flag', () => {
  const m = mountEnv({ storage: fakeStorage({ [RUN_FLAG_KEY]: '1' }) });
  const status = m.els['signin-status'];
  assert.equal(status.textContent, INTERRUPTED);
  assert.equal(status.getAttribute('role'), 'alert');
  assert.equal(status.classList.contains('is-error'), true);
  assert.equal(m.storage.map.has(RUN_FLAG_KEY), false);
});

test('without the flag no interrupted line is shown', () => {
  const m = mountEnv({ storage: fakeStorage() });
  assert.equal(m.els['signin-status'].writes.length, 0);
  assert.equal(m.els['signin-status'].classList.contains('is-error'), false);
});

for (const [name, storage] of [['a refusing storage', refusingStorage()], ['a missing storage', undefined]]) {
  test('with ' + name + ' the page loads, shows no interrupted line and a run works', async () => {
    const m = mountEnv({ storage });
    assert.equal(m.els['signin-submit'].disabled, false);
    assert.equal(m.els['signin-status'].writes.length, 0);
    fillForm(m, 'alice');
    await submitHandler(m)(submitEvent());
    assert.deepEqual(m.loc.replaced, ['breaker://handoff?code=' + CODE_TEXT]);
  });
}
