// The Home shell look pins. The status value cell that holds the accent square and the word, the transcript header
// row that lays the heading and the time apart, and the shell sheet that is linked right after controls.css. The
// markup is read from the page source and the rules from the sheet, so a missing link, a lost wrapper or a literal
// colour turns a named test red.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, existsSync } from 'node:fs';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');

const HTML = read('index.html');
const SHELL = 'css/home-shell-look.css';

// The body of the first rule whose selector list is exactly this selector, or undefined.
function ruleBody(css, selector) {
  const flat = css.replace(/\/\*[\s\S]*?\*\//g, '');
  for (const chunk of flat.split('}')) {
    const brace = chunk.lastIndexOf('{');
    if (brace < 0) continue;
    const selectors = chunk.slice(0, brace).split(',').map((part) => part.trim());
    if (selectors.includes(selector)) return chunk.slice(brace + 1);
  }
  return undefined;
}

test('the Home shell sheet is linked in the head right after controls.css', () => {
  const controls = HTML.indexOf('<link rel="stylesheet" href="css/controls.css">');
  const shell = HTML.indexOf('<link rel="stylesheet" href="css/home-shell-look.css">');
  assert.ok(controls >= 0, 'index.html: links css/controls.css');
  assert.ok(shell >= 0, 'index.html: links css/home-shell-look.css');
  assert.ok(shell > controls, 'index.html: css/home-shell-look.css is not linked after css/controls.css');
});

test('the Server value sits in a status cell with the accent square, as the app value cell holds its dot and word', () => {
  assert.ok(HTML.includes('<span class="status-cell"><span class="status-dash" aria-hidden="true"></span><span class="status-value" id="server-value"></span></span>'),
    'index.html: the Server dash and value are not wrapped in one status-cell span');
});

test('the Last transcript heading sits in a header row, so the time can sit at its right as in the app', () => {
  assert.ok(HTML.includes('<div class="transcript-head"><h2 class="transcript-title">Last transcript</h2><span class="transcript-time" id="last-transcript-time"></span></div>'),
    'index.html: the Last transcript heading and its time are not inside one transcript-head row');
});

test('the shell sheet exists and sets no colour as a literal', () => {
  assert.equal(existsSync(new URL(SHELL, WEB)), true, 'css/home-shell-look.css is missing');
  const css = read(SHELL);
  assert.equal(/#[0-9a-fA-F]{3,8}\b|\brgba?\(|\bhsla?\(/.test(css), false,
    'css/home-shell-look.css: a colour literal is set; every colour must be a var(--...) token');
});

test('the status cell lays the square and the word with the extra small gap of the app value cell', () => {
  const body = ruleBody(read(SHELL), '.status-cell');
  assert.ok(body !== undefined, 'css/home-shell-look.css: no rule for .status-cell');
  assert.match(body, /display\s*:\s*flex/, 'css/home-shell-look.css: .status-cell is not a flex row');
  assert.match(body, /gap\s*:\s*var\(--space-xs\)/, 'css/home-shell-look.css: .status-cell gap is not var(--space-xs)');
});

test('the transcript header row lays the heading and the time apart at its two ends', () => {
  const body = ruleBody(read(SHELL), '.transcript-head');
  assert.ok(body !== undefined, 'css/home-shell-look.css: no rule for .transcript-head');
  assert.match(body, /justify-content\s*:\s*space-between/, 'css/home-shell-look.css: .transcript-head does not space its two ends apart');
});
