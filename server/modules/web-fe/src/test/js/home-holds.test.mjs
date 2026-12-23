// Holds round the Home look that no other test has: the time limit of the call behind Get the App, the logo of each
// colour scheme, the sheets that stay out of the microphone, the exact sentence of a take that ends badly, and the
// words that Copy takes. The page and the card run on fakes; the rules are read from the served sheets as text.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { mountMic } from '../../main/resources/web/js/mic-view.js';
import { SENTENCES } from '../../main/resources/web/js/mic-flow.js';
import { MESSAGES } from '../../main/resources/web/js/download.js';
import { createHomeStatus } from '../../main/resources/web/js/home-status.js';
import { allText, fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');
const flatCss = (css) => css.replace(/\/\*[\s\S]*?\*\//g, '');
const settle = async () => { for (let turn = 0; turn < 4; turn += 1) await new Promise((resolve) => { setImmediate(resolve); }); };

// -- Get the App --

const MANIFEST = '/v1/updates/latest.json';
const PAGE_IDS = [...new Set([...read('index.html').matchAll(/\sid="([^"]+)"/g)].map((match) => match[1]))].filter((id) => id !== 'nav-menu');

// The signed-out page at #download with its own views, on a server that never answers the manifest call.
function openDownload() {
  const doc = fakeDocument(PAGE_IDS);
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  globalThis.document = doc;
  const calls = [];
  const fetch = (url, init) => {
    calls.push({ url, init });
    return new Promise((resolve, reject) => { init.signal?.addEventListener('abort', () => reject(init.signal.reason)); });
  };
  const location = { hash: '#download', origin: 'http://page.test:8080', host: 'page.test:8080' };
  initSitePage({
    document: doc, window: { addEventListener() {} }, location, history: { replaceState(state, unused, url) { location.hash = url; } },
    fetch, crypto: { available: true }, clipboard: { writeText: async () => {} },
  });
  return { root: doc.elements['download-root'], calls };
}

test('the call behind Get the App has a time limit, and the page says so when the server never answers', async (t) => {
  const limit = new AbortController();
  t.mock.method(AbortSignal, 'timeout', () => limit.signal);
  const { root, calls } = openDownload();
  await settle();
  const asked = calls.filter((call) => call.url === MANIFEST);
  assert.equal(asked.length, 1, 'Get the App does not ask for the release once');
  assert.ok(asked[0].init.signal instanceof AbortSignal, 'the call behind Get the App has no time limit');
  assert.ok(allText(root).includes(MESSAGES.loading));
  limit.abort(new Error('time is up'));
  await settle();
  assert.equal(allText(root).includes(MESSAGES.loading), false, 'the page waits without end');
  assert.ok(allText(root).includes(MESSAGES.failed), 'the page does not say that the release could not be read');
});

// -- the logo of each colour scheme --

// The rules of a sheet: each selector of a rule with its declarations.
function rulesOf(css) {
  const rules = [];
  for (const chunk of flatCss(css).split('}')) {
    const brace = chunk.lastIndexOf('{');
    if (brace < 0) continue;
    rules.push({ selectors: chunk.slice(0, brace).split(',').map((selector) => selector.trim()), body: chunk.slice(brace + 1) });
  }
  return rules;
}

// The index of the brace that closes the brace opened at the given index.
function closeOf(text, open) {
  let depth = 0;
  for (let index = open; index < text.length; index += 1) {
    if (text[index] === '{') depth += 1;
    if (text[index] === '}') {
      depth -= 1;
      if (depth === 0) return index;
    }
  }
  return text.length;
}

// The text inside the braces of the first @media block whose query starts with the given text, or an empty string.
function mediaInside(css, query) {
  const flat = flatCss(css);
  const start = flat.indexOf(query);
  if (start < 0) return '';
  const open = flat.indexOf('{', start);
  return flat.slice(open + 1, closeOf(flat, open));
}

// The sheet text with every @media block removed, so that only the rules outside a media query are read from it.
function outsideMedia(css) {
  let text = flatCss(css);
  for (let start = text.indexOf('@media'); start >= 0; start = text.indexOf('@media')) {
    const open = text.indexOf('{', start);
    text = text.slice(0, start) + text.slice(closeOf(text, open) + 1);
  }
  return text;
}

// The value of one property in the last rule that names this selector and sets the property, or undefined.
function valueOf(rules, selector, property) {
  let value;
  for (const rule of rules) {
    if (!rule.selectors.includes(selector)) continue;
    const found = rule.body.split(';').map((text) => text.trim()).filter((text) => text.startsWith(property + ':')).at(-1);
    if (found !== undefined) value = found.slice(property.length + 1).trim();
  }
  return value;
}

test('the header logo dark image shows under a dark scheme or the dark theme and hides otherwise', () => {
  const site = read('css/site.css');
  const outside = rulesOf(outsideMedia(site));
  const dark = rulesOf(mediaInside(site, '@media (prefers-color-scheme: dark)'));
  assert.equal(valueOf(outside, '.brand-logo-dark', 'display'), 'none', 'css/site.css: .brand-logo-dark is hidden by default');
  assert.equal(valueOf(dark, ':root:not([data-theme="light"]) .brand-logo-light', 'display'), 'none', 'css/site.css: the dark scheme hides .brand-logo-light');
  assert.equal(valueOf(dark, ':root:not([data-theme="light"]) .brand-logo-dark', 'display'), 'block', 'css/site.css: the dark scheme shows .brand-logo-dark');
  assert.equal(valueOf(outside, ':root[data-theme="dark"] .brand-logo-light', 'display'), 'none', 'css/site.css: the dark theme hides .brand-logo-light');
  assert.equal(valueOf(outside, ':root[data-theme="dark"] .brand-logo-dark', 'display'), 'block', 'css/site.css: the dark theme shows .brand-logo-dark');
  assert.equal(valueOf(outside, ':root[data-theme="light"] .brand-logo-dark', 'display'), 'none', 'css/site.css: the light theme hides .brand-logo-dark');
});

// -- the sheets --

const SHEETS = readdirSync(new URL('css/', WEB)).filter((name) => name.endsWith('.css')).map((name) => 'css/' + name);
const SYSTEM_WORD = /\b(CanvasText|ButtonText|Canvas|ButtonFace|ButtonBorder|Highlight|HighlightText|LinkText|GrayText|FieldText|AccentColor|AccentColorText|MarkText|SelectedItem|SelectedItemText)\b/;

test('css/mic-look.css alone has rules for the microphone, and css/site.css paints no shape and names no system colour', () => {
  assert.ok(SHEETS.includes('css/mic-look.css'));
  for (const path of SHEETS) {
    if (path !== 'css/mic-look.css') assert.equal(flatCss(read(path)).includes('.cb-mic'), false, path + ': a rule for the microphone');
  }
  const site = flatCss(read('css/site.css'));
  assert.doesNotMatch(site, SYSTEM_WORD, 'css/site.css: a system colour word');
  assert.doesNotMatch(site, /(?<![\w-])(fill|stroke)\s*:/, 'css/site.css: a fill or a stroke');
});

test('a size writes its number before the screen unit, where the list of lengths can see it', () => {
  for (const path of SHEETS) {
    assert.doesNotMatch(flatCss(read(path)), /var\(--u\b[^()]*\)\s*[*\/]/, path + ': the screen unit is multiplied or divided from its right side');
  }
});

test('no rule of the cross or the check draws a box, with or without the element name before the class', () => {
  const pressed = new Set();
  for (const { selectors, body } of rulesOf(read('css/mic-look.css'))) {
    const own = selectors.filter((selector) => /^(button)?\.cb-mic-(cancel|send)(?![\w-])\S*$/.test(selector) && !selector.includes('::'));
    if (own.length === 0) continue;
    for (const selector of own) if (selector.startsWith('button')) pressed.add(selector);
    for (const text of body.split(';')) {
      const colon = text.indexOf(':');
      const property = text.slice(0, colon).trim();
      if (colon < 0 || property === 'border-radius' || !/^(background|border|box-shadow)/.test(property)) continue;
      const bare = { background: 'none', border: '0', 'box-shadow': 'none' }[property];
      assert.equal(text.slice(colon + 1).trim(), bare, `css/mic-look.css: ${own.join(', ')} { ${property} }`);
    }
  }
  assert.ok(pressed.size >= 4, 'the pressed and the focused rules of the two controls are not read');
});

// -- the sentence of a take that ends badly --

const TOKEN = 'token-of-this-session';
const WORDS = 'the words on the page';

// One card on fakes. start is the answer of the capture, null when the take starts; upload is the answer of the net.
function card({ getToken = () => TOKEN, start = null, upload = { outcome: 'QUEUED', jobId: 'job-1' } } = {}) {
  globalThis.document = fakeDocument();
  const root = fakeElement('div');
  const sentences = []; const results = [];
  let running = false;
  mountMic(root, {
    getToken, onResult: (text) => { results.push(text); }, onSentence: (text) => { sentences.push(text); },
    capture: {
      async start() { running = start === null; return start; },
      stop() { const samples = running ? Int16Array.of(100, -100, 300) : null; running = false; return samples; },
    },
    net: { upload: async () => upload, pollJob: async () => ({ outcome: 'DONE', result: { text: WORDS, segments: [] } }) },
    isSecureContext: true, setTimeout: () => 1, clearTimeout: () => {}, wait: async () => {},
  });
  const tap = async () => { root.children[0].click(); await settle(); };
  return { root, sentences, results, tap };
}

test('a take that fails, a take without a session and a refused start each end with their own sentence', async () => {
  const failed = card({ upload: { outcome: 'FAILED' } });
  await failed.tap();
  await failed.tap();
  assert.equal(failed.sentences.at(-1), SENTENCES.failed, 'a failed take leaves another sentence on the page');
  const signedOut = card({ getToken: () => null });
  await signedOut.tap();
  await signedOut.tap();
  assert.equal(signedOut.sentences.at(-1), SENTENCES['no-token'], 'a take without a session leaves another sentence on the page');
  const refused = card({ start: { reason: 'no-stream' } });
  await refused.tap();
  assert.equal(refused.sentences.at(-1), SENTENCES['no-stream'], 'a refused start leaves another sentence on the page');
});

test('no sentence and no part of the card carries the session token', async () => {
  for (const upload of [undefined, { outcome: 'FAILED' }]) {
    const { root, sentences, results, tap } = card({ upload });
    await tap();
    await tap();
    assert.deepEqual(results, upload === undefined ? [WORDS] : []);
    assert.ok(sentences.some((text) => text !== ''), 'the card hands out no sentence, so there is nothing to look at');
    const written = walk(root).flatMap((element) => [...element.writes, ...Object.values(element.attributes)]);
    for (const part of [...written, ...sentences]) assert.equal(String(part).includes(TOKEN), false, 'the session token leaves the card');
  }
});

// -- the Home cards --

test('Copy takes the words of the last take, and the Last dictation row holds the time without the words', async () => {
  const doc = fakeDocument(PAGE_IDS);
  const copied = [];
  const at = new Date(2024, 0, 2, 12, 35).getTime();
  const home = createHomeStatus({ document: doc, host: 'page.test:8080', now: () => at, copy: async (text) => { copied.push(text); return 'COPIED'; } });
  home.setSignedIn(true);
  for (const words of ['first', 'second']) {
    home.showDictation(words);
    const row = doc.elements['last-dictation-value'].text;
    assert.equal(row, new Intl.DateTimeFormat(undefined, { timeStyle: 'short' }).format(new Date(at)));
    assert.equal(row.includes(words), false, 'the Last dictation row shows the words');
  }
  await doc.elements['transcript-copy'].fire('click');
  assert.deepEqual(copied, ['second']);
});
