// The page About: what it says, in which order, how it is taken away again, and the look its sheet gives it.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { mountAboutPage } from '../../main/resources/web/js/about-page.js';
import { fakeDocument, walk, allText } from './site-dom-fixtures.mjs';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');

const PAGE = [
  ['h1', 'About', 'about-title'],
  ['p', 'Breaker turns your voice into text on this website.', 'about-line'],
  ['p', 'Open source under the Apache License 2.0.', 'about-licence'],
];

function open() {
  const document = fakeDocument(['about-root']);
  const root = document.elements['about-root'];
  return { document, root, page: mountAboutPage({ root, document }) };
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

test('the page shows its title, what Breaker does and the licence, in this order and nothing else', () => {
  const { root } = open();
  assert.deepEqual(shown(root), PAGE);
  assert.equal(walk(root).length, PAGE.length + 1, 'no element lies inside another one');
});

test('the page has one h1, its first element, and no other heading', () => {
  const { root } = open();
  assert.deepEqual(walk(root).filter((element) => /^h[1-6]$/.test(element.tag)).map((element) => element.tag), ['h1']);
  assert.equal(root.children[0].tag, 'h1');
});

test('a link of the page has a name and safe attributes, and an outside address is no part of the page', () => {
  const { root } = open();
  for (const link of walk(root).filter((element) => element.tag === 'a')) {
    assert.notEqual(allText(link).trim(), '', 'a link without words');
    assert.match(link.attributes.href ?? link.href ?? '', /^#[a-z]+$/, 'a link that leaves the website');
  }
  assert.doesNotMatch(allText(root), /https?:|www\./);
});

test('the page says nothing of the phone, its version or its update', () => {
  const words = allText(open().root);
  assert.doesNotMatch(words, /phone|hands free|version|update|install|parakeet|nvidia|not available/i);
  assert.doesNotMatch(words, /\bnull\b|\bundefined\b/);
});

test('the page sets no style, no role and no label by itself', () => {
  for (const element of walk(open().root).slice(1)) assert.deepEqual(element.attributes, {}, element.tag);
});

test('dispose empties the root, and a second dispose does no harm', () => {
  const { root, page } = open();
  page.dispose();
  assert.equal(root.children.length, 0);
  page.dispose();
  assert.equal(root.children.length, 0);
});

test('mounting twice gives one page, and the dispose of the first mount leaves the second page', () => {
  const { document, root, page } = open();
  const second = mountAboutPage({ root, document });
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
  assert.deepEqual([...rules().keys()].sort(), ['#about-root', ...PAGE.map(([, , name]) => `.${name}`)].sort());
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
