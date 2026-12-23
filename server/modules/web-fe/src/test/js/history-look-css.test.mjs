import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

// The sheet of the History rows, read as text. A rule is found by its selector text exactly as the sheet writes it,
// with the comments removed. Every colour comes from a token; the fold clamp is the six lines of the fold rule.

const WEB = new URL('../../main/resources/web/', import.meta.url);
const LOOK = 'css/history-look.css';

function flatCss(css) {
  return css.replace(/\/\*[\s\S]*?\*\//g, '');
}

function bodyOf(css, selector) {
  for (const chunk of flatCss(css).split('}')) {
    const brace = chunk.lastIndexOf('{');
    if (brace < 0) continue;
    if (chunk.slice(0, brace).trim() === selector) return chunk.slice(brace + 1);
  }
  return undefined;
}

const css = readFileSync(new URL(LOOK, WEB), 'utf8');

test('the folded row text is clamped to six lines with an end ellipsis', () => {
  const body = bodyOf(css, '.history > div > .history-row > .history-text.history-text-clamped');
  assert.ok(body !== undefined, 'css/history-look.css: no rule for the clamped row text');
  assert.match(body, /display\s*:\s*-webkit-box\s*;/, 'the clamped text is a line-clamp box');
  assert.match(body, /-webkit-line-clamp\s*:\s*6\s*;/, 'the clamped text shows six lines');
  assert.match(body, /overflow\s*:\s*hidden\s*;/, 'the clamped text hides the lines past the clamp');
});

test('the blank words of a row are drawn in the muted text colour', () => {
  const body = bodyOf(css, '.history > div > .history-row > .history-text.is-blank');
  assert.ok(body !== undefined, 'css/history-look.css: no rule for the blank words');
  assert.match(body, /color\s*:\s*var\(--color-text-muted\)\s*;/, 'the blank words use the muted text token');
});

test('the row lays its buttons out with the space between them shared out', () => {
  const body = bodyOf(css, '.history > div > .history-row');
  assert.ok(body !== undefined, 'css/history-look.css: no rule for the row card');
  assert.match(body, /justify-content\s*:\s*space-between\s*;/, 'the row card spreads its buttons with space between them');
});

test('the row text keeps the line breaks of the transcription', () => {
  const body = bodyOf(css, '.history > div > .history-row > .history-text');
  assert.ok(body !== undefined, 'css/history-look.css: no rule for the row text');
  assert.match(body, /white-space\s*:\s*pre-wrap\s*;/, 'the row text collapses its line breaks');
});

// Three buttons of 93.33px and two 8px gaps need 296px: a 360px page less 32px of page padding and 32px of card
// padding, with the card outline taken out of the padding.
test('the card outline is taken out of the side padding, so three buttons at the floor width fit one line on a 360px page', () => {
  const body = bodyOf(css, '.history > div > .history-row');
  assert.match(body, /padding\s*:\s*var\(--space-l\)\s*;\s*padding-inline\s*:\s*calc\(var\(--space-l\) - var\(--stroke\)\)\s*;/,
    'the side padding of the row card does not give the outline width back');
});

test('the History entry buttons keep the compact floor of 93.33px', () => {
  const body = bodyOf(css, '.history > div > .history-row > button');
  assert.ok(body !== undefined, 'css/history-look.css: no rule for the row buttons');
  assert.match(body, /min-width\s*:\s*93\.33px\s*;/, 'the row buttons take the compact floor');
});

test('the notice box has the surface fill and the accent edge bar', () => {
  const body = bodyOf(css, '.history > div.history-notice');
  assert.ok(body !== undefined, 'css/history-look.css: no rule for the notice box');
  assert.match(body, /background\s*:\s*var\(--color-surface\)\s*;/, 'the notice box fill is the surface token');
  assert.match(body, /border-left\s*:\s*4px solid var\(--color-accent\)\s*;/, 'the notice box has the accent bar down its left edge');
});

test('the notice box keeps a gap above the first row', () => {
  assert.match(bodyOf(css, '.history > div.history-notice'), /margin\s*:\s*0 0 var\(--space-m\)\s*;/, 'the notice box touches the first row');
});

test('control: the sheet uses only tokens for colour, with no colour literal', () => {
  const flat = flatCss(css);
  assert.equal(/#[0-9a-fA-F]{3,8}\b|\brgba?\(|\bhsla?\(/.test(flat), false, 'css/history-look.css holds a colour literal');
});
