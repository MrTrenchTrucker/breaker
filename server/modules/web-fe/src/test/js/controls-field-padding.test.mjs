import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';

const __dirname = dirname(fileURLToPath(import.meta.url));
const CONTROLS_PATH = resolve(__dirname, '../../main/resources/web/css/controls.css');
const SIGNIN_PATH = resolve(__dirname, '../../main/resources/web/css/signin.css');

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

test('controls.css: the text-field rule takes its padding from the space-s token on all four sides', () => {
  const rule = rulesOf(readFileSync(CONTROLS_PATH, 'utf8')).find((candidate) => candidate.selectors.includes('input[type="text"]'));
  assert.ok(rule, 'controls.css: no text-field rule');
  const padding = rule.declarations.filter((d) => d.property === 'padding');
  assert.equal(padding.length, 1, 'controls.css: the text-field rule sets padding exactly once');
  assert.equal(padding[0].value, 'var(--space-s)', `controls.css: text-field padding is ${padding[0].value}, expected var(--space-s) on all four sides`);
  const sides = rule.declarations.filter((d) => /^padding-/.test(d.property));
  assert.deepEqual(sides.map((d) => d.property), [], 'controls.css: the text-field rule sets a single padding side');
});

test('signin.css: no rule sets padding on an input', () => {
  for (const rule of rulesOf(readFileSync(SIGNIN_PATH, 'utf8'))) {
    if (!rule.selectors.some((selector) => /(^|[\s>])input\b/.test(selector))) continue;
    const padded = rule.declarations.filter((d) => /^padding(-|$)/.test(d.property));
    assert.deepEqual(padded.map((d) => d.property), [], `signin.css: ${rule.selectors.join(', ')} sets padding`);
  }
});
