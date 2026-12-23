import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';

const __dirname = dirname(fileURLToPath(import.meta.url));
const CSS_PATH = resolve(__dirname, '../../main/resources/web/css/signin.css');

// The innermost rules of a sheet, each with its selectors and its declarations.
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

function valueIn(selector, property) {
  const rule = rulesOf(readFileSync(CSS_PATH, 'utf8')).find((candidate) => candidate.selectors.includes(selector));
  assert.ok(rule, `signin.css: no rule for ${selector}`);
  const declaration = rule.declarations.find((d) => d.property === property);
  assert.ok(declaration, `signin.css: ${selector} sets no ${property}`);
  return declaration.value;
}

// The app draws each auth field caption as a body type label (AuthHostView.kt, TypeRole.BODY), so the web caption is body weight.
test('signin.css: the field caption is set in body weight, 400', () => {
  assert.equal(valueIn('.field label', 'font-weight'), '400', 'signin.css: .field label font-weight is 400');
});
