import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

// File facts for the look of the Devices page. The rows are plain divs built by devices-view.js:
// a name span, a current marker span, a seen span and two buttons, with no wrapper around the
// buttons. At narrow widths the row needs the flex wrap rule in css/site.css so the text and the
// buttons keep their own groups. The rules are read from the sheet, so a removed rule turns a
// named test red.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');

const SITE = read('css/site.css');

// The rules of a sheet: each selector of a rule with its declarations. Comments are removed
// first, and the selector is the text after the last brace before the declarations.
function rulesOf(css) {
  const flat = css.replace(/\/\*[\s\S]*?\*\//g, '');
  const rules = [];
  for (const chunk of flat.split('}')) {
    const brace = chunk.lastIndexOf('{');
    if (brace < 0) continue;
    rules.push({
      selectors: chunk.slice(0, brace).split(',').map((selector) => selector.trim()),
      body: chunk.slice(brace + 1),
    });
  }
  return rules;
}

// The declarations of every rule that lists the given selector, joined as one text.
function declarationsOf(selector) {
  return rulesOf(SITE)
    .filter((rule) => rule.selectors.includes(selector))
    .map((rule) => rule.body)
    .join('\n');
}

const ROW = '.devices > div > div';

test('css/site.css: the devices row rule declares display: flex', () => {
  const declarations = declarationsOf(ROW);
  assert.ok(declarations.length > 0, 'css/site.css: no rule lists ' + ROW);
  assert.ok(/display:\s*flex/.test(declarations),
    'css/site.css: the ' + ROW + ' rule sets display: flex');
});

test('css/site.css: the devices row rule declares flex-wrap: wrap', () => {
  const declarations = declarationsOf(ROW);
  assert.ok(/flex-wrap:\s*wrap/.test(declarations),
    'css/site.css: the ' + ROW + ' rule sets flex-wrap: wrap');
});
