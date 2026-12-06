import test from 'node:test';
import assert from 'node:assert/strict';
import { mountDownload } from '../../main/resources/web/js/download-view.js';
import { MESSAGES } from '../../main/resources/web/js/download.js';
import { allText, fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';
import { deferred } from './signin-fixtures.mjs';

globalThis.document = fakeDocument();

const ORIGIN = 'http://breaker.lan:8080';
const SHA = 'cd'.repeat(32);
const HOSTILE = '<img src=x onerror=alert(1)>';

function netAnswering(answer) {
  return { latest: async () => answer };
}

function release(body = {}) {
  return {
    status: 200,
    body: { version: '0.2.0', version_code: 3, apk_url: '/releases/0.2.0-3/breaker.apk', sha256: SHA, signature: 's', notes: 'Notes', ...body },
  };
}

test('a release shows its version, notes, SHA-256 and one same-site download link', async () => {
  const root = fakeElement('section');
  const view = mountDownload(root, { net: netAnswering(release()), origin: ORIGIN });
  await view.load();
  const text = allText(root);
  assert.match(text, /Breaker 0\.2\.0/);
  assert.match(text, /Notes/);
  assert.match(text, new RegExp(SHA));
  assert.match(text, new RegExp(MESSAGES.check));
  const links = walk(root).filter((element) => element.tag === 'a');
  assert.equal(links.length, 1);
  assert.equal(links[0].getAttribute('href'), '/releases/0.2.0-3/breaker.apk');
  assert.equal(links[0].getAttribute('download'), '');
  assert.equal(view.message.text, '');
});

test('hostile manifest text is written as literal text', async () => {
  const root = fakeElement('section');
  const view = mountDownload(root, { net: netAnswering(release({ version: HOSTILE, notes: HOSTILE })), origin: ORIGIN });
  await view.load();
  assert.ok(allText(root).includes(HOSTILE));
});

test('a refused apk_url shows the release and the no-link sentence, with no link', async () => {
  const root = fakeElement('section');
  const view = mountDownload(root, { net: netAnswering(release({ apk_url: 'javascript:alert(1)' })), origin: ORIGIN });
  await view.load();
  assert.equal(walk(root).filter((element) => element.tag === 'a').length, 0);
  assert.match(allText(root), new RegExp(MESSAGES.no_link));
});

test('no release yet shows the none sentence only', async () => {
  const root = fakeElement('section');
  const view = mountDownload(root, { net: netAnswering({ status: 404, body: null }), origin: ORIGIN });
  await view.load();
  assert.equal(view.message.text, MESSAGES.none);
  assert.equal(view.details.children.length, 0);
});

test('a failed or rejected call shows the failed sentence', async () => {
  for (const net of [netAnswering({ status: 503, body: null }), { latest: async () => { throw new Error('x'); } }]) {
    const root = fakeElement('section');
    const view = mountDownload(root, { net, origin: ORIGIN });
    await view.load();
    assert.equal(view.message.text, MESSAGES.failed);
  }
});

test('the loading sentence shows while the call runs, and a later load wins over an earlier one', async () => {
  const slow = deferred();
  let calls = 0;
  const net = { latest: async () => { calls += 1; if (calls === 1) { await slow.promise; return { status: 404, body: null }; } return release(); } };
  const root = fakeElement('section');
  const view = mountDownload(root, { net, origin: ORIGIN });
  const first = view.load();
  assert.equal(view.message.text, MESSAGES.loading);
  await view.load();
  slow.resolve();
  await first;
  assert.match(allText(root), /Breaker 0\.2\.0/);
  assert.notEqual(view.message.text, MESSAGES.none);
});

test('a second load replaces the details rather than adding to them', async () => {
  const root = fakeElement('section');
  const view = mountDownload(root, { net: netAnswering(release()), origin: ORIGIN });
  await view.load();
  const count = view.details.children.length;
  await view.load();
  assert.equal(view.details.children.length, count);
});
