import test from 'node:test';
import assert from 'node:assert/strict';
import { createSiteRestore } from '../../main/resources/web/js/site-restore.js';

const WORDS = Object.freeze({
  restoring: 'Signing you back in.',
  offline: 'You are offline. Your saved sign-in is kept, and some pages may not load.',
  session_ended: 'Your session ended, so sign in again.',
});

// A restore on fakes. The session answers with the given result, or stays pending until the test resolves it, or
// throws. The timers are kept so a test fires the cap itself, and every status line and banner write is recorded.
function harness({ store = { available: () => true }, result = { ok: true, offline: false, info: {} }, pending = false, throws = false } = {}) {
  const said = [];
  const banners = [];
  const timers = [];
  let renders = 0;
  let finish = null;
  const session = {
    restore() {
      if (throws) throw new Error('session broke');
      if (pending) return new Promise((resolve) => { finish = resolve; });
      return Promise.resolve(result);
    },
  };
  const restore = createSiteRestore({
    session,
    store,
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

test('without a store the restore is skipped at once and writes nothing', async () => {
  const none = harness({ store: null });
  assert.equal(await none.restore.run(), 'skipped');
  assert.deepEqual(none.said, []);
  const closed = harness({ store: { available: () => false } });
  assert.equal(await closed.restore.run(), 'skipped');
  assert.deepEqual(closed.said, []);
});

test('a restored session clears the status line and shows no banner', async () => {
  const h = harness({ result: { ok: true, offline: false, info: {} } });
  assert.equal(await h.restore.run(), 'restored');
  assert.equal(h.said.at(-1), '');
  assert.deepEqual(h.banners, ['']);
});

test('an offline restore shows the offline banner', async () => {
  const h = harness({ result: { ok: true, offline: true, info: {} } });
  assert.equal(await h.restore.run(), 'restored');
  assert.deepEqual(h.banners, [WORDS.offline]);
});

test('an ended session shows the session ended sentence', async () => {
  const h = harness({ result: { ok: false, code: 'ended' } });
  assert.equal(await h.restore.run(), 'ended');
  assert.equal(h.said.at(-1), WORDS.session_ended);
  assert.deepEqual(h.banners, []);
});

test('a none answer and a wipe_failed answer show nothing', async () => {
  for (const code of ['none', 'wipe_failed']) {
    const h = harness({ result: { ok: false, code } });
    assert.equal(await h.restore.run(), 'none', code);
    assert.equal(h.said.at(-1), '', code);
    assert.deepEqual(h.banners, [], code);
  }
});

test('a restore past the cap resolves timeout, and a late restored session renders the page', async () => {
  const h = harness({ pending: true });
  const outcome = h.restore.run();
  assert.equal(h.timers.length, 1);
  assert.equal(h.timers[0].ms, 3000);
  h.timers[0].fn();
  assert.equal(await outcome, 'timeout');
  assert.equal(h.renders(), 0);
  h.finish({ ok: true, offline: false, info: {} });
  await settle();
  assert.equal(h.renders(), 1);
});

test('a session that throws resolves none and never rejects', async () => {
  const h = harness({ throws: true });
  assert.equal(await h.restore.run(), 'none');
});

test('a store whose availability check throws is skipped and never rejects', async () => {
  const h = harness({ store: { available: () => { throw new Error('blocked'); } } });
  assert.equal(await h.restore.run(), 'skipped');
});
