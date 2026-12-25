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
const loadNotice = async (file) => `text of ${file}`;
const loadRelease = async () => ({ kind: 'release', version: '1.0.0' });
const REPO = 'https://github.com/MrTrenchTrucker/breaker';

const PAGE = [
  ['h1', 'About', 'about-title'],
  ['p', 'Breaker is a self-hosted voice-to-text transcription service built by ', 'about-line'],
  ['h2', 'Privacy', 'about-heading'],
  ['p', 'Your History on the server is sealed with your own key. The server cannot read it.', 'about-muted'],
  ['section', '', 'about-card'],
  ['h2', 'Credits', 'about-heading'],
  ['p', 'Speech to text: Parakeet TDT 0.6B v3 by NVIDIA and Zipformer by k2-fsa, run by sherpa-onnx; the speech service on your server; voice control by the sherpa-onnx keyword spotter.', 'about-muted'],
  ['a', 'Source code on GitHub', 'button button-outline'],
  ['a', 'Report a problem', 'button button-outline'],
  ['a', 'Share and star on GitHub', 'button button-outline'],
  ['button', 'Open source licenses', 'button button-outline'],
  ['div', '', 'about-licences'],
  ['p', '🚛 🚛 🚛 🚛 🚛 🚛', 'about-line'],
];
// What lies inside the parts of the page: the end of the first sentence, the rows of the card, the rows of the licenses.
const INSIDE = [
  ['a', 'MrTrenchTrucker', 'about-link'],
  ['span', ', a professional driver with 19 years on the road, to take the pain out of typing for traveling professionals and everyone else.', ''],
  ['h2', 'Your setup', 'about-heading'],
  ['p', '', 'about-row'],
  ['span', 'Server address: page.test', 'about-muted'],
  ['span', 'Connected', 'about-chip'],
  ['button', 'Check for updates', 'button button-primary'],
  ['p', '', 'about-muted'],
];

async function open() {
  const document = fakeDocument(['about-root']);
  const root = document.elements['about-root'];
  const page = mountAboutPage({ root, document, host: 'page.test', load, loadNotice, loadRelease });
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

test('the page shows its title, what Breaker is, privacy, the card, the credits, the buttons and the convoy, in this order and nothing else', async () => {
  const { root } = await open();
  assert.deepEqual(shown(root), PAGE);
  const inside = walk(root).slice(1).filter((element) => !root.children.includes(element) && element.className !== 'about-licence-row');
  assert.deepEqual(inside.map((element) => [element.tag, element.text, element.className]), INSIDE);
});

test('the page has one h1, its first element, and three short headings under it', async () => {
  const { root } = await open();
  assert.deepEqual(walk(root).filter((element) => /^h[1-6]$/.test(element.tag)).map((element) => [element.tag, element.text]),
    [['h1', 'About'], ['h2', 'Privacy'], ['h2', 'Your setup'], ['h2', 'Credits']]);
  assert.equal(root.children[0].tag, 'h1');
});

test('a link of the page has a name and safe attributes, and an outside address is no part of the words', async () => {
  const { root } = await open();
  for (const link of walk(root).filter((element) => element.tag === 'a')) {
    assert.notEqual(allText(link).trim(), '', 'a link without words');
    const { href, ...rest } = link.attributes;
    assert.ok([REPO, `${REPO}/issues`].includes(href), `a link to another place: ${href}`);
    assert.deepEqual(rest, { target: '_blank', rel: 'noopener noreferrer' }, 'a link that leaves the website and keeps a hold on it');
  }
  assert.doesNotMatch(allText(root), /https?:|www\./);
});

test('the page says nothing of the phone, the version of the app or its install', async () => {
  const words = allText((await open()).root);
  assert.doesNotMatch(words, /phone|hands free|version|install|not available/i);
  assert.doesNotMatch(words, /\bnull\b|\bundefined\b/);
});

test('the page sets no style, no role and no label by itself', async () => {
  const known = ['aria-controls', 'aria-expanded', 'aria-live', 'data-state', 'href', 'rel', 'target'];
  const names = walk((await open()).root).slice(1).flatMap((element) => Object.keys(element.attributes));
  assert.deepEqual([...new Set(names)].sort(), known);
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
  const second = mountAboutPage({ root, document, host: 'page.test', load, loadNotice, loadRelease });
  await second.ready;
  assert.deepEqual(shown(root), PAGE);
  page.dispose();
  assert.deepEqual(shown(root), PAGE, 'the first dispose took the second page away');
  second.dispose();
  assert.equal(root.children.length, 0);
});

test('the page builds with the document it is given and reaches for nothing else', () => {
  const code = read('js/about-page.js').replace(/\/\/.*$/gm, '');
  assert.doesNotMatch(code, /\b(?:window|globalThis|fetch|XMLHttpRequest|localStorage|sessionStorage|indexedDB|navigator|location)\b/);
  assert.doesNotMatch(code, /innerHTML|outerHTML|insertAdjacentHTML|\.style\b/);
  assert.deepEqual([...code.matchAll(/from '([^']+)'/g)].map((match) => match[1]), ['./info-pages/about-layout.js', './download.js']);
  assert.equal(code.match(/\bimport\b/g).length, 2, 'an import that names no file with from');
});

test('the sheet has a rule for every class of the page and no rule for anything else', () => {
  const own = [...PAGE, ...INSIDE].flatMap(([, , name]) => name.split(' ')).filter((name) => name.startsWith('about-')).map((name) => `.${name}`);
  const named = [...rules().keys()].flatMap((selector) => selector.match(/[.#][a-z][a-z-]*/g) ?? []);
  assert.deepEqual([...new Set(named)].sort(), [...new Set(['#about-root', '.button', '.about-licence-row', '.about-notice', ...own])].sort());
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

test('both lines have the text size of the app, the first in the text colour and the rest in the muted one', () => {
  for (const [name, colour] of [['.about-line', 'var(--color-text)'], ['.about-muted', 'var(--color-text-muted)']]) {
    assert.deepEqual(rules().get(name), { margin: '0', 'font-size': '1.125rem', 'line-height': '1.33', color: colour }, name);
  }
});

test('the buttons stand a middle space apart, and a long address leaves room for the chip beside it', () => {
  assert.deepEqual(rules().get('#about-root > .button + *'), { 'margin-top': 'var(--space-m)' });
  assert.deepEqual(rules().get('#about-root > .button'), { display: 'flex', width: '100%' });
  assert.deepEqual(rules().get('.about-row > .about-muted'), { 'max-width': '50%' });
});

test('the page is one centred column of the width of Home, counted in the unit of the site', () => {
  assert.deepEqual(rules().get('#about-root'), { 'max-width': 'calc(480 * var(--u))', margin: '0 auto' });
  assert.match(read('css/home-shell-look.css'), /#view-home \{ max-width: calc\(480 \* var\(--u\)\); margin: 0 auto; \}/);
});

test('the sheet holds for both themes: no media query but the one for a wide page, and no pixel', () => {
  const css = read('css/about-look.css').replace(/\/\*[\s\S]*?\*\//g, '').replace('@media (min-width: 600px) {', '');
  assert.doesNotMatch(css, /@media|data-theme|!important|\dpx|#[0-9a-f]{3,8}\b\s*;|rgb|hsl/i);
});

test('the check button is the one filled button of the page, the other four are outlined', async () => {
  const buttons = walk((await open()).root).filter((element) => element.className.split(' ').includes('button'));
  const named = (look) => buttons.filter((element) => element.className.split(' ').includes(look)).map((element) => element.text);
  assert.deepEqual(named('button-primary'), ['Check for updates']);
  assert.deepEqual(named('button-outline'), ['Source code on GitHub', 'Report a problem', 'Share and star on GitHub', 'Open source licenses']);
  assert.equal(buttons.length, 5);
});

test('the button of the card is as wide as the card, by the same rule as the four under it', () => {
  assert.deepEqual(rules().get('.about-card > .button'), { display: 'flex', width: '100%' });
  assert.deepEqual(rules().get('.about-card > .button'), rules().get('#about-root > .button'));
});
