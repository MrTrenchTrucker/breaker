// The spaces of the page How it works. The page is drawn with the shipped text and the space over each element is
// worked out from the rules of css/how-look.css. The numbers are the app's (HowItWorksScreen.kt): Space.L over the
// heading of a section, Space.XS over every paragraph. Two margins that meet become the larger one, so
// what follows a picture has the picture's space and no more.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fakeDocument, fakeElement } from './site-dom-fixtures.mjs';
import { mountHowPage } from '../../main/resources/web/js/how-page.js';
import { parseSections } from '../../main/resources/web/js/info-pages/info-pages.js';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');
const SHEET = read('css/how-look.css').replace(/\/\*[\s\S]*?\*\//g, '');

// The rules of the sheet that style a child of the root, each with the tag it styles, the element before it (null:
// any place) and its weight. A selector of another shape fails the test.
function rules() {
  const found = [];
  for (const [, selectors, body] of SHEET.matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
    for (const selector of selectors.split(',').map((one) => one.trim())) {
      if (selector === '#how-root' || selector === '#how-root > picture > img') continue;
      const shape = /^#how-root > (?:(\*|[a-z][a-z0-9]*) \+ )?([a-z][a-z0-9]*)$/.exec(selector);
      assert.ok(shape, `css/how-look.css: this test cannot read the selector "${selector}"`);
      const [, before = null, tag] = shape;
      found.push({ before, tag, weight: before === null || before === '*' ? 1 : 2, body });
    }
  }
  return found;
}

// The value one rule gives the margin of one side, or null when the rule does not speak of it.
function marginOf(body, side) {
  let value = null;
  for (const declaration of body.split(';')) {
    const [property, text = ''] = declaration.split(':').map((part) => part.trim());
    const parts = text.match(/(?:[^\s(]+\([^)]*\)|[^\s(]+)/g) ?? [];
    if (property === `margin-${side}`) value = text;
    if (property === 'margin') value = side === 'top' ? parts[0] : parts[2] ?? parts[0];
  }
  return value;
}

// The margin the sheet gives one child of the page: of the rules of the highest weight that match it, the last.
function margin(children, index, side) {
  let best = null;
  for (const rule of rules()) {
    if (rule.tag !== children[index].tag) continue;
    if (rule.before !== null && (index === 0 || (rule.before !== '*' && rule.before !== children[index - 1].tag))) continue;
    const value = marginOf(rule.body, side);
    if (value !== null && (best === null || rule.weight >= best.weight)) best = { weight: rule.weight, value };
  }
  return best === null ? null : best.value;
}

// The page as it is served, with two pictures that could not be loaded and are hidden: one before a heading and the
// last one, which stands before a paragraph.
async function drawn() {
  const root = fakeElement('div', 'how-root');
  const sections = parseSections(read('js/info-pages/how-it-works.txt'), 'web');
  await mountHowPage({ root, document: fakeDocument(), load: async () => sections }).ready;
  const pictureBeforeHeading = root.children.findIndex((element, i) => element.tag === 'picture' && root.children[i + 1]?.tag === 'h2');
  const hidden = root.children[pictureBeforeHeading];
  const last = root.children.findLast((element) => element.tag === 'picture');
  for (const picture of [hidden, last]) {
    await picture.children.find((element) => element.tag === 'img').fire('error');
    assert.equal(picture.hidden, true);
  }
  assert.notEqual(last, hidden);
  return { children: root.children, hidden, last };
}

test('how-spaces: every heading has the space of a section over it', async () => {
  const { children, hidden } = await drawn();
  const headings = children.map((element, index) => ({ element, index })).filter((one) => one.element.tag === 'h2');
  assert.equal(headings.length, 21);
  const before = (one) => children[one.index - 1];
  assert.ok(headings.every((one) => one.index > 0), 'a heading stands first');
  assert.ok(headings.some((one) => before(one).text === 'The pictures show the Breaker app on a phone.'), 'no heading after the intro line');
  assert.ok(headings.some((one) => before(one).text === 'The next steps are for this website.'), 'no heading after the line on the website');
  assert.ok(headings.some((one) => before(one).tag === 'picture' && !before(one).hidden), 'no heading after a picture');
  assert.ok(headings.some((one) => before(one) === hidden), 'no heading after a hidden picture');
  for (const one of headings) {
    assert.equal(margin(children, one.index, 'top'), 'var(--space-l)', `over "${one.element.text}", after a ${before(one).tag}`);
  }
});

test('how-spaces: every paragraph has the small space over it, and title and picture keep theirs', async () => {
  const { children, last } = await drawn();
  const found = { h2: 0, p: 0, picture: 0, h1: 0 };
  children.forEach((element, index) => {
    if (element.tag === 'h1') assert.equal(margin(children, index, 'top'), '0', 'over the title');
    if (element.tag === 'picture') {
      assert.deepEqual([margin(children, index, 'top'), margin(children, index, 'bottom')], ['var(--space-m)', 'var(--space-xl)']);
    }
    if (element.tag !== 'p') return;
    const before = children[index - 1].tag;
    found[before] += 1;
    assert.equal(margin(children, index, 'top'), 'var(--space-xs)', `over "${element.text}", after a ${before}`);
  });
  assert.deepEqual(found, { h2: 21, p: 2, picture: 1, h1: 1 });
  assert.equal(children[children.indexOf(last) + 1].text, 'The next steps are for this website.');
});
