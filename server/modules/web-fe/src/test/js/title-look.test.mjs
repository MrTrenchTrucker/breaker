import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';

// The page titles take the app's title look (TitleBar.kt, DisplayText.kt): the display face, in capitals, in bold
// italic, with the accent rule under the title bar. The rules live in css/title-look.css, which index.html and
// signin.html link once, after css/controls.css.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const SHEET = 'css/title-look.css';
const css = existsSync(new URL(SHEET, WEB)) ? readFileSync(new URL(SHEET, WEB), 'utf8') : '';
const bare = css.replace(/\/\*[\s\S]*?\*\//g, '');

const RULES = [...bare.matchAll(/([^{}]+)\{([^{}]*)\}/g)].map((m) => ({
  selector: m[1].trim().replace(/\s+/g, ' '),
  body: m[2],
}));

const VIEW_TITLE = '.view:not(#view-home) > h1';
const SIGNIN_TITLE = 'h1.signin-title';

function declarationsOf(rule) {
  const out = {};
  for (const text of rule.body.split(';')) {
    const colon = text.indexOf(':');
    if (colon < 0) continue;
    out[text.slice(0, colon).trim()] = text.slice(colon + 1).replace(/\s+/g, ' ').trim();
  }
  return out;
}

const titleRule = RULES.find((rule) => rule.selector.includes(VIEW_TITLE));
const ALL = RULES.flatMap((rule) => Object.entries(declarationsOf(rule)).map(([property, value]) => ({ property, value })));

test('the title sheet exists in css/', () => {
  assert.ok(existsSync(new URL(SHEET, WEB)), 'css/title-look.css is missing');
});

test('the title sheet selects the view titles and the sign-in title', () => {
  assert.ok(titleRule, `css/title-look.css: no rule selects ${VIEW_TITLE}`);
  assert.ok(RULES.some((rule) => rule.selector.includes(SIGNIN_TITLE)),
    `css/title-look.css: no rule selects ${SIGNIN_TITLE}`);
});

test('the view title rule sets the display face, capitals and bold italic', () => {
  assert.ok(titleRule, `css/title-look.css: no rule selects ${VIEW_TITLE}`);
  const decl = declarationsOf(titleRule);
  assert.equal(decl['font-family'], 'var(--font-display)', 'the title face is not var(--font-display)');
  assert.equal(decl['text-transform'], 'uppercase', 'the title is not set in capitals');
  assert.equal(decl['font-style'], 'italic', 'the title is not italic');
  assert.ok(['bold', '700'].includes(decl['font-weight']), 'the title is not bold');
});

test('the view title rule draws the accent rule under the title in the accent colour token', () => {
  assert.ok(titleRule, `css/title-look.css: no rule selects ${VIEW_TITLE}`);
  assert.equal(declarationsOf(titleRule)['border-bottom'], '1.33px solid var(--color-accent)',
    'the title rule does not draw the 1.33px accent rule in var(--color-accent)');
});

test('index.html links the title sheet once, after css/controls.css', () => {
  const page = 'index.html';
  const html = readFileSync(new URL(page, WEB), 'utf8');
  const link = 'href="css/title-look.css"';
  const count = html.split(link).length - 1;
  assert.equal(count, 1, `${page}: links css/title-look.css ${count} times, not once`);
  const controls = html.indexOf('href="css/controls.css"');
  assert.ok(controls >= 0, `${page}: links css/controls.css`);
  assert.ok(html.indexOf(link) > controls, `${page}: links css/title-look.css before css/controls.css`);
});

test('the title sheet names no literal colour: no hex, functional colour or colour word', () => {
  const problems = [];
  const NAMED = /\b(?:black|white|red|green|blue|gray|grey|silver|yellow|orange|purple|navy|teal|maroon|lime|aqua|fuchsia|olive|pink|brown)\b/;
  for (const { property, value } of ALL) {
    if (/#|rgba?\(|hsla?\(/.test(value) || NAMED.test(value)) problems.push(`${property}: ${value}`);
  }
  assert.deepEqual(problems, [], 'raw colours in css/title-look.css');
});

test('the title sheet writes no raw length except the 1.33px accent rule', () => {
  const problems = [];
  for (const { property, value } of ALL) {
    if (!/\d(?:\.\d+)?(?:px|rem|em)\b/.test(value)) continue;
    if (property === 'border-bottom' && value === '1.33px solid var(--color-accent)') continue;
    problems.push(`${property}: ${value}`);
  }
  assert.deepEqual(problems, [], 'raw lengths in css/title-look.css');
});
