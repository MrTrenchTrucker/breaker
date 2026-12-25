// The pages How it works and About with their texts fetched: what the website asks the server for, what stands on the
// page while the answer is on its way, and what a failed or a late answer does. The server here is a fake that answers
// with the shipped files.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { BOX_PUB, KEK, VERIFIER, loginAnswer, saltAnswer } from './signin-fixtures.mjs';
import { fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');
const HOW_PATH = 'js/info-pages/how-it-works.txt';
const FAILED = 'This page could not be loaded. Reload the website to try again.';
const mounts = () => import('../../main/resources/web/js/info-mounts.js');

const answer = (text, status = 200) => ({ ok: status >= 200 && status < 300, status, text: async () => text });
// A server that serves the How it works text as given and records what it is asked for.
function server(text = read(HOW_PATH)) {
  const calls = [];
  const fetchFn = async (url, init) => { calls.push({ url, init }); return answer(text); };
  return { calls, fetchFn };
}
// An answer that the test gives by hand.
function held() {
  let give;
  const promise = new Promise((resolve) => { give = resolve; });
  return { give, fetchFn: () => promise };
}
async function opened(fetchFn, root = fakeElement('div', 'how-root')) {
  const { mountHowPage } = await mounts();
  return { root, page: mountHowPage({ root, document: fakeDocument(), fetchFn }) };
}
const lines = (root) => root.children.map((element) => [element.tag, element.text]);
const titles = (root) => root.children.filter((element) => element.tag === 'h2').map((element) => element.text);
const headerTitles = (text) => [...text.matchAll(/^## .*\ntitle: (.+)\nplatforms: .*web/gm)].map((match) => match[1]);

test('info-mounts: all 23 sections of the served text stand on the page, in order', async () => {
  const text = read(HOW_PATH);
  const ids = [...text.matchAll(/^## (\S+)\n[^\n]*\nplatforms: .*web/gm)].map((match) => match[1]);
  assert.equal(ids.length, 23);
  const { root, page } = await opened(server(text).fetchFn);
  await page.ready;
  assert.deepEqual(titles(root), headerTitles(text));
  assert.equal(titles(root).length, 21, 'two of the 23 sections have no heading');
  assert.equal(root.children.filter((element) => element.tag === 'picture').length, 10);
  assert.equal(root.children[1].text, 'The pictures show the Breaker app on a phone.');
  assert.equal(root.children.at(-1).text, 'The Breaker app can put your words into the field you are typing in. To install it, open Get the App in the menu.');
});

test('info-mounts: a section added to the served text shows up on the page of the website', async () => {
  const { initSitePage } = await import('../../main/resources/web/js/site-page.js');
  const added = '\n## one-more\ntitle: One more section\nplatforms: web\npicture: hiw-01-home\nalt: A picture of the added section.\n\nThe words of the added section.\n';
  const text = read(HOW_PATH) + added;
  const html = read('index.html');
  const ids = [...html.matchAll(/\sid="([^"]+)"/g)].map((match) => match[1]).filter((id) => id !== 'nav-menu');
  const document = fakeDocument(ids);
  document.documentElement = { getAttribute: () => null, setAttribute() {}, removeAttribute() {} };
  const fetch = async (url) => (url === HOW_PATH ? answer(text) : answer('', 404));
  initSitePage({
    document, window: { addEventListener() {} }, location: { hash: '#how', host: 'page.test', origin: 'http://page.test' },
    history: { replaceState() {} }, fetch, crypto: { available: false }, clipboard: {},
  });
  for (let i = 0; i < 12; i += 1) await new Promise((resolve) => setImmediate(resolve));
  const root = document.elements['how-root'];
  const at = root.children.findIndex((element) => element.text === 'One more section');
  assert.ok(at > 0, 'the added section has no heading on the page');
  assert.deepEqual(lines(root).slice(at, at + 3), [['h2', 'One more section'], ['p', 'The words of the added section.'], ['picture', '']]);
  const image = root.children[at + 2].children.find((element) => element.tag === 'img');
  assert.equal(image.getAttribute('alt'), 'A picture of the added section.');
});

test('info-mounts: the title stands before the text has come', async () => {
  const wait = held();
  const { root, page } = await opened(wait.fetchFn);
  assert.deepEqual(lines(root), [['h1', 'How it works']]);
  wait.give(answer(read(HOW_PATH)));
  await page.ready;
  assert.ok(root.children.length > 1);
});

test('info-mounts: a status that is not ok, a thrown call and a broken text each show one line and no half page', async () => {
  const good = read(HOW_PATH);
  const broken = good + '\n## last\ntitle: Last\nplatforms: nowhere\npicture:\nalt:\n\nWords.\n';
  const cases = [
    ['a 404', async () => answer(good, 404)],
    ['a thrown call', async () => { throw new TypeError('no connection'); }],
    ['a body that cannot be read', async () => ({ ok: true, status: 200, text: async () => { throw new TypeError('cut off'); } })],
    ['a broken text', async () => answer(broken)],
  ];
  for (const [name, fetchFn] of cases) {
    const { root, page } = await opened(fetchFn);
    await page.ready;
    assert.deepEqual(lines(root), [['h1', 'How it works'], ['p', FAILED]], name);
  }
});

test('info-mounts: an answer after dispose draws nothing, good or bad', async () => {
  for (const late of [answer(read(HOW_PATH)), answer('', 500)]) {
    const wait = held();
    const { root, page } = await opened(wait.fetchFn);
    page.dispose();
    wait.give(late);
    await page.ready;
    assert.deepEqual(lines(root), [], String(late.status));
  }
});

test('info-mounts: the answer of a first mount does not write into the page of a second', async () => {
  for (const late of [answer(read(HOW_PATH)), answer('', 500)]) {
    const wait = held();
    const first = await opened(wait.fetchFn);
    const second = await opened(server().fetchFn, first.root);
    await second.page.ready;
    const before = lines(first.root);
    wait.give(late);
    await first.page.ready;
    assert.deepEqual(lines(first.root), before, String(late.status));
    first.page.dispose();
    assert.deepEqual(lines(first.root), before, 'the first dispose took the second page away');
  }
});

test('info-mounts: the text is asked for with no token and no cookie, with a time limit', async () => {
  const served = server();
  const { page } = await opened(served.fetchFn);
  await page.ready;
  assert.deepEqual(served.calls.map((call) => call.url), [HOW_PATH]);
  const { init } = served.calls[0];
  assert.equal(init.credentials, 'omit');
  assert.ok(init.signal instanceof AbortSignal, 'no time limit');
  assert.deepEqual(Object.keys(init).sort(), ['credentials', 'signal']);
});

test('info-mounts: markup in the served text stays text', async () => {
  const hostile = '<img src=x onerror=alert(1)>';
  const { root, page } = await opened(server(`## only\ntitle: ${hostile}\nplatforms: web\npicture:\nalt:\n\n${hostile}\n`).fetchFn);
  await page.ready;
  assert.deepEqual(lines(root), [['h1', 'How it works'], ['h2', hostile], ['p', hostile]]);
  assert.equal(walk(root).length, 4, 'the text became an element');
});

// The website opened on fakes, signed in with the given role, then moved to the page About.
async function siteAtAbout(role) {
  const { initSitePage } = await import('../../main/resources/web/js/site-page.js');
  const ids = [...read('index.html').matchAll(/\sid="([^"]+)"/g)].map((match) => match[1]).filter((id) => id !== 'nav-menu');
  const document = fakeDocument(ids);
  document.documentElement = { getAttribute: () => null, setAttribute() {}, removeAttribute() {} };
  const calls = [];
  const reply = (status, body) => ({ ok: status < 300, status, json: async () => body, text: async () => body });
  const fetch = async (url) => {
    calls.push(url);
    if (url === 'js/info-pages/about.txt') return reply(200, read(url));
    if (url === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (url === '/v1/auth/login') return reply(200, loginAnswer({ role }).body);
    if (url === '/v1/admin/health') return reply(200, { status: 'ok', git_tag: '1.0.0' });
    if (url === '/v1/sync/pending-sealed') return reply(200, []);
    return reply(204, null);
  };
  const listeners = [];
  const window = { addEventListener(type, fn) { listeners.push({ type, fn }); } };
  const location = { hash: '', host: 'page.test', origin: 'http://page.test' };
  const crypto = {
    available: true,
    derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }),
    boxPublicKey: async () => new Uint8Array(BOX_PUB),
  };
  const view = () => ({ load: async () => {} });
  initSitePage({
    document, window, location, history: { replaceState(state, unused, url) { location.hash = url; } }, fetch, crypto, clipboard: {},
    mounts: { mic: view },
  });
  const flush = async () => { for (let i = 0; i < 12; i += 1) await new Promise((resolve) => setImmediate(resolve)); };
  document.elements['login-username'].value = 'account one';
  document.elements['login-password'].value = 'typed sample text';
  await document.elements['login-form'].fire('submit');
  await flush();
  location.hash = '#about';
  for (const one of listeners) if (one.type === 'hashchange') one.fn();
  await flush();
  return { calls, texts: walk(document.elements['about-root']).map((element) => element.text) };
}

test('info-mounts: the website hands About its host, and asks for the version for an admin only', async () => {
  for (const [role, asked] of [['admin', 1], ['user', 0]]) {
    const { calls, texts } = await siteAtAbout(role);
    assert.equal(calls.filter((url) => url === '/v1/auth/login').length, 1, role);
    assert.ok(texts.includes('Server address: page.test'), role);
    assert.equal(calls.filter((url) => url === '/v1/admin/health').length, asked, role);
    assert.equal(texts.includes('Server version: 1.0.0'), asked === 1, role);
  }
});

const RELEASE_PATH = '/v1/updates/latest.json';
const RELEASE = {
  version: '1.0.0.1', notes: '', sha256: 'a'.repeat(64), apk_url: 'http://page.test/releases/breaker.apk',
};
const json = (body, status = 200) => ({ ok: status < 300, status, json: async () => body });
const flush = async () => { for (let i = 0; i < 12; i += 1) await new Promise((resolve) => setImmediate(resolve)); };

// About on its own, with a server that gives the served files; `release` answers the question for the newest app.
async function aboutPage(release = async () => json(RELEASE)) {
  const calls = [];
  const fetchFn = async (url, init) => {
    calls.push({ url, init });
    return url === RELEASE_PATH ? release() : answer(read(url));
  };
  const { mountAboutPage } = await mounts();
  const root = fakeElement('div', 'about-root');
  const page = mountAboutPage({ root, document: fakeDocument(), fetchFn, host: 'page.test', origin: 'http://page.test' });
  await page.ready;
  await flush();
  return { calls, root, chip: () => walk(root).find((element) => element.className === 'about-chip') };
}

test('info-mounts: a license file has the name the website serves it by', async () => {
  const { servedNotice } = await mounts();
  const names = [
    ['LICENSE', 'LICENSE.txt'], ['NOTICE', 'NOTICE.txt'], ['licenses/x', 'licenses/x.txt'], ['v1.2/x', 'v1.2/x.txt'],
    ['licenses/bouncycastle.LICENSE.md', 'licenses/bouncycastle.LICENSE.md'],
  ];
  for (const [file, served] of names) assert.equal(servedNotice(file), served, file);
});

test('info-mounts: each license row asks for its own served file, with no cookie and a time limit, and nothing before the press', async () => {
  const { ABOUT_LICENSES } = await import('../../main/resources/web/js/info-pages/about-layout.js');
  const { calls, root } = await aboutPage();
  assert.deepEqual(calls.map((call) => call.url).sort(), [RELEASE_PATH, 'js/info-pages/about.txt']);
  const rows = walk(root).filter((element) => element.className === 'about-licence-row');
  assert.equal(rows.length, 24);
  for (const [at, row] of rows.entries()) {
    calls.length = 0;
    await row.click();
    const { file } = ABOUT_LICENSES[at];
    const path = 'js/info-pages/notices/' + (file.split('/').at(-1).includes('.') ? file : file + '.txt');
    assert.deepEqual(calls.map((call) => call.url), [path]);
    assert.equal(calls[0].init.credentials, 'omit');
    assert.ok(calls[0].init.signal instanceof AbortSignal, 'no time limit');
    assert.deepEqual(Object.keys(calls[0].init).sort(), ['credentials', 'signal']);
    assert.equal(walk(root).find((element) => element.tag === 'pre').text, read(path), file);
  }
});

test('info-mounts: a license file that is not served is a failed read', async () => {
  const { mountAboutPage } = await mounts();
  const root = fakeElement('div', 'about-root');
  const fetchFn = async (url) => answer(url.includes('/notices/') ? 'Not here' : read(url), url.includes('/notices/') ? 404 : 200);
  await mountAboutPage({ root, document: fakeDocument(), fetchFn, host: 'page.test', origin: 'http://page.test' }).ready;
  await walk(root).find((element) => element.className === 'about-licence-row').click();
  const texts = walk(root).map((element) => element.text);
  assert.ok(texts.includes('This license could not be read.'));
  assert.equal(texts.includes('Not here'), false);
});

test('info-mounts: About asks the server once for the newest app, in public and with a time limit, and the chip follows', async () => {
  const cases = [
    ['a release', async () => json(RELEASE), 'Connected'],
    ['no release yet', async () => json({ error: 'not_found' }, 404), 'Connected'],
    ['a broken answer', async () => json({ version: 7 }), 'Not connected'],
    ['an error', async () => json(null, 500), 'Not connected'],
    ['no connection', async () => { throw new TypeError('no connection'); }, 'Not connected'],
  ];
  for (const [name, release, word] of cases) {
    const { calls, chip } = await aboutPage(release);
    const asked = calls.filter((call) => call.url === RELEASE_PATH);
    assert.equal(asked.length, 1, name);
    const { signal, ...plain } = asked[0].init;
    assert.ok(signal instanceof AbortSignal, 'no time limit');
    assert.deepEqual(plain, { method: 'GET', credentials: 'omit', cache: 'no-store' }, name);
    assert.equal(chip().text, word, name);
  }
});
