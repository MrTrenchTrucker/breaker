import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

// The look of the menu drawer. The rules are read from css/site.css and the markup from index.html, so a
// deleted rule, a wrong panel width or a drawer colour that is not a token turns a named test red.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');

const CSS = read('css/site.css');
const HTML = read('index.html');

// The rules of a sheet: each selector with its declarations. Comments are removed first.
function rulesOf(css) {
  const flat = css.replace(/\/\*[\s\S]*?\*\//g, '');
  const rules = [];
  for (const chunk of flat.split('}')) {
    const brace = chunk.lastIndexOf('{');
    if (brace < 0) continue;
    rules.push({
      selectors: chunk.substring(0, brace).split(',').map((selector) => selector.trim()),
      body: chunk.substring(brace + 1),
    });
  }
  return rules;
}

// The classes that belong to the drawer, so a drawer rule is found by its class.
const DRAWER = ['nav-dim', 'nav-panel', 'nav-head', 'nav-art', 'nav-word', 'nav-rule', 'nav-items', 'nav-row', 'nav-divider'];

test('the menu button has no hide rule at any width', () => {
  const hidden = rulesOf(CSS).filter((rule) => rule.selectors.includes('.menu-button') && /display:\s*none/.test(rule.body));
  assert.equal(hidden.length, 0, 'the menu button has a display none rule');
});

test('the drawer panel is 266.667 units wide', () => {
  const panel = rulesOf(CSS).find((rule) => rule.selectors.includes('.nav-panel'));
  assert.ok(panel, 'the drawer panel has no rule');
  assert.match(panel.body, /width:\s*min\(266\.667 \* var\(--u, 1px\),\s*85vw\)/, 'the drawer panel width is not min(266.667 * var(--u, 1px), 85vw)');
});

test('every drawer color is a token', () => {
  const drawerRules = rulesOf(CSS).filter((rule) => rule.selectors.some((selector) => DRAWER.some((name) => selector.includes('.' + name))));
  assert.ok(drawerRules.length > 0, 'the stylesheet has no drawer rule');
  for (const rule of drawerRules) {
    const colors = rule.body.match(/(?:background|color|border-color)\s*:\s*([^;]+)/g) || [];
    for (const decl of colors) {
      const value = decl.substring(decl.indexOf(':') + 1).trim();
      if (value === 'transparent' || value === 'none') continue;
      assert.match(value, /var\(--/, 'the drawer color ' + value + ' is not a token');
    }
  }
});
