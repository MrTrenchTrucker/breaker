// A take spoken on the website, through the page itself: what the flow and the card hand over, what is sent and for
// which session, and what the Admin part is given. The fakes are in mic-save-fixtures.mjs.
import test from 'node:test';
import assert from 'node:assert/strict';
import { mountMic } from '../../main/resources/web/js/mic-view.js';
import { createMicFlow } from '../../main/resources/web/js/mic-flow.js';
import { START, drain, mountPage, notice, recordOf, repeatNow, words } from './mic-save-fixtures.mjs';

test('the flow gives the length of a take with its result', async () => {
  const flow = createMicFlow({
    capture: { start: async () => null, stop: () => new Int16Array(24001) },
    net: { upload: async () => ({ outcome: 'QUEUED', jobId: 'job' }), pollJob: async () => ({ outcome: 'DONE', result: { text: 'x' } }) },
    getToken: () => 'token', setTimeout: () => 1, clearTimeout: () => {},
  });
  await flow.start();
  flow.stop();
  await drain();
  assert.equal(flow.getDetail().durationMs, 1500);
});

test('the card hands over the length of the take and the time it ended, not the time its text came', async () => {
  const page = await mountPage();
  const handed = [];
  const root = globalThis.document.createElement('div');
  let at = 100;
  mountMic(root, {
    getToken: () => 'token', onResult: (text, detail) => handed.push([text, detail]), now: () => at,
    capture: { start: async () => null, stop: () => new Int16Array(8000), level: () => 0 },
    net: { upload: async () => ({ outcome: 'QUEUED', jobId: 'job' }), pollJob: async () => { at = 900; return { outcome: 'DONE', result: { text: 'x' } }; } },
    isSecureContext: true, setTimeout: () => 1, clearTimeout: () => {},
  });
  await root.children[0].click();
  await drain();
  at = 300;
  await root.children[0].click();
  await drain();
  assert.deepEqual(handed, [['x', { durationMs: 500, takenAt: 300 }]]);
  assert.equal(page.posts.length, 0);
});

test('a take leads to one POST /v1/sync for the signed-in session, with the record of that take', async () => {
  const page = await mountPage();
  await page.speak();
  assert.equal(page.posts.length, 1);
  assert.equal(page.posts[0].init.method, 'POST');
  assert.equal(page.posts[0].init.headers.Authorization, 'Bearer token 1');
  assert.equal(page.posts[0].body.key_version, 1);
  assert.deepEqual(recordOf(page.posts[0]), {
    v: 1, text: 'first words', source: 'server', model: 'server', duration_ms: 1500, created_at: new Date(START).toISOString(),
  });
});

test('a sign-out before the answer: no sentence, no words, and nothing is sent for the next person', async () => {
  for (const status of [204, 503]) {
    const page = await mountPage();
    await page.speak();
    await page.el['nav-signout'].fire('click');
    await page.signIn();
    await page.posts[0].answer(status);
    await repeatNow();
    assert.equal(page.posts.length, 1, 'a repeat after the sign-out');
    assert.equal(notice(page), '', String(status));
    assert.notEqual(words(page), 'first words');
  }
});

test('a sign-out during the wait for the repeat: nothing is sent with the token of the next session', async () => {
  const page = await mountPage();
  await page.speak();
  await page.posts[0].answer(503);
  await page.el['nav-signout'].fire('click');
  await page.signIn();
  await repeatNow();
  assert.deepEqual(page.posts.map((post) => post.init.headers.Authorization), ['Bearer token 1']);
  assert.equal(notice(page), '');
});

test('the Admin part is given the copy helper of the page', async () => {
  const page = await mountPage({ role: 'admin' });
  await page.navigate('#settings');
  assert.equal(page.admin.length, 1);
  assert.equal(await page.admin[0].copy('made-up value'), 'COPIED');
  assert.deepEqual(page.copied, ['made-up value']);
});
