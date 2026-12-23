import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

// File facts for the Devices row layout. The app draws a device row as a vertical stack: the name,
// then the last seen line, then the action. The web row is a plain div in css/site.css that sets a
// flex row with wrap. css/devices-look.css must turn that row into a column with no wrap and the
// small spacing token. The rules are read from the sheet, so a removed declaration turns a named
// test red.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');

const LOOK = read('css/devices-look.css');

// The rules of a sheet: each selector of a rule with its declarations. Comments are removed first.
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

// The declarations of every rule in the look sheet that lists the given selector, joined as one text.
function declarationsOf(selector) {
  return rulesOf(LOOK)
    .filter((rule) => rule.selectors.includes(selector))
    .map((rule) => rule.body)
    .join('\n');
}

const ROW = '.devices > div > div';

test('css/devices-look.css: the devices row stacks its parts in one column', () => {
  const declarations = declarationsOf(ROW);
  assert.ok(declarations.length > 0, 'css/devices-look.css: no rule lists ' + ROW);
  assert.ok(/flex-direction:\s*column/.test(declarations),
    'css/devices-look.css: the ' + ROW + ' rule sets flex-direction: column');
});

test('css/devices-look.css: the devices row turns off the site wrap rule', () => {
  const declarations = declarationsOf(ROW);
  assert.ok(/flex-wrap:\s*nowrap/.test(declarations),
    'css/devices-look.css: the ' + ROW + ' rule sets flex-wrap: nowrap');
});

test('css/devices-look.css: the devices row spaces its parts with the small token', () => {
  const declarations = declarationsOf(ROW);
  assert.ok(/row-gap:\s*var\(--space-s\)/.test(declarations),
    'css/devices-look.css: the ' + ROW + ' rule sets row-gap: var(--space-s)');
});
