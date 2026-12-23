// What Home says after a take that gives no words, what Copy takes, and what a sign-out leaves. The page runs with its
// real menu, Home cards and microphone; the network, the audio, the clipboard and the storage are fakes. A part counts
// as shown when neither it nor a part of index.html round it is hidden, and no linked sheet may hide the line.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { mountMic } from '../../main/resources/web/js/mic-view.js';
import { BOX_PUB, KEK, VERIFIER, loginAnswer, poisoned, saltAnswer, sessionText } from './signin-fixtures.mjs';
import { fakeDocument, walk } from './site-dom-fixtures.mjs';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');
const HTML = read('index.html');
const NAME = 'account one';

// The sentences as a person reads them, written out here, so a changed sentence of the page turns a test red.
const REFUSED = 'The microphone is blocked for this site. Allow it in the browser settings, then try again.';
const FAILED = 'The take cannot be sent, so nothing is transcribed.';
const EMPTY = 'Nothing was heard.';

// Each id of the page with the ids round it, itself first, and the ids that start hidden.
const ROUND = new Map();
const STARTS_HIDDEN = [];
const VOID = new Set(['img', 'input', 'br', 'hr']);
const open = [];
for (const [, end, tag, attributes] of HTML.slice(HTML.indexOf('<body>')).matchAll(/<(\/?)([a-z][a-z0-9]*)([^>]*)>/g)) {
  if (end !== '') { open.shift(); continue; }
  const id = /\sid="([^"]+)"/.exec(attributes)?.[1] ?? null;
  if (id !== null) ROUND.set(id, [id, ...open.filter((one) => one !== null)]);
  if (id !== null && /\shidden(?=\s|$)/.test(attributes)) STARTS_HIDDEN.push(id);
  if (!VOID.has(tag) && !attributes.endsWith('/')) open.unshift(id);
}

// A long timer of the page, such as the cap of a take, never holds the test run open.
const realTimer = globalThis.setTimeout;
globalThis.setTimeout = (fn, ms, ...rest) => { const timer = realTimer(fn, ms, ...rest); if (ms >= 1000) timer.unref(); return timer; };
const settle = async () => { for (let turn = 0; turn < 12; turn += 1) await new Promise((resolve) => { setImmediate(resolve); }); };

const reply = (status, body = null) => ({ status, headers: { get: () => null }, json: async () => body, text: async () => JSON.stringify(body) });
const stream = () => ({ getTracks: () => [{ stop() {} }], getAudioTracks: () => [{}] });
class AudioContextFake { constructor() { this.sampleRate = 16000; } createMediaStreamSource() { return {}; } createScriptProcessor() { return {}; } }

// A signed-in Home. words holds the text of each take in turn; at answers the clock of the page.
async function openHome({ words = [], getUserMedia = async () => stream(), upload = 202, at = () => 0 } = {}) {
  const doc = fakeDocument([...ROUND.keys()]);
  const el = doc.elements;
  for (const id of STARTS_HIDDEN) el[id].hidden = true;
  const classes = new Set();
  el['site-nav'].classList = { add: (name) => classes.add(name), remove: (name) => classes.delete(name), contains: (name) => classes.has(name) };
  doc.addEventListener = () => {};
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  globalThis.document = doc;
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  globalThis.getComputedStyle = () => ({ getPropertyValue: () => '6' });
  const sent = []; const copied = []; const questions = []; const kept = { record: null };
  const left = [...words];
  const fetch = async (url, init = {}) => {
    sent.push({ url, init });
    if (url === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (url === '/v1/auth/login') return reply(200, loginAnswer().body);
    if (url === '/v1/sync/pending-sealed') return reply(200, []);
    if (url === '/v1/audio/transcriptions') return reply(upload, { job_id: 'job-1', status: 'queued' });
    if (url === '/v1/jobs/job-1') return reply(200, { status: 'done', result: { text: left.shift() } });
    return reply(204);
  };
  const ask = (text) => { questions.push(text); return true; };
  const location = { hash: '', origin: 'https://page.test', host: 'page.test' };
  const page = initSitePage({
    document: doc, location, history: { replaceState(state, unused, url) { location.hash = url; } }, fetch, now: at,
    window: { isSecureContext: true, AudioContext: AudioContextFake, navigator: { mediaDevices: { getUserMedia } }, addEventListener() {}, confirm: ask },
    crypto: { available: true, derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }), boxPublicKey: async () => new Uint8Array(BOX_PUB) },
    clipboard: { writeText: async (text) => { copied.push(text); } }, mounts: { mic: mountMic },
    store: {
      available: () => true, forgetMemory() {}, restore: async () => kept.record,
      persist: async (record) => { kept.record = record; return true; }, wipe: async () => { kept.record = null; return true; },
    },
  });
  await settle();
  el['login-username'].value = NAME;
  el['login-password'].value = 'typed sample text';
  el['login-keep'].checked = true;
  await el['login-form'].fire('submit');
  await settle();
  const part = (name) => walk(el['mic-root']).find((one) => one.getAttribute('data-mic') === name);
  return {
    el, sent, copied, questions, kept, classes, session: page.session,
    shown: (id) => ROUND.get(id).every((one) => el[one].hidden === false),
    async press(id) { await el[id].fire('click'); await settle(); },
    // One tap to start and one tap to end, as a person does it.
    async take() { await part('talk').fire('click'); await settle(); if (part('talk').getAttribute('data-state') === 'recording') { await part('talk').fire('click'); await settle(); } },
  };
}

// -- a take without words --

const refuse = async () => { throw new Error('refused'); };
for (const [what, options, sentence] of [
  ['a refused microphone', { getUserMedia: refuse }, REFUSED],
  ['a failed take', { upload: 500 }, FAILED],
  ['an empty take', { words: ['  '] }, EMPTY],
]) {
  test(`${what} shows its exact sentence in the line under the transcript card`, async () => {
    const home = await openHome(options);
    assert.deepEqual([home.shown('home-notice'), home.el['home-notice'].text], [false, ''], 'the line shows before a take');
    await home.take();
    assert.equal(home.el['home-notice'].text, sentence);
    assert.equal(home.shown('home-notice'), true, 'the line holds the sentence and is hidden');
    assert.equal(home.shown('transcript-copy'), false, 'Copy shows with nothing to copy');
  });
}

test('the line for the sentences comes right after the transcript card, inside Home', () => {
  assert.match(HTML, /<button id="transcript-copy"[^>]*>Copy<\/button>\s*<\/section>\s*<p id="home-notice"/);
  assert.deepEqual(ROUND.get('home-notice'), ['home-notice', 'home-app', 'view-home']);
});

test('no sheet of the page takes the line for the sentences, or a part round it, out of sight', () => {
  const sheets = [...HTML.matchAll(/<link rel="stylesheet" href="([^"]+)">/g)].map((match) => match[1]).filter((sheet) => sheet !== 'css/tokens.css');
  let rules = 0;
  for (const sheet of sheets) {
    const css = read(sheet).replace(/\/\*[\s\S]*?\*\//g, '');
    for (const [, heads, body] of css.matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
      const own = heads.split(',').map((head) => head.trim()).filter((head) => /[.#](home-notice|home-app|view-home|view|site-main)(?![\w-])[^\s>+~]*$/.test(head) && !head.endsWith('[hidden]'));
      if (own.length === 0) continue;
      rules += 1;
      assert.doesNotMatch(body, /(?:^|[;\s])(?:display\s*:\s*none|visibility\s*:\s*(?:hidden|collapse)|opacity\s*:\s*0(?![.\d])|clip-path\s*:|font-size\s*:\s*0)/, `${sheet}: ${own.join(', ')} hides the line`);
    }
  }
  assert.ok(rules >= 2, 'the rules of the line are not read');
});

// -- Copy --

test('Copy is out of reach while the card is empty, and takes exactly the words of the last of two dictations', async () => {
  let minute = 35;
  const home = await openHome({ words: ['  first words, as they came ', 'other words'], at: () => new Date(2024, 0, 2, 12, minute).getTime() });
  assert.equal(home.shown('transcript-card'), true);
  assert.equal(home.shown('transcript-copy'), false, 'Copy shows on an empty card');
  await home.press('transcript-copy');
  assert.deepEqual(home.copied, [], 'the empty card is copied');
  await home.take();
  assert.equal(home.shown('transcript-copy'), true, 'Copy is out of reach after a dictation');
  assert.equal(home.el['last-transcript-time'].text, '12:35');
  await home.press('transcript-copy');
  assert.deepEqual(home.copied, ['  first words, as they came ']);
  assert.deepEqual([home.shown('home-notice'), home.el['home-notice'].text], [true, 'Copied.']);
  minute = 41;
  await home.take();
  assert.deepEqual([home.el['last-transcript'].text, home.el['last-transcript-time'].text], ['other words', '12:41']);
  await home.press('transcript-copy');
  assert.deepEqual(home.copied, ['  first words, as they came ', 'other words']);
});

// -- the sign-out --

test('Sign out in the menu ends the session on the server without a question and leaves nothing of the person', async () => {
  const home = await openHome({ words: ['private words'] });
  await home.take();
  await home.press('transcript-copy');
  await home.press('nav-menu');
  assert.equal(home.classes.has('site-nav-open'), true, 'the menu does not open');
  assert.equal(home.shown('nav-signout'), true, 'Sign out is not in the menu');
  assert.equal(home.el['site-who'].text, NAME);
  assert.notEqual(home.kept.record, null, 'the sign-in is not kept, so nothing is there to take away');
  await home.press('nav-signout');
  assert.deepEqual(home.questions, [], 'the page asks before it signs out');
  const outs = home.sent.filter((call) => call.url === '/v1/auth/logout');
  assert.deepEqual(outs.map(({ init }) => [init.method, init.headers.Authorization]), [['POST', 'Bearer ' + sessionText]], 'the server is not told once about the sign-out');
  assert.deepEqual(['login-card', 'login-status', 'home-app', 'nav-signout', 'nav-history', 'nav-settings', 'nav-devices'].filter(home.shown), ['login-card', 'login-status']);
  assert.equal(home.el['login-status'].text, 'You are signed out.');
  assert.equal(home.session.signedIn(), false);
  assert.equal(home.kept.record, null, 'the kept sign-in stays in the storage');
  for (const root of Object.values(home.el)) {
    for (const { text } of walk(root)) assert.equal(text.includes('private words') || text.includes(NAME), false, `${root.id} holds something of the person: ${text}`);
  }
  for (const id of ['last-transcript', 'last-transcript-time', 'last-dictation-value', 'home-notice', 'site-who', 'site-banner']) assert.equal(home.el[id].text, '', id);
  assert.equal(home.el['login-password'].value, '');
  assert.equal(home.el['mic-root'].children.length, 0, 'the microphone stays on the page');
  await home.press('transcript-copy');
  assert.deepEqual(home.copied, ['private words'], 'Copy holds the words of the ended session');
});
