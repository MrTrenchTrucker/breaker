import test from 'node:test';
import assert from 'node:assert/strict';
import { mountDownload } from '../../main/resources/web/js/download-view.js';
import { fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';

// The Get the app page: the download link is the primary button of the page. The release answer has the shape that
// download-view.test.mjs uses.

globalThis.document = fakeDocument();

const ORIGIN = 'http://breaker.lan:8080';
const SHA = 'cd'.repeat(32);

const net = {
  latest: async () => ({
    status: 200,
    body: { version: '0.2.0', version_code: 3, apk_url: '/releases/0.2.0-3/breaker.apk', sha256: SHA, signature: 's', notes: '' },
  }),
};

test('get the app: the download link is a primary button', async () => {
  const root = fakeElement('section');
  const view = mountDownload(root, { net, origin: ORIGIN });
  await view.load();
  const links = walk(root).filter((element) => element.tag === 'a' && element.text === 'Get the App');
  assert.equal(links.length, 1, 'one download link is drawn');
  assert.equal(links[0].className, 'button button-primary');
});
