// The website's About draws the shared About layout: the parts in their order, the card with the live rows, the four
// buttons and the licenses behind the last one. The page is given its sections and its answers by this file.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { mountAboutPage } from '../../main/resources/web/js/about-page.js';
import { fakeDocument, fakeElement, walk, allText } from './site-dom-fixtures.mjs';
import { pageSheets } from './page-sheets.mjs';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');
const REPO = 'https://github.com/MrTrenchTrucker/breaker';
const OUTSIDE = { target: '_blank', rel: 'noopener noreferrer' };
const SECTIONS = [
  { id: 'what', title: null, paragraphs: ['Built by MrTrenchTrucker, on the road.'] },
  { id: 'privacy', title: 'Privacy', paragraphs: ['Sealed with your key.'] },
  { id: 'credits', title: 'Credits', paragraphs: ['Speech to text by others.'] },
  { id: 'convoy', title: null, paragraphs: ['A convoy.'] },
];
const LICENSES = [
  ['Breaker: Apache License 2.0', 'LICENSE'],
  ['Parakeet TDT 0.6B v3 by NVIDIA: CC BY 4.0', 'licenses/parakeet-tdt-0.6b-v3.NOTICE.txt'],
  ['Notices for the parts Breaker uses', 'NOTICE'],
  ['Apache Commons Codec', 'licenses/commons-codec.NOTICE.txt'],
  ['Apache Commons Compress', 'licenses/commons-compress.NOTICE.txt'],
  ['Apache Commons IO', 'licenses/commons-io.NOTICE.txt'],
  ['Apache Commons Lang', 'licenses/commons-lang.NOTICE.txt'],
  ['Bouncy Castle', 'licenses/bouncycastle.LICENSE.md'],
  ['JSON for Modern C++: MIT License', 'tools/sherpa-asr/licenses/nlohmann-json.LICENSE.txt'],
  ['kaldi-decoder: Apache License 2.0', 'tools/sherpa-asr/licenses/kaldi-decoder.LICENSE.txt'],
  ['kaldi-native-fbank: Apache License 2.0', 'tools/sherpa-asr/licenses/kaldi-native-fbank.LICENSE.txt'],
  ['kaldifst: Apache License 2.0', 'tools/sherpa-asr/licenses/kaldifst.LICENSE.txt'],
  ['KISS FFT: BSD 3-Clause License', 'tools/sherpa-asr/licenses/kissfft.LICENSE.txt'],
  ['noble-ciphers (website): MIT License', 'shared/modules/web-libs/noble-ciphers/LICENSE'],
  ['noble-curves (website): MIT License', 'shared/modules/web-libs/noble-curves/LICENSE'],
  ['noble-hashes (website): MIT License', 'shared/modules/web-libs/noble-hashes/LICENSE'],
  ['ONNX Runtime: MIT License', 'tools/sherpa-asr/licenses/onnxruntime.LICENSE.txt'],
  ['OpenFst: Apache License 2.0', 'tools/sherpa-asr/licenses/openfst.LICENSE.txt'],
  ['sherpa-onnx: Apache License 2.0', 'tools/sherpa-asr/licenses/sherpa-onnx.LICENSE.txt'],
  ['simple-sentencepiece: Apache License 2.0', 'tools/sherpa-asr/licenses/simple-sentencepiece.LICENSE.txt'],
  ['SLF4J API', 'licenses/slf4j-api.LICENSE.txt'],
  ['SQLite JDBC driver', 'licenses/sqlite-jdbc.LICENSE.txt'],
  ['SQLite JDBC driver: Zentus license', 'licenses/sqlite-jdbc.LICENSE.zentus.txt'],
  ['ONNX Runtime: third-party notices', 'tools/sherpa-asr/licenses/onnxruntime.ThirdPartyNotices.txt'],
];
const RELEASE = { kind: 'release', version: '1.0.0', notes: '', sha256: '', link: null };
const [CONNECTED, NOT_CONNECTED, CHECKING] = [['connected', 'Connected'], ['not-connected', 'Not connected'], ['checking', 'Checking the connection...']];
const flush = async () => { for (let i = 0; i < 8; i += 1) await new Promise((resolve) => setImmediate(resolve)); };

// A function that keeps its calls open: each call waits until the test answers it.
function asked() {
  const calls = [];
  const fn = (...args) => new Promise((resolve, reject) => { calls.push({ args, resolve, reject }); });
  return { calls, fn };
}
async function open(over = {}) {
  const root = fakeElement('div', 'about-root');
  const page = mountAboutPage({
    root, document: Object.assign(fakeDocument(), { documentElement: { clientHeight: 740 } }), host: 'page.test', load: async () => SECTIONS,
    loadNotice: async (file) => `text of ${file}`, loadRelease: async () => RELEASE, ...over,
  });
  await page.ready;
  await flush();
  return { root, page };
}
const byClass = (root, name) => walk(root).filter((element) => element.className.split(' ').includes(name));
const button = (root, words) => walk(root).find((element) => element.tag === 'button' && element.text === words);
const press = async (root, words) => { const done = button(root, words).fire('click'); await flush(); return done; };
const chip = (root) => { const [one] = byClass(root, 'about-chip'); return [one.attributes['data-state'], one.text]; };
const update = (root) => walk(root).find((element) => element.attributes['aria-live'] === 'polite');
const below = (root, words) => { const [panel] = byClass(root, 'about-licences'); return panel.children[panel.children.indexOf(button(root, words)) + 1]; };
const texts = (root) => byClass(root, 'about-notice').map((element) => element.text);

test('the parts stand in the order of the layout, with the four buttons, the closed panel and the convoy', async () => {
  const { root } = await open();
  assert.deepEqual(root.children.map((one) => [one.tag, one.className, one.text]), [
    ['h1', 'about-title', 'About'], ['p', 'about-line', 'Built by '],
    ['h2', 'about-heading', 'Privacy'], ['p', 'about-muted', 'Sealed with your key.'], ['section', 'about-card', ''],
    ['h2', 'about-heading', 'Credits'], ['p', 'about-muted', 'Speech to text by others.'],
    ['a', 'button button-outline', 'Source code on GitHub'], ['a', 'button button-outline', 'Report a problem'],
    ['a', 'button button-outline', 'Share and star on GitHub'], ['button', 'button button-outline', 'Open source licenses'],
    ['div', 'about-licences', ''], ['p', 'about-line', 'A convoy.'],
  ]);
  assert.deepEqual(root.children.filter((one) => one.tag === 'a').map((one) => one.attributes), [REPO, `${REPO}/issues`, REPO].map((href) => ({ href, ...OUTSIDE })));
  assert.equal(root.children[11].hidden, true, 'the panel is open before a press');
});

test('the name in the first sentence is a link, and a sentence without the name is plain text', async () => {
  const [, line] = (await open()).root.children;
  assert.deepEqual(line.children.map((one) => [one.tag, one.className, one.text]), [['a', 'about-link', 'MrTrenchTrucker'], ['span', '', ', on the road.']]);
  assert.deepEqual(line.children[0].attributes, { href: REPO, ...OUTSIDE });
  const plain = (await open({ load: async () => [{ id: 'what', title: null, paragraphs: ['No name.'] }] })).root.children[1];
  assert.deepEqual([plain.text, plain.children.length], ['No name.', 0]);
});

test('the card holds its rows in order, and the version only when there is one', async () => {
  const cardOf = async (over) => byClass((await open(over)).root, 'about-card')[0].children.map((one) => [one.tag, one.text, one.hidden]);
  const rest = [['p', '', false], ['button', 'Check for updates', false], ['p', '', false]];
  assert.deepEqual(await cardOf({}), [['h2', 'Your setup', false], ...rest]);
  assert.deepEqual(await cardOf({ loadVersion: async () => '1.0.0' }), [['h2', 'Your setup', false], ['p', 'Server version: 1.0.0', false], ...rest]);
  assert.deepEqual(await cardOf({ loadVersion: async () => null }), [['h2', 'Your setup', false], ...rest]);
  const [row] = byClass((await open()).root, 'about-row');
  assert.deepEqual(row.children.map((one) => [one.tag, one.text]), [['span', 'Server address: page.test'], ['span', 'Connected']]);
  // The address leaves the chip its place: half of the row on a phone, and only what the chip needs on a wide page.
  const widths = [...read('css/about-look.css').matchAll(/(?:@media ([^{]+) \{\s*)?\.about-row > \.about-muted \{ max-width: ([^;]+); \}/g)].map((one) => one.slice(1));
  assert.deepEqual(widths, [[undefined, '50%'], ['(min-width: 600px)', 'calc(100% - 8.5rem)']]);
});

test('the chip says what the server answered: checking first, then connected or not connected', async () => {
  for (const [answer, shown] of [[RELEASE, CONNECTED], [{ kind: 'none' }, CONNECTED], [{ kind: 'failed' }, NOT_CONNECTED]]) {
    const server = asked();
    const { root } = await open({ loadRelease: server.fn });
    assert.deepEqual(chip(root), CHECKING);
    server.calls[0].resolve(answer);
    await flush();
    assert.deepEqual(chip(root), shown, answer.kind);
    assert.equal(server.calls.length, 1, 'the page asks more than once at the mount');
  }
});

test('an answer that comes after dispose changes nothing', async () => {
  const server = asked();
  const { root, page } = await open({ loadRelease: server.fn });
  const [one] = byClass(root, 'about-chip');
  const line = update(root);
  const pressed = button(root, 'Check for updates').fire('click');
  page.dispose();
  for (const call of server.calls) call.resolve(RELEASE);
  await pressed;
  await flush();
  assert.deepEqual([one.text, one.attributes['data-state'], line.children.length, root.children.length], ['Checking the connection...', 'checking', 0, 0]);
});

test('the chip follows every check: failed at the opening, then a check that works, and back', async () => {
  const server = asked();
  const { root } = await open({ loadRelease: server.fn });
  server.calls[0].resolve({ kind: 'failed' });
  await flush();
  assert.deepEqual(chip(root), NOT_CONNECTED);
  for (const [answer, shown] of [[RELEASE, CONNECTED], [{ kind: 'failed' }, NOT_CONNECTED], [{ kind: 'none' }, CONNECTED]]) {
    await Promise.all([press(root, 'Check for updates'), flush().then(() => server.calls.at(-1).resolve(answer))]);
    assert.deepEqual(chip(root), shown, answer.kind);
  }
});

test('the answer to the opening is not drawn over the answer of a later check', async () => {
  const server = asked();
  const { root } = await open({ loadRelease: server.fn });
  const pressed = button(root, 'Check for updates').fire('click');
  server.calls[1].resolve(RELEASE);
  await pressed;
  server.calls[0].resolve({ kind: 'failed' });
  await flush();
  assert.deepEqual(chip(root), CONNECTED);
});

test('a check says what it found, and a press while it runs asks nothing', async () => {
  for (const [answer, words] of [
    [RELEASE, 'The newest app is 1.0.0. \nGet the App'],
    [{ kind: 'none' }, 'The app is not published on this server yet. Ask the server\'s owner.'],
    [{ kind: 'failed' }, 'The release information could not be read, so try again later.'],
  ]) {
    const server = asked();
    const { root } = await open({ loadRelease: server.fn });
    const presses = [button(root, 'Check for updates').fire('click'), button(root, 'Check for updates').fire('click')];
    assert.equal(update(root).text, 'Checking for the latest app release.');
    assert.equal(server.calls.length, 2, 'one call at the mount and one for the two presses');
    server.calls[1].resolve(answer);
    await Promise.all(presses);
    assert.equal(allText(update(root)), words);
    assert.deepEqual(update(root).children.map((one) => [one.tag, one.className, one.attributes]), answer === RELEASE ? [['a', 'about-link', { href: '#download' }]] : []);
    const again = button(root, 'Check for updates').fire('click');
    assert.equal(server.calls.length, 3, 'the next press asks again');
    server.calls[2].resolve(answer);
    await again;
  }
});

test('the licenses button opens and closes the panel and keeps its words', async () => {
  const { root } = await open();
  const one = button(root, 'Open source licenses');
  const [panel] = byClass(root, 'about-licences');
  assert.deepEqual([one.type, one.attributes, panel.id], ['button', { 'aria-expanded': 'false', 'aria-controls': 'about-licenses' }, 'about-licenses']);
  for (const isOpen of [true, false]) {
    await press(root, 'Open source licenses');
    assert.deepEqual([panel.hidden, one.attributes['aria-expanded'], one.text], [!isOpen, String(isOpen), 'Open source licenses']);
  }
});

test('a row for each license, and each press reads the file of its row, once, and shows it right under the row', async () => {
  const files = [];
  const { root } = await open({ loadNotice: async (file) => { files.push(file); return `text of ${file}`; } });
  assert.deepEqual(byClass(root, 'about-licence-row').map((one) => [one.tag, one.type, one.text, one.attributes]), LICENSES.map(([title]) => ['button', 'button', title, { 'aria-expanded': 'false' }]));
  assert.deepEqual([files, texts(root)], [[], []], 'a license is on the page before a press');
  for (const [title, file] of LICENSES) {
    await press(root, title);
    assert.deepEqual([below(root, title).tag, below(root, title).text], ['pre', `text of ${file}`]);
    assert.deepEqual(texts(root), [`text of ${file}`], 'one text is open at a time');
    assert.deepEqual(byClass(root, 'about-licence-row').filter((one) => one.attributes['aria-expanded'] === 'true').map((one) => one.text), [title]);
  }
  const [last] = LICENSES.at(-1);
  await press(root, last);
  assert.deepEqual([texts(root), button(root, last).attributes['aria-expanded']], [[], 'false']);
  await press(root, last);
  assert.deepEqual([texts(root).length, files], [1, LICENSES.map(([, file]) => file)], 'a file is read a second time');
  assert.deepEqual(byClass(root, 'about-licence-row').map((one) => one.text), LICENSES.map(([title]) => title), 'the rows changed places');
});

test('a license that cannot be read says so under its row, and the next press reads it again', async () => {
  let good = false;
  const { root } = await open({ loadNotice: async () => { if (!good) throw new Error('gone'); return 'words'; } });
  for (let i = 0; i < 2; i += 1) {
    await press(root, 'Bouncy Castle');
    assert.deepEqual([below(root, 'Bouncy Castle').className, below(root, 'Bouncy Castle').text], ['about-muted', 'This license could not be read.']);
    assert.equal(byClass(root, 'about-licences')[0].children.length, LICENSES.length + 1, 'the line stands twice');
    assert.equal(button(root, 'Bouncy Castle').attributes['aria-expanded'], 'false');
  }
  good = true;
  await press(root, 'Bouncy Castle');
  assert.deepEqual([texts(root), byClass(root, 'about-licences')[0].children.length], [['words'], LICENSES.length + 1]);
});

test('two presses on a row while its file is read ask once, and the row pressed last is the one that opens', async () => {
  const notices = asked();
  const { root } = await open({ loadNotice: notices.fn });
  const presses = ['SLF4J API', 'SLF4J API', 'Bouncy Castle'].map((title) => button(root, title).fire('click'));
  assert.deepEqual(notices.calls.map((call) => call.args), [['licenses/slf4j-api.LICENSE.txt'], ['licenses/bouncycastle.LICENSE.md']]);
  notices.calls[1].resolve('second');
  notices.calls[0].resolve('first');
  await Promise.all(presses);
  assert.deepEqual([texts(root), below(root, 'Bouncy Castle').text], [['second'], 'second']);
});

test('a second press on a row whose file is still read makes it the last one again', async () => {
  const notices = asked();
  const { root } = await open({ loadNotice: notices.fn });
  const row = button(root, 'SLF4J API');
  const asks = [];
  // The quick text above holds the slow row in sight. The row is pushed out when that text closes, and is brought back.
  row.getBoundingClientRect = () => (texts(root)[0] === 'quick' ? { top: 100, bottom: 148 } : { top: -270, bottom: -222 });
  row.scrollIntoView = () => { asks.push(texts(root)); };
  const slow = row.fire('click');
  const quick = button(root, 'Bouncy Castle').fire('click');
  notices.calls[1].resolve('quick');
  await quick;
  assert.deepEqual(texts(root), ['quick']);
  await press(root, 'SLF4J API');
  notices.calls[0].resolve('slow');
  await slow;
  assert.deepEqual([texts(root), below(root, 'SLF4J API').text, notices.calls.length, asks], [['slow'], 'slow', 2, [[], ['slow']]]);
});

test('a kept text that is opened while another file is read stays open', async () => {
  const notices = asked();
  const { root } = await open({ loadNotice: notices.fn });
  const first = button(root, 'Bouncy Castle').fire('click');
  notices.calls[0].resolve('kept');
  await first;
  const slow = button(root, 'SLF4J API').fire('click');
  await press(root, 'Bouncy Castle');
  notices.calls[1].resolve('late');
  await slow;
  assert.deepEqual([texts(root), below(root, 'Bouncy Castle').text], [['kept'], 'kept']);
});

test('a text is put in and taken out alone: no row leaves the page, and the pressed row stays on the screen', async () => {
  // Where a row stands when its text comes, in a window 740 high; the text pushes it out. A row the reader has scrolled away stays away.
  for (const [top, stays] of [[100, true], [-47, true], [739, true], [-48, false], [740, false]]) {
    let now = 100;
    const { root } = await open({ loadNotice: async (file) => { now = top; return `text of ${file}`; } });
    const [panel] = byClass(root, 'about-licences');
    const [taken, asks] = [[], []];
    const { removeChild } = panel;
    panel.removeChild = (one) => { taken.push(one.text); return removeChild(one); };
    for (const row of byClass(root, 'about-licence-row')) {
      row.getBoundingClientRect = () => (texts(root).length === 0 ? { top: now, bottom: now + 48 } : { top: -435, bottom: -387 });
      row.scrollIntoView = (options) => { asks.push([row.text, options, texts(root)]); };
    }
    await press(root, 'Breaker: Apache License 2.0');
    await press(root, 'Notices for the parts Breaker uses');
    assert.deepEqual(taken, ['text of LICENSE']);
    assert.deepEqual(asks, [['Breaker: Apache License 2.0', 'text of LICENSE'], ['Notices for the parts Breaker uses', 'text of NOTICE']]
      .flatMap(([row, text]) => [[row, { block: 'nearest' }, []], ...(stays ? [[row, { block: 'nearest' }, [text]]] : [])]), `top ${top}`);
  }
});

test('markup in a title, a paragraph, the host, the version, a release and a license stays text', async () => {
  const bad = '<b>x</b>';
  const { root } = await open({
    host: bad, load: async () => SECTIONS.map((one) => ({ ...one, title: bad, paragraphs: [bad] })),
    loadVersion: async () => bad, loadNotice: async () => bad, loadRelease: async () => ({ kind: 'release', version: bad }),
  });
  await press(root, 'Check for updates');
  await press(root, 'Bouncy Castle');
  assert.equal(allText(root).split(bad).length - 1, 12, 'four titles, four paragraphs, the host, the version, the release, the license');
  assert.deepEqual(walk(root).filter((one) => one.tag === 'b'), []);
});

// What the sheets of the page, in their order, set for a class: the values of the named properties.
function look(readFile, name, properties) {
  const out = {};
  for (const path of pageSheets(readFile).filter((one) => one !== 'css/tokens.css')) {
    for (const [, selector, body] of readFile(path).replace(/\/\*[\s\S]*?\*\//g, '').matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
      if (selector.trim() !== name) continue;
      for (const [, property, value] of body.matchAll(/([a-z-]+):\s*([^;]+);/g)) out[property] = value;
    }
  }
  return properties.map((property) => out[property]);
}

test('a license row is written as in the list, not in capitals, is high enough for a finger, and a long name wraps, as the text does', () => {
  const row = ['text-transform', 'overflow-wrap', 'white-space', 'min-height', 'letter-spacing'];
  assert.deepEqual(look(read, '.about-licence-row', row), ['none', 'anywhere', 'normal', 'var(--touch-target-min)', 'normal']);
  assert.deepEqual(look(read, '.about-notice', ['white-space', 'overflow-wrap']), ['pre-wrap', 'anywhere']);
  const without = (path) => (path === 'css/about-look.css' ? read(path).replace(/\.about-licence-row \{[^}]*\}/, '') : read(path));
  assert.deepEqual(look(without, '.about-licence-row', row), row.map(() => undefined), 'the check does not see that the rule is gone');
});
