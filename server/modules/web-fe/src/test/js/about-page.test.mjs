// The page About: what it says, in which order, how it is taken away again, and the look its sheet gives it.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { mountAboutPage } from '../../main/resources/web/js/about-page.js';
import { fakeDocument, walk, allText } from './site-dom-fixtures.mjs';
import { parseSections } from '../../main/resources/web/js/info-pages/info-pages.js';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');
const load = async () => parseSections(read('js/info-pages/about.txt'), 'web');
const loadNotice = async () => read('js/info-pages/NOTICE.txt');

const PAGE = [
  ['h1', 'About', 'about-title'],
  ['p', 'Breaker is a self-hosted voice-to-text transcription service built by a trucker with 19 years of driving experience, to take the pain out of typing for traveling professionals and everyone else.', 'about-line'],
  ['p', 'Your History on the server is sealed with your own key. The server cannot read it.', 'about-licence'],
  ['p', 'Server address: page.test (connected)', 'about-licence'],
  ['button', 'Open source licenses', 'button'],
  ['p', 'Breaker turns speech into text with Whisper, Parakeet and sherpa-onnx. It is open source under the Apache License 2.0.', 'about-licence'],
  ['p', 'Like Breaker? Share it, and leave a star on GitHub.', 'about-line'],
  ['p', 'github.com/MrTrenchTrucker/breaker', 'about-licence'],
  ['p', '🚛 🚛 🚛 🚛 🚛 🚛', 'about-line'],
];

async function open() {
  const document = fakeDocument(['about-root']);
  const root = document.elements['about-root'];
  const page = mountAboutPage({ root, document, host: 'page.test', load, loadNotice });
  await page.ready;
  return { document, root, page };
}
const shown = (root) => root.children.map((element) => [element.tag, element.text, element.className]);

// The rules of the sheet: each selector with its declarations, comments removed.
function rules() {
  const out = new Map();
  for (const chunk of read('css/about-look.css').replace(/\/\*[\s\S]*?\*\//g, '').split('}')) {
    const [selectors, body] = chunk.split('{');
    if (body === undefined) continue;
    const values = Object.fromEntries(body.split(';').filter((line) => line.includes(':'))
      .map((line) => [line.slice(0, line.indexOf(':')).trim(), line.slice(line.indexOf(':') + 1).trim()]));
    for (const selector of selectors.split(',').map((one) => one.trim())) out.set(selector, { ...out.get(selector), ...values });
  }
  return out;
}

test('the page shows its title, what Breaker is, the live rows, the engines, the star and the convoy, in this order and nothing else', async () => {
  const { root } = await open();
  assert.deepEqual(shown(root), PAGE);
  assert.equal(walk(root).length, PAGE.length + 1, 'no element lies inside another one');
});

test('the page has one h1, its first element, and no other heading', async () => {
  const { root } = await open();
  assert.deepEqual(walk(root).filter((element) => /^h[1-6]$/.test(element.tag)).map((element) => element.tag), ['h1']);
  assert.equal(root.children[0].tag, 'h1');
});

test('a link of the page has a name and safe attributes, and an outside address is no part of the page', async () => {
  const { root } = await open();
  for (const link of walk(root).filter((element) => element.tag === 'a')) {
    assert.notEqual(allText(link).trim(), '', 'a link without words');
    assert.match(link.attributes.href ?? link.href ?? '', /^#[a-z]+$/, 'a link that leaves the website');
  }
  assert.doesNotMatch(allText(root), /https?:|www\./);
});

test('the page says nothing of the phone, its version or its update', async () => {
  const words = allText((await open()).root);
  assert.doesNotMatch(words, /phone|hands free|version|update|install|nvidia|not available/i);
  assert.doesNotMatch(words, /\bnull\b|\bundefined\b/);
});

test('the page sets no style, no role and no label by itself', async () => {
  for (const element of walk((await open()).root).slice(1)) assert.deepEqual(element.attributes, {}, element.tag);
});

test('dispose empties the root, and a second dispose does no harm', async () => {
  const { root, page } = await open();
  page.dispose();
  assert.equal(root.children.length, 0);
  page.dispose();
  assert.equal(root.children.length, 0);
});

test('mounting twice gives one page, and the dispose of the first mount leaves the second page', async () => {
  const { document, root, page } = await open();
  const second = mountAboutPage({ root, document, host: 'page.test', load, loadNotice });
  await second.ready;
  assert.deepEqual(shown(root), PAGE);
  page.dispose();
  assert.deepEqual(shown(root), PAGE, 'the first dispose took the second page away');
  second.dispose();
  assert.equal(root.children.length, 0);
});

test('the page builds with the document it is given and reaches for nothing else', () => {
  const code = read('js/about-page.js').replace(/\/\/.*$/gm, '');
  assert.doesNotMatch(code, /\b(?:window|globalThis|fetch|XMLHttpRequest|localStorage|sessionStorage|indexedDB|navigator|location|import)\b/);
  assert.doesNotMatch(code, /innerHTML|outerHTML|insertAdjacentHTML|\.style\b/);
});

test('the sheet has a rule for every class of the page and no rule for anything else', () => {
  const own = PAGE.filter(([tag]) => tag !== 'button').map(([, , name]) => `.${name}`);
  assert.deepEqual([...rules().keys()].sort(), [...new Set(['#about-root', '#about-root > * + *', '.about-notice', ...own])].sort());
});

test('the title is the app\'s title: plain letters in the display face, with no capitals, no slant and no rule', () => {
  assert.deepEqual(rules().get('.about-title'), {
    margin: '0',
    color: 'var(--color-text)',
    'font-family': 'var(--font-display)',
    'font-size': '1.375rem',
    'font-weight': '400',
    'line-height': '1.33',
    'letter-spacing': 'normal',
    'text-transform': 'none',
  });
});

test('both lines have the text size of the app, the first in the text colour and the licence in the muted one', () => {
  for (const [name, colour] of [['.about-line', 'var(--color-text)'], ['.about-licence', 'var(--color-text-muted)']]) {
    assert.deepEqual(rules().get(name), { margin: '0', 'font-size': '1.125rem', 'line-height': '1.33', color: colour }, name);
  }
});

test('the page is one centred column of the width of Home, counted in the unit of the site', () => {
  assert.deepEqual(rules().get('#about-root'), { 'max-width': 'calc(480 * var(--u))', margin: '0 auto' });
  assert.match(read('css/home-shell-look.css'), /#view-home \{ max-width: calc\(480 \* var\(--u\)\); margin: 0 auto; \}/);
});

test('the sheet holds for both themes: no media query and no pixel', () => {
  const css = read('css/about-look.css').replace(/\/\*[\s\S]*?\*\//g, '');
  assert.doesNotMatch(css, /@media|data-theme|!important|\dpx|#[0-9a-f]{3,8}\b\s*;|rgb|hsl/i);
});
