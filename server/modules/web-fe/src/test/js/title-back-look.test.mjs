import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

// The look of the back link in the Settings and History title bars, read from css/title-look.css. The link sits at the
// left of the title, 48 px square (the touch-target token), in the text colour; the title is set off by its width.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const css = readFileSync(new URL('css/title-look.css', WEB), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');

const RULES = [...css.matchAll(/([^{}]+)\{([^{}]*)\}/g)].map((m) => ({
  selector: m[1].trim().replace(/\s+/g, ' '),
  body: m[2],
}));

function declarationsOf(rule) {
  const out = {};
  for (const text of rule.body.split(';')) {
    const colon = text.indexOf(':');
    if (colon < 0) continue;
    out[text.slice(0, colon).trim()] = text.slice(colon + 1).replace(/\s+/g, ' ').trim();
  }
  return out;
}

const find = (selector) => RULES.find((rule) => rule.selector === selector);

test('the Settings and History views are the positioning frame of the back link', () => {
  const rule = find('#view-settings, #view-history');
  assert.ok(rule, 'css/title-look.css: no rule selects #view-settings and #view-history');
  assert.deepEqual(declarationsOf(rule), { position: 'relative', display: 'flow-root' },
    'css/title-look.css: the two views do not frame the link and hold the title margin inside them');
});

test('the title of those two views is set off by the link width', () => {
  const rule = find('#view-settings > h1, #view-history > h1');
  assert.ok(rule, 'css/title-look.css: no rule selects the h1 of the Settings and History views');
  assert.equal(declarationsOf(rule)['padding-left'], 'var(--touch-target-min)',
    'css/title-look.css: the title is not padded by the touch-target token');
});

test('the back link is 48 px square at the left, in the text colour, with no underline', () => {
  const rule = find('.title-back');
  assert.ok(rule, 'css/title-look.css: no rule selects .title-back');
  assert.deepEqual(declarationsOf(rule), {
    position: 'absolute',
    left: '0',
    top: 'var(--space-l)',
    width: 'var(--touch-target-min)',
    height: 'var(--touch-target-min)',
    color: 'var(--color-text)',
    'text-decoration': 'none',
  }, 'css/title-look.css: .title-back declarations differ from the spec');
});

test('the menu drawer is drawn above the positioned views', () => {
  const site = readFileSync(new URL('css/site.css', WEB), 'utf8');
  const nav = /^\.site-nav \{([^}]*)\}/m.exec(site);
  assert.ok(nav, 'css/site.css: no rule for .site-nav');
  const body = nav[1].replace(/\s+/g, ' ');
  assert.match(body, /position: fixed;/, 'css/site.css: the drawer does not keep its place over the page');
  assert.match(body, /z-index: 1;/, 'css/site.css: the drawer has no z-index, so the Settings and History views cover it');
});

test('the chevron mark fills its link', () => {
  const rule = find('.title-back-mark');
  assert.ok(rule, 'css/title-look.css: no rule selects .title-back-mark');
  assert.deepEqual(declarationsOf(rule), { display: 'block', width: '100%', height: '100%' },
    'css/title-look.css: .title-back-mark declarations differ from the spec');
});

test('the new rules name no literal colour and no raw length', () => {
  const added = RULES.filter((rule) => rule.selector.includes('title-back')
    || rule.selector.includes('#view-settings') || rule.selector.includes('#view-history'));
  assert.equal(added.length, 4, 'css/title-look.css: the back link rules are not all there (expected 4)');
  const problems = [];
  for (const rule of added) {
    for (const [property, value] of Object.entries(declarationsOf(rule))) {
      if (/#[0-9a-fA-F]{3,8}\b|\b(rgb|rgba|hsl|hsla)\(/.test(value)) problems.push(`${property}: ${value}`);
      if (/\b\d+(?:\.\d+)?(?:px|rem|em)\b/.test(value)) problems.push(`${property}: ${value}`);
    }
  }
  assert.deepEqual(problems, [], 'css/title-look.css: a literal colour or raw length in the back link rules');
});

test('the existing title rule keeps its selector and its declarations', () => {
  const rule = RULES.find((r) => r.selector.includes('.view:not(#view-home) > h1'));
  assert.ok(rule, 'css/title-look.css: the existing title rule is missing');
  assert.deepEqual(declarationsOf(rule), {
    'font-family': 'var(--font-display)',
    'text-transform': 'uppercase',
    'font-style': 'italic',
    'font-weight': 'bold',
    'padding-bottom': 'var(--space-s)',
    'margin-bottom': 'var(--space-l)',
    'border-bottom': '1.33px solid var(--color-accent)',
  }, 'css/title-look.css: the existing title rule changed');
});

test('no new rule matches the existing title selector', () => {
  const matches = RULES.filter((r) => r.selector.includes('.view:not(#view-home) > h1'));
  assert.equal(matches.length, 1, 'css/title-look.css: ' + matches.length + ' rules match the existing title selector, expected 1');
});
