// The Home hint under the microphone. The hint is read from the page source as text: it must be the
// sentence the page can keep, and it must not promise a clipboard write that the page never makes.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const HTML = readFileSync(new URL('index.html', WEB), 'utf8');

const HINT = 'Tap to talk, tap again to send. Copy the words when they show up.';

// The text of the paragraph that carries the Home hint.
function homeHint() {
  const match = HTML.match(/<p class="tap-hint">([^<]*)<\/p>/);
  assert.ok(match, 'index.html: the Home hint paragraph with class tap-hint is missing');
  return match[1];
}

test('the Home hint under the mic reads the tap and copy steps', () => {
  assert.equal(homeHint(), HINT, 'index.html: the Home hint text is not the expected sentence');
});

test('the Home hint does not mention the clipboard, because the page never writes to it', () => {
  assert.equal(/clipboard/i.test(homeHint()), false, 'index.html: the Home hint mentions the clipboard');
});
