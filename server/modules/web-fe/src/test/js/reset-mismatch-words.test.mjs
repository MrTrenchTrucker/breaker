import test from 'node:test';
import assert from 'node:assert/strict';
import { createReset } from '../../main/resources/web/js/reset.js';

// A mismatch stops before any work: nothing is derived and nothing is sent. The sentence is the app's line.

const USERNAME = 'account-one';
const TYPED = 'typed sample text long enough';

function recordingDeps() {
  const log = [];
  const deps = {
    random: () => { log.push('random'); return new Uint8Array(16); },
    derive: async () => { log.push('derive'); return null; },
    completeReset: async () => { log.push('completeReset'); return { ok: false }; },
    bootstrap: async () => { log.push('bootstrap'); return null; },
    postKeys: async () => { log.push('postKeys'); return { ok: false }; },
  };
  return { deps, log };
}

test('control: a mismatch sends nothing and calls no step', async () => {
  const { deps, log } = recordingDeps();
  const result = await createReset(deps).run({
    username: USERNAME, newPassword: TYPED, confirmPassword: 'typed sample text long enougH', resetCode: 'reset sample code',
  });
  assert.equal(result.code, 'password_mismatch');
  assert.deepEqual(log, []);
});

test('a mismatch answers with the app sentence for two passwords that are not the same', async () => {
  const { deps } = recordingDeps();
  const result = await createReset(deps).run({
    username: USERNAME, newPassword: TYPED, confirmPassword: 'typed sample text long enougH', resetCode: 'reset sample code',
  });
  assert.equal(result.message, 'The two new passwords are not the same.');
});
