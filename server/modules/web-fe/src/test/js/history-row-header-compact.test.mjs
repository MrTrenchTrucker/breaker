import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

// File facts for the order inside a History row and the size of its buttons. The app draws the header (the time at
// the left, the source tag at the right end) above the transcription text, with the buttons last (HistoryScreen.kt),
// and passes the compact flag to the row buttons (TranscriptCard.kt). The page reaches the same order with the CSS
// order of the flex items, so the DOM keeps its child order, and the row buttons take the small padding of the tokens.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');
const LOOK = 'css/history-look.css';

// The sheet text with its comments removed.
function flatCss(css) {
  return css.replace(/\/\*[\s\S]*?\*\//g, '');
}

// The body of the rule whose selector list is exactly this selector text, or undefined.
function bodyOf(css, selector) {
  const flat = flatCss(css);
  for (const chunk of flat.split('}')) {
    const brace = chunk.lastIndexOf('{');
    if (brace < 0) continue;
    if (chunk.slice(0, brace).trim() === selector) return chunk.slice(brace + 1);
  }
  return undefined;
}

// The number of the order declaration in a rule body, or undefined. The match starts at a word boundary, so the
// border declaration does not count as an order.
function orderOf(body) {
  if (body === undefined) return undefined;
  const match = /(?:^|[\s;])order\s*:\s*(-?\d+)\s*;/.exec(body);
  return match === null ? undefined : Number(match[1]);
}

test('css/history-look.css puts the row time and the source tag above the row text', () => {
  const css = read(LOOK);
  const text = orderOf(bodyOf(css, '.history > div > .history-row > .history-text'));
  const time = orderOf(bodyOf(css, '.history > div > .history-row > .history-time'));
  const tag = orderOf(bodyOf(css, '.history > div > .history-row > .source-tag'));
  assert.ok(text !== undefined, 'css/history-look.css: the row text has no order declaration');
  assert.ok(time !== undefined, 'css/history-look.css: the row time has no order declaration');
  assert.ok(tag !== undefined, 'css/history-look.css: the source tag has no order declaration');
  assert.ok(time < text, 'the row time comes before the row text');
  assert.ok(tag < text, 'the source tag comes before the row text');
});

test('css/history-look.css puts the row buttons and the confirm block after the row text', () => {
  const css = read(LOOK);
  const text = orderOf(bodyOf(css, '.history > div > .history-row > .history-text'));
  const buttons = orderOf(bodyOf(css, '.history > div > .history-row > button'));
  const actions = orderOf(bodyOf(css, '.history > div > .history-row > .actions'));
  assert.ok(text !== undefined, 'css/history-look.css: the row text has no order declaration');
  assert.ok(buttons !== undefined, 'css/history-look.css: the row buttons have no order declaration');
  assert.ok(actions !== undefined, 'css/history-look.css: the row confirm block has no order declaration');
  assert.ok(text < buttons, 'the row buttons come after the row text');
  assert.ok(text < actions, 'the row confirm block comes after the row text');
});

test('css/history-look.css gives the row buttons the compact padding: the small vertical gap and the medium side gap', () => {
  const body = bodyOf(read(LOOK), '.history > div > .history-row > button');
  assert.ok(body !== undefined, 'css/history-look.css: no rule for the row buttons');
  assert.match(body, /padding\s*:\s*var\(--space-xs\) var\(--space-m\)\s*;/, 'the row buttons pad with the xs and m spacing tokens');
});
