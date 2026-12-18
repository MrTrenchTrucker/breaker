// Tests for the connect panel: its sentences, its address check, and its place on the download page.
import test from 'node:test';
import assert from 'node:assert/strict';
import { CONNECT_TEXTS, buildConnectPanel, connectAddress } from '../../main/resources/web/js/connect-panel.js';
import { mountDownload } from '../../main/resources/web/js/download-view.js';
import { MESSAGES, createDownloadNet } from '../../main/resources/web/js/download.js';
import { allText, fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';

globalThis.document = fakeDocument();

const ORIGIN = 'http://breaker.lan:8080';
const SHA = 'cd'.repeat(32);

function manifestBody() {
  return {
    version: '0.2.0',
    version_code: 3,
    apk_url: '/releases/0.2.0-3/breaker.apk',
    sha256: SHA,
    signature: 's',
    notes: 'Notes',
  };
}

test('the connect panel sentences are exactly the planned sentences', () => {
  assert.deepEqual({ ...CONNECT_TEXTS }, {
    heading: 'Connect your phone',
    install: 'Install the app',
    server: 'In the app, open Settings, then Server address, and enter:',
    sign_in: 'Then tap Sign in with the website. The app opens this site to finish.',
  }, 'connect-panel.js: CONNECT_TEXTS does not hold the planned sentences');
});

test('a valid origin gives the heading, install line, server line, address code and sign-in line in that order', () => {
  const panel = buildConnectPanel(ORIGIN);
  assert.deepEqual(
    panel.children.map((child) => child.tag),
    ['h2', 'h3', 'p', 'code', 'p'],
    'connect-panel.js: the panel children are not heading, install, server, address, sign-in',
  );
  assert.equal(panel.children[0].text, CONNECT_TEXTS.heading, 'connect-panel.js: the heading text is wrong');
  assert.equal(panel.children[1].text, CONNECT_TEXTS.install, 'connect-panel.js: the install text is wrong');
  assert.equal(panel.children[2].text, CONNECT_TEXTS.server, 'connect-panel.js: the server line is wrong');
  assert.equal(panel.children[3].text, ORIGIN, 'connect-panel.js: the address code text is not the origin');
  assert.equal(panel.children[3].className, 'connect-address', 'connect-panel.js: the address code has the wrong class');
  assert.equal(panel.children[4].text, CONNECT_TEXTS.sign_in, 'connect-panel.js: the sign-in line is wrong');
});

test('a refused origin gives a panel with the heading and install line only, and no address code', () => {
  for (const origin of ['javascript:alert(1)', 'http://a b', 'http://u@h', 'http://h/?x', '', null, 42]) {
    const panel = buildConnectPanel(origin);
    assert.deepEqual(
      panel.children.map((child) => child.tag),
      ['h2', 'h3'],
      `connect-panel.js: the panel for ${JSON.stringify(origin)} holds more than the heading and install line`,
    );
    assert.equal(
      walk(panel).filter((element) => element.tag === 'code').length,
      0,
      `connect-panel.js: an address code is shown for ${JSON.stringify(origin)}`,
    );
  }
});

test('a markup string in the origin is refused and never becomes an element', () => {
  const allowed = ['div', 'h2', 'h3'];
  for (const hostile of ['http://a<b>c.example', 'http://x/"y', 'http://x/<img/src=x>', 'http://h/a\\b']) {
    assert.equal(connectAddress(hostile), '', `connect-panel.js: connectAddress accepted ${JSON.stringify(hostile)}`);
    const panel = buildConnectPanel(hostile);
    for (const element of walk(panel)) {
      assert.ok(
        allowed.includes(element.tag),
        `connect-panel.js: an unplanned ${element.tag} element is in the panel for ${JSON.stringify(hostile)}`,
      );
    }
  }
});

test('an address with an angle bracket, quote or control character is refused by connectAddress', () => {
  const refused = [
    'http://a<b>c.example',
    'http://a>b.example',
    'http://x/"y',
    "http://x/'y",
    'http://x/`y',
    'http://h/a\\b',
    'http://x/\ty',
    'http://x/\ny',
    'http://x/\u0001y',
    'http://x/\u007fy',
  ];
  for (const origin of refused) {
    assert.equal(connectAddress(origin), '', `connect-panel.js: connectAddress accepted ${JSON.stringify(origin)}`);
  }
});

// Each refused character has a test of its own, so taking a character out of the class turns only its case red.
const SINGLE_CHARACTER_CASES = [
  ['a number sign', 'http://a#b.example'],
  ['a less-than sign', 'http://a<b.example'],
  ['an at sign', 'http://u@h.example'],
  ['a question mark', 'http://a?b.example'],
  ['a space', 'http://a b.example'],
  ['a C1 control character at the lower end', 'http://x/\u0080y'],
  ['a C1 control character in the middle', 'http://x/\u0085y'],
  ['a C1 control character at the upper end', 'http://x/\u009fy'],
];

for (const [label, origin] of SINGLE_CHARACTER_CASES) {
  test(`an address with ${label} is refused by connectAddress: ${JSON.stringify(origin)}`, () => {
    assert.equal(connectAddress(origin), '', `connect-panel.js: connectAddress accepted ${JSON.stringify(origin)}`);
  });
}

test('a good http or https address is returned by connectAddress unchanged', () => {
  for (const origin of [ORIGIN, 'http://example.test:8080', 'https://example.test/path-1']) {
    assert.equal(connectAddress(origin), origin, `connect-panel.js: connectAddress changed ${JSON.stringify(origin)}`);
  }
});

test('the download page shows the not-published sentence and the connect address on a 404', async () => {
  const fetchFn = async () => ({ status: 404, json: async () => null });
  const root = fakeElement('section');
  const view = mountDownload(root, { net: createDownloadNet({ baseUrl: '', fetchFn }), origin: ORIGIN });
  await view.load();
  assert.equal(view.message.text, MESSAGES.none, 'download-view.js: the not-published sentence is not in the message on a 404');
  assert.ok(
    walk(root).some((element) => element.tag === 'code' && element.text === ORIGIN),
    'connect-panel.js: the address code is missing from the download page on a 404',
  );
});

test('the download page shows the Get the App link and the connect address on a 200 manifest', async () => {
  const fetchFn = async () => ({ status: 200, json: async () => manifestBody() });
  const root = fakeElement('section');
  const view = mountDownload(root, { net: createDownloadNet({ baseUrl: '', fetchFn }), origin: ORIGIN });
  await view.load();
  assert.match(allText(root), /Breaker 0\.2\.0/, 'download-view.js: the version heading is missing for a 200 manifest');
  const links = walk(root).filter((element) => element.tag === 'a');
  assert.equal(links.length, 1, 'download-view.js: the link count for a 200 manifest is not 1');
  assert.equal(links[0].text, 'Get the App', 'download-view.js: the link text for a 200 manifest is wrong');
  assert.ok(
    walk(root).some((element) => element.tag === 'code' && element.text === ORIGIN),
    'connect-panel.js: the address code is missing from the download page on a 200 manifest',
  );
});
