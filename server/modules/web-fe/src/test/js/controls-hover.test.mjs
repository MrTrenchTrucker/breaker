import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

// The hover look of the outlined and the danger buttons. A hover rule names the look class with :hover,
// carries the disabled guard so the disabled look wins, sets its face from a colour token, and leaves the
// button unmoved: the rule body holds no transform.

const CSS_PATH = new URL('../../main/resources/web/css/controls.css', import.meta.url);
const CONTROLS = readFileSync(CSS_PATH, 'utf8');

// The innermost rules of a sheet, each with its selectors and its declarations. Comments are removed first,
// and a declaration is read as a property and a value pair.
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

const GUARD = ':not(:disabled):not([aria-disabled="true"])';

// The hover rule for a look class: the rule whose selector list names the class with :hover and ends in the
// disabled guard.
function hoverRuleOf(css, name) {
  return rulesOf(css).find((rule) => rule.selectors.includes('.' + name + ':hover' + GUARD));
}

test('controls.css: the outline hover rule carries the disabled guard, a colour token face and no transform', () => {
  const rule = hoverRuleOf(CONTROLS, 'button-outline');
  assert.ok(rule, `controls.css: no hover rule for .button-outline ending in ${GUARD}`);
  const background = rule.declarations.find((declaration) => declaration.property === 'background');
  assert.ok(background, 'controls.css: the outline hover rule sets a background');
  assert.match(background.value, /var\(--color-/, 'controls.css: the outline hover background comes from a colour token');
  assert.ok(!rule.declarations.some((declaration) => declaration.property === 'transform'),
    'controls.css: the outline hover rule sets no transform');
});

test('controls.css: the danger hover rule carries the disabled guard, a colour token face and no transform', () => {
  const rule = hoverRuleOf(CONTROLS, 'button-danger');
  assert.ok(rule, `controls.css: no hover rule for .button-danger ending in ${GUARD}`);
  const background = rule.declarations.find((declaration) => declaration.property === 'background');
  assert.ok(background, 'controls.css: the danger hover rule sets a background');
  assert.match(background.value, /var\(--color-/, 'controls.css: the danger hover background comes from a colour token');
  assert.ok(!rule.declarations.some((declaration) => declaration.property === 'transform'),
    'controls.css: the danger hover rule sets no transform');
});
