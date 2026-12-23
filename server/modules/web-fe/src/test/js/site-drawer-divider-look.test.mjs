import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

// The look of the drawer divider against the app's trim hairline. The app draws the line under each text row of the
// drawer as one device pixel in the trim colour (TextRowView.kt, onDraw), so the website divider is one pixel of the
// trim token and has no height of its own. The rules are read from css/site.css and the markup from index.html.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');

// The declarations of every rule whose selector list names exactly the given selector, comments removed.
function declarationsOf(css, selector) {
  const flat = css.replace(/\/\*[\s\S]*?\*\//g, '');
  const out = {};
  for (const chunk of flat.split('}')) {
    const brace = chunk.lastIndexOf('{');
    if (brace < 0) continue;
    const selectors = chunk.substring(0, brace).split('{').pop().split(',').map((text) => text.trim());
    if (!selectors.includes(selector)) continue;
    for (const text of chunk.substring(brace + 1).split(';')) {
      const colon = text.indexOf(':');
      if (colon < 0) continue;
      out[text.substring(0, colon).trim()] = text.substring(colon + 1).replace(/\s+/g, ' ').trim();
    }
  }
  return out;
}

const CSS = read('css/site.css');
const HTML = read('index.html');
const divider = declarationsOf(CSS, '.nav-divider');

test('the drawer divider draws one pixel of the trim colour, as the app draws its row hairline', () => {
  assert.equal(divider['border-top'], '1px solid var(--color-trim)',
    'css/site.css: .nav-divider does not draw a 1px trim line (border-top: 1px solid var(--color-trim))');
});

test('the drawer divider has no height of its own, so its top border is the whole line', () => {
  assert.equal(divider.height, '0', 'css/site.css: .nav-divider height is not 0');
});

test('the drawer divider takes no text colour and no 0.67px bar', () => {
  assert.equal(divider.background, undefined, 'css/site.css: .nav-divider draws a background bar in place of the trim line');
  assert.notEqual(divider.height, '0.67px', 'css/site.css: .nav-divider keeps the 0.67px height');
});

test('the drawer divider keeps its group margin and stays an aria-hidden line in the reading order', () => {
  assert.equal(divider.margin, '0 var(--space-l)', 'css/site.css: .nav-divider margin is not 0 var(--space-l)');
  assert.ok(HTML.includes('<div class="nav-divider" aria-hidden="true"></div>'),
    'index.html: .nav-divider is not an empty aria-hidden div');
});
