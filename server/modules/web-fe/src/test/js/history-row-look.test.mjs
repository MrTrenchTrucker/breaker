import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';

// File facts for the look of the History rows. Each saved transcription is one outlined card on the surface fill, as
// the app's History screen draws it (TranscriptCard.kt: the accent outline, the surface fill and the padding and gap
// of the tokens). The rules live in css/history-look.css, which the page links after css/controls.css, and every
// colour, size and gap in that sheet comes from a token.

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

test('the History page links css/history-look.css after css/controls.css', () => {
  const html = read('index.html');
  const controls = html.indexOf('href="css/controls.css"');
  const look = html.indexOf('href="css/history-look.css"');
  assert.ok(controls >= 0, 'index.html: links css/controls.css');
  assert.ok(look > controls, 'index.html: links css/history-look.css once, right after css/controls.css');
  assert.equal(html.split('href="css/history-look.css"').length - 1, 1, 'index.html: css/history-look.css is linked exactly once');
});

test('css/history-look.css exists and draws each row as an accent-outlined card on the surface fill', () => {
  assert.ok(existsSync(new URL(LOOK, WEB)), 'css/history-look.css is missing');
  const body = bodyOf(read(LOOK), '.history > div > .history-row');
  assert.ok(body !== undefined, 'css/history-look.css: no rule for the row card .history > div > .history-row');
  assert.match(body, /border\s*:\s*var\(--stroke\) solid var\(--color-accent\)/, 'the row card is outlined in the accent colour token');
  assert.match(body, /background\s*:\s*var\(--color-surface\)/, 'the row card fill is the surface colour token');
  assert.match(body, /padding\s*:\s*var\(--space-l\)/, 'the row card pads with the large spacing token');
});

test('css/history-look.css lays a row out as text on the first line and the time and actions after it', () => {
  assert.ok(existsSync(new URL(LOOK, WEB)), 'css/history-look.css is missing');
  const css = read(LOOK);
  const row = bodyOf(css, '.history > div > .history-row');
  assert.ok(row !== undefined, 'css/history-look.css: the row card rule is missing');
  assert.match(row, /display\s*:\s*flex/, 'the row card is a flex box');
  assert.match(row, /flex-wrap\s*:\s*wrap/, 'the row card wraps so the text takes its own line');
  const text = bodyOf(css, '.history > div > .history-row > .history-text');
  assert.ok(text !== undefined, 'css/history-look.css: no rule for the row text .history-text');
  assert.match(text, /flex-basis\s*:\s*100%/, 'the row text takes the full first line');
  const time = bodyOf(css, '.history > div > .history-row > .history-time');
  assert.ok(time !== undefined, 'css/history-look.css: no rule for the row time .history-time');
  assert.match(time, /font-family\s*:\s*var\(--font-mono\)/, 'the row time is set in the mono font token');
  assert.match(time, /color\s*:\s*var\(--color-text-muted\)/, 'the row time is muted text');
});

test('the row and message classes are set by the History view source', () => {
  const view = read('js/transcriptions-view.js');
  assert.match(view, /rowEl\.className = 'history-row';/, 'js/transcriptions-view.js: the row element sets the class history-row');
  assert.match(view, /time\.className = 'history-time';/, 'js/transcriptions-view.js: the time span sets the class history-time');
  assert.match(view, /text\.className = 'history-text';/, 'js/transcriptions-view.js: the text span sets the class history-text');
});

test('css/history-look.css uses only tokens for colour: no colour literal and no inline style', () => {
  assert.ok(existsSync(new URL(LOOK, WEB)), 'css/history-look.css is missing');
  const css = flatCss(read(LOOK));
  assert.equal(/#[0-9a-fA-F]{3,8}\b|\brgba?\(|\bhsla?\(/.test(css), false, 'css/history-look.css holds a colour literal');
  assert.equal(/style\s*=/.test(read('js/transcriptions-view.js')), false, 'js/transcriptions-view.js sets no inline style');
});
