import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';

const __dirname = dirname(fileURLToPath(import.meta.url));
const CSS_PATH = resolve(__dirname, '../../main/resources/web/css/signin.css');
const HTML_PATH = resolve(__dirname, '../../main/resources/web/signin.html');

// The innermost rules of a sheet, each with its selectors and its declarations. An @media block is read through
// the rules it holds.
function rulesOf(css) {
  const bare = css.replace(/\/\*[\s\S]*?\*\//g, '');
  const rules = [];
  for (const match of bare.matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
    const selectors = match[1].split(',').map((selector) => selector.trim());
    const declarations = match[2].split(';').map((text) => text.trim()).filter((text) => text !== '').map((text) => {
      const colon = text.indexOf(':');
      return { property: text.slice(0, colon).trim(), value: text.slice(colon + 1).trim() };
    });
    rules.push({ selectors, declarations });
  }
  return rules;
}

test('signin.css: the sign-in submit is full width and keeps the touch-target height from the rule scoped to the sign-in form', () => {
  const html = readFileSync(HTML_PATH, 'utf8');
  assert.match(html, /<main class="signin">[\s\S]*id="signin-submit"/, 'signin.html: the submit sits in main.signin');
  const rule = rulesOf(readFileSync(CSS_PATH, 'utf8')).find((candidate) => candidate.selectors.includes('.signin button'));
  assert.ok(rule, 'signin.css: no rule for .signin button');
  assert.ok(rule.declarations.some((d) => d.property === 'width' && d.value === '100%'), 'signin.css: .signin button has width 100%');
  assert.ok(rule.declarations.some((d) => d.property === 'min-height' && d.value === 'var(--touch-target-min)'), 'signin.css: .signin button has min-height var(--touch-target-min)');
});

test('signin.css: no rule gives a button or a text field a colour, a border or a shadow', () => {
  const banned = ['background', 'background-color', 'color', 'border', 'border-color', 'border-width', 'box-shadow', 'outline', 'font'];
  for (const rule of rulesOf(readFileSync(CSS_PATH, 'utf8'))) {
    if (!rule.selectors.some((selector) => /(^|[\s>])(button|input)\b/.test(selector))) continue;
    for (const declaration of rule.declarations) {
      assert.ok(!banned.includes(declaration.property), `signin.css: ${rule.selectors.join(', ')} sets ${declaration.property}`);
    }
  }
});

test('signin.css: no rule restyles a button state (hover, pressed, focus, disabled or busy)', () => {
  const stateRule = rulesOf(readFileSync(CSS_PATH, 'utf8')).find((rule) => rule.selectors.some((selector) => /button(\S*:(hover|active|focus-visible|disabled)|\.is-busy)/.test(selector)));
  assert.equal(stateRule, undefined, `signin.css: a button state rule is present: ${stateRule ? stateRule.selectors.join(', ') : ''}`);
});

test('the sign-in logo width is a clamp from eleven to sixteen rem', () => {
  const rule = rulesOf(readFileSync(CSS_PATH, 'utf8')).find((candidate) => candidate.selectors.includes('.signin-logo'));
  assert.ok(rule, 'signin.css: no rule for .signin-logo');
  assert.ok(rule.declarations.some((d) => d.property === 'width' && d.value === 'clamp(11rem, 55vw, 16rem)'), 'signin.css: .signin-logo width is clamp(11rem, 55vw, 16rem)');
});
