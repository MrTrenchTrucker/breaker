// The restore's cap: when the wait runs out the restoring sentence leaves the status line, and a late answer also settles
// the banner and renders the page. The session is a fake that answers when the test says so, and the timer is kept so the
// test fires the cap itself.
import test from 'node:test';
import assert from 'node:assert/strict';
import { createSiteRestore } from '../../main/resources/web/js/site-restore.js';

const WORDS = Object.freeze({
  restoring: 'Signing you back in.',
  offline: 'You are offline. Your saved sign-in is kept, and some pages may not load.',
  session_ended: 'Your session ended, so sign in again.',
});

// A restore whose session stays pending until the test resolves it. Every status line and banner write is recorded.
function pendingHarness() {
  const said = [];
  const banners = [];
  const timers = [];
  let renders = 0;
  let finish = null;
  const session = { restore: () => new Promise((resolve) => { finish = resolve; }) };
  const restore = createSiteRestore({
    session,
    store: { available: () => true },
    say: (text) => said.push(text),
    showBanner: (text) => banners.push(text),
    render: () => { renders += 1; },
    words: WORDS,
    setTimeout: (fn, ms) => timers.push({ fn, ms }),
  });
  return { restore, said, banners, timers, renders: () => renders, finish: (value) => finish(value) };
}

// Lets the answer and every chained step run to the end.
function settle() {
  return new Promise((resolve) => setTimeout(resolve, 0));
}

test('the cap clears the restoring sentence from the status line', async () => {
  const h = pendingHarness();
  const outcome = h.restore.run();
  assert.equal(h.said.at(-1), WORDS.restoring, 'the restoring sentence did not show while the restore runs');
  h.timers[0].fn();
  assert.equal(await outcome, 'timeout');
  assert.equal(h.said.at(-1), '', 'the restoring sentence remains on the status line after the cap');
});

test('a late restore after the cap shows the offline banner and renders the page', async () => {
  const h = pendingHarness();
  const outcome = h.restore.run();
  h.timers[0].fn();
  assert.equal(await outcome, 'timeout');
  assert.equal(h.renders(), 0, 'the page rendered before the restore answered');
  h.finish({ ok: true, offline: true, info: {} });
  await settle();
  assert.deepEqual(h.banners, [WORDS.offline], 'the late offline restore did not show the offline banner');
  assert.equal(h.renders(), 1, 'the late restore did not render the page');
  assert.equal(h.said.at(-1), '', 'the status line is not empty after the late restore');
});
