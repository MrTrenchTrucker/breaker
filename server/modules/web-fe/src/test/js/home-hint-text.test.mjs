// The Home hint under the microphone. The hint is read from the page source as text: it must be the
// sentence the page can keep, and it must not promise a clipboard write that the page never makes.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const HTML = readFileSync(new URL('index.html', WEB), 'utf8');

const HINT = 'Your words show up below, ready to copy.';

// The text of the line under the Tap to talk heading.
function homeHint() {
  const match = HTML.match(/<p class="talk-line" id="talk-line">([^<]*)<\/p>/);
  assert.ok(match, 'index.html: the line with the id talk-line is missing');
  return match[1];
}

test('the Home hint under the mic says where the words show up', () => {
  assert.equal(homeHint(), HINT, 'index.html: the Home hint text is not the expected sentence');
});

test('the Home hint does not mention the clipboard, because the page never writes to it', () => {
  assert.equal(/clipboard/i.test(homeHint()), false, 'index.html: the Home hint mentions the clipboard');
});
