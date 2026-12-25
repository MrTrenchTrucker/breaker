// The live rows of the page About: where they stand, the license texts behind their button, and the server's version,
// which only an admin is shown. The server here is a fake that answers with the shipped texts.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { mountAboutPage } from '../../main/resources/web/js/info-mounts.js';
import { mountAboutPage as mountPageOnly } from '../../main/resources/web/js/about-page.js';
import { fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');
const ABOUT = 'js/info-pages/about.txt';
const NOTICE = 'js/info-pages/notices/NOTICE.txt';
const NOTICE_ROW = 'Notices for the parts Breaker uses';
const LATEST = '/v1/updates/latest.json';
const HEALTH = '/v1/admin/health';
const NOTICE_FAILED = 'This license could not be read.';
const FAILED = 'This page could not be loaded. Reload the website to try again.';
const TOKEN = 'made-up-session-token';

const answer = (text, status = 200) => ({ ok: status >= 200 && status < 300, status, text: async () => text, json: async () => JSON.parse(text) });
const good = () => answer(JSON.stringify({ status: 'ok', git_tag: '1.0.0' }));
const flush = async () => { for (let i = 0; i < 8; i += 1) await new Promise((resolve) => setImmediate(resolve)); };

// A server of the four addresses; `over` replaces the answer of one of them.
function server(over = {}) {
  const calls = [];
  const routes = { [ABOUT]: () => answer(read(ABOUT)), [NOTICE]: () => answer(read(NOTICE)), [HEALTH]: good, [LATEST]: () => answer('', 404), ...over };
  const fetchFn = async (url, init) => { calls.push({ url, init }); return routes[url](); };
  return { calls, fetchFn, asked: (url) => calls.filter((call) => call.url === url).length };
}
async function opened(served, options = {}, root = fakeElement('div', 'about-root')) {
  const document = fakeDocument();
  const page = mountAboutPage({ root, document, fetchFn: served.fetchFn, host: 'page.test', origin: 'https://page.test', getToken: () => TOKEN, ...options });
  await page.ready;
  await flush();
  return { root, page };
}
const lines = (root) => walk(root).slice(1).map((element) => [element.tag, element.text]);
const cardOf = (root) => root.children.find((element) => element.className === 'about-card');
const texts = (root) => cardOf(root).children.map((element) => element.text || element.children.map((one) => one.text).join(' '));
const panelOf = (root) => root.children.find((element) => element.className === 'about-licences');
const buttonOf = (root) => panelOf(root).children.find((element) => element.text === NOTICE_ROW);
const press = async (root) => { await buttonOf(root).fire('click'); await flush(); };
const after = (root) => panelOf(root).children[panelOf(root).children.indexOf(buttonOf(root)) + 1];
const notices = (root) => walk(root).filter((element) => element.tag === 'pre');

test('about: the live rows stand after the line on privacy, and a paragraph added to the credits shows up', async () => {
  const added = read(ABOUT).replace('\n## convoy\n', '\nIts second words.\n\n## convoy\n');
  assert.notEqual(added, read(ABOUT), 'the text did not take the paragraph');
  const { root } = await opened(server({ [ABOUT]: () => answer(added) }));
  const at = root.children.findIndex((element) => element.text === 'Your History on the server is sealed with your own key. The server cannot read it.');
  assert.equal(root.children[at + 1], cardOf(root));
  assert.deepEqual(texts(root), ['Your setup', 'Server address: page.test Connected', 'Check for updates', '']);
  assert.deepEqual(root.children.slice(at + 2, at + 5).map((element) => [element.tag, element.text.slice(0, 24), element.className]),
    [['h2', 'Credits', 'about-heading'], ['p', 'Speech to text: Parakeet', 'about-muted'], ['p', 'Its second words.', 'about-muted']]);
});

test('about: a section that no part of the layout names is not drawn', async () => {
  const added = read(ABOUT) + '\n## more\ntitle: One more\nplatforms: web\npicture:\nalt:\n\nIts first words.\n';
  assert.deepEqual(lines((await opened(server({ [ABOUT]: () => answer(added) }))).root), lines((await opened(server())).root));
});

test('about: the notice is read at the first press only, shown as text, closed and opened again', async () => {
  const hostile = 'line one\n<img src=x onerror=alert(1)>\n';
  const served = server({ [NOTICE]: () => answer(hostile) });
  const { root } = await opened(served);
  const closed = lines(root);
  assert.equal(served.asked(NOTICE), 0, 'the notice is read before a press');
  await press(root);
  assert.equal(served.asked(NOTICE), 1);
  assert.deepEqual([after(root).tag, after(root).className, after(root).text], ['pre', 'about-notice', hostile]);
  assert.equal(after(root).children.length, 0, 'the notice became elements');
  assert.deepEqual([buttonOf(root).text, buttonOf(root).attributes['aria-expanded']], [NOTICE_ROW, 'true']);
  await press(root);
  assert.deepEqual(lines(root), closed);
  await press(root);
  assert.equal(after(root).tag, 'pre');
  assert.equal(served.asked(NOTICE), 1, 'the notice is read a second time');
});

test('about: the shipped notice is what its row shows', async () => {
  const { root } = await opened(server());
  await press(root);
  assert.equal(after(root).text, readFileSync(new URL(NOTICE, WEB), 'utf8'));
  assert.ok(after(root).text.length > 500);
});

test('about: two presses while the notice is read show it once', async () => {
  let give;
  const served = server({ [NOTICE]: () => new Promise((resolve) => { give = resolve; }) });
  const { root } = await opened(served);
  const first = buttonOf(root).fire('click');
  const second = buttonOf(root).fire('click');
  await flush();
  give(answer('words'));
  await Promise.all([first, second]);
  assert.equal(served.asked(NOTICE), 1);
  assert.equal(notices(root).length, 1);
});

test('about: a notice that cannot be read shows its line, and the next press tries again', async () => {
  let status = 404;
  const served = server({ [NOTICE]: () => answer('words', status) });
  const { root } = await opened(served);
  const closed = lines(root);
  await press(root);
  assert.equal(after(root).text, NOTICE_FAILED);
  assert.deepEqual([buttonOf(root).text, buttonOf(root).attributes['aria-expanded']], [NOTICE_ROW, 'false']);
  await press(root);
  assert.equal(walk(root).filter((element) => element.text === NOTICE_FAILED).length, 1, 'the line stands twice');
  status = 200;
  await press(root);
  assert.equal(served.asked(NOTICE), 3);
  assert.equal(after(root).text, 'words');
  assert.equal(lines(root).length, closed.length + 1, 'the failure line is left over');
});

test('about: a text that cannot be read shows one line and no half page', async () => {
  const { root } = await opened(server({ [ABOUT]: () => answer('', 500) }), { isAdmin: true });
  assert.deepEqual(lines(root), [['h1', 'About'], ['p', FAILED]]);
});

test('about: an admin sees the version above the address, asked with the admin token and no cookie', async () => {
  const served = server();
  const { root } = await opened(served, { isAdmin: true });
  assert.deepEqual(texts(root), ['Your setup', 'Server version: 1.0.0', 'Server address: page.test Connected', 'Check for updates', '']);
  const { init } = served.calls.find((call) => call.url === HEALTH);
  assert.deepEqual([init.method, init.headers, init.credentials], ['GET', { Authorization: 'Bearer ' + TOKEN }, 'omit']);
  assert.ok(init.signal instanceof AbortSignal, 'no time limit');
  for (const call of served.calls.filter((one) => one.url !== HEALTH)) assert.equal(call.init.headers, undefined, call.url);
  assert.ok(walk(root).every((element) => !element.text.includes(TOKEN)), 'the token is on the page');
});

test('about: nobody but a signed-in admin is asked for the version', async () => {
  for (const options of [{}, { isAdmin: false }, { isAdmin: true, getToken: () => null }, { isAdmin: true, getToken: () => '' }]) {
    const served = server();
    const { root } = await opened(served, options);
    assert.equal(served.asked(HEALTH), 0);
    assert.ok(walk(root).every((element) => !element.text.startsWith('Server version')));
    assert.ok(root.children.length > 5, 'the page is not there');
  }
});

test('about: an answer that holds no version leaves the page as it is for everybody', async () => {
  const plain = lines((await opened(server())).root);
  const cases = [
    ['a 401', () => answer('{"error":"unauthorized"}', 401)],
    ['a tag under a status that is not 200', () => answer('{"status":"ok","git_tag":"1.0.0"}', 500)],
    ['a 403', () => answer('{}', 403)],
    ['a 500', () => answer('', 500)],
    ['another status text', () => answer('{"status":"starting","git_tag":"1.0.0"}')],
    ['a tag that is no text', () => answer('{"status":"ok","git_tag":7}')],
    ['an empty tag', () => answer('{"status":"ok","git_tag":""}')],
    ['no JSON', () => answer('<html>')],
    ['a dropped call', () => { throw new TypeError('no connection'); }],
  ];
  for (const [name, health] of cases) {
    const served = server({ [HEALTH]: health });
    const { root } = await opened(served, { isAdmin: true });
    assert.equal(served.asked(HEALTH), 1, name);
    assert.deepEqual(lines(root), plain, name);
  }
});

test('about: the page stands while the version is on its way, and a late version after dispose draws nothing', async () => {
  let give;
  const served = server({ [HEALTH]: () => new Promise((resolve) => { give = resolve; }) });
  const { root, page } = await opened(served, { isAdmin: true });
  assert.ok(buttonOf(root), 'ready waits for the version');
  page.dispose();
  give(good());
  await flush();
  assert.deepEqual(lines(root), []);
});

test('about: a late notice does not write into the page of a later mount', async () => {
  let give;
  const first = await opened(server({ [NOTICE]: () => new Promise((resolve) => { give = resolve; }) }));
  const pressed = buttonOf(first.root).fire('click');
  await flush();
  await opened(server(), {}, first.root);
  const before = lines(first.root);
  give(answer('words'));
  await pressed;
  assert.deepEqual(lines(first.root), before);
});

test('about: the version fills its line, and no other element is ever taken off the page', async () => {
  for (const [name, health, shown] of [['a tag', good, true], ['a 500', () => answer('', 500), false]]) {
    let give;
    const served = server({ [HEALTH]: () => new Promise((resolve) => { give = resolve; }) });
    const { root } = await opened(served, { isAdmin: true });
    await press(root);
    const button = buttonOf(root);
    const notice = after(root);
    const [, line] = cardOf(root).children;
    assert.deepEqual([notice.tag, line.tag, line.text, line.hidden], ['pre', 'p', '', true], name);
    const taken = [];
    for (const parent of [root, cardOf(root), panelOf(root)]) {
      const removeChild = parent.removeChild;
      parent.removeChild = (element) => { taken.push(element); return removeChild(element); };
    }
    give(health());
    await flush();
    assert.deepEqual(taken, shown ? [] : [line], name);
    assert.equal(buttonOf(root), button, name);
    assert.equal(after(root), notice, name);
    assert.equal(cardOf(root).children.includes(line), shown, name);
    if (shown) assert.deepEqual([line.text, line.hidden], ['Server version: 1.0.0', false], name);
  }
});

test('about: a version answer that fails after dispose takes nothing out of the page', async () => {
  let give;
  const served = server({ [HEALTH]: () => new Promise((resolve) => { give = resolve; }) });
  const { root, page } = await opened(served, { isAdmin: true });
  const card = cardOf(root);
  page.dispose();
  let taken = 0;
  for (const parent of [root, card]) parent.removeChild = () => { taken += 1; };
  give(answer('', 500));
  await flush();
  assert.equal(taken, 0);
});

const ONLY = [{ id: 'privacy', title: null, paragraphs: ['P'] }];
const loadRelease = async () => ({ kind: 'none' });
function held() {
  const one = {};
  one.promise = new Promise((resolve, reject) => { one.resolve = resolve; one.reject = reject; });
  return one;
}

test('about: a late text after dispose draws nothing, good or bad', async () => {
  for (const comes of [true, false]) {
    const text = held();
    const root = fakeElement('div', 'about-root');
    const page = mountPageOnly({ root, document: fakeDocument(), host: 'page.test', load: () => text.promise, loadNotice: async () => 'N', loadRelease });
    page.dispose();
    if (comes) text.resolve(ONLY);
    else text.reject(new Error('gone'));
    await page.ready;
    assert.deepEqual(lines(root), [], String(comes));
  }
});

test('about: a late failure of the notice after dispose writes nothing', async () => {
  const notice = held();
  const root = fakeElement('div', 'about-root');
  const page = mountPageOnly({ root, document: fakeDocument(), host: 'page.test', load: async () => ONLY, loadNotice: () => notice.promise, loadRelease });
  await page.ready;
  const pressed = buttonOf(root).fire('click');
  page.dispose();
  notice.reject(new Error('gone'));
  await pressed;
  assert.deepEqual(lines(root), []);
});

test('about: the notice is asked for without the token, also for an admin', async () => {
  const served = server();
  const { root } = await opened(served, { isAdmin: true });
  await press(root);
  const { init } = served.calls.find((call) => call.url === NOTICE);
  assert.equal(init.headers, undefined);
  assert.equal(JSON.stringify(init).includes(TOKEN), false);
});
