import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';

const __dirname = dirname(fileURLToPath(import.meta.url));
const HTML_PATH = resolve(__dirname, '../../main/resources/web/signin.html');

function stylesheetLinks(html) {
  return [...html.matchAll(/<link rel="stylesheet" href="([^"]+)">/g)].map((match) => match[1]);
}

test('signin.html: links css/tokens.css, then css/controls.css, then css/signin.css', () => {
  const html = readFileSync(HTML_PATH, 'utf8');
  assert.deepEqual(stylesheetLinks(html), ['css/tokens.css', 'css/controls.css', 'css/signin.css']);
});

test('signin.html: does not link css/site.css, whose desktop body grid would change the sign-in layout', () => {
  const html = readFileSync(HTML_PATH, 'utf8');
  assert.ok(!stylesheetLinks(html).includes('css/site.css'), 'signin.html: links css/site.css');
});

test('signin.html: the sign-in submit has the button and button-primary classes', () => {
  const html = readFileSync(HTML_PATH, 'utf8');
  const tag = html.match(/<button id="signin-submit"[^>]*>/);
  assert.ok(tag, 'signin.html: no button with id signin-submit');
  assert.match(tag[0], /class="button button-primary"/, 'signin.html: signin-submit has class button button-primary');
});

test('signin.html: has no site header or navigation, so the menu is not mounted on this page', () => {
  const html = readFileSync(HTML_PATH, 'utf8');
  assert.ok(!html.includes('class="site-header"'), 'signin.html: has a site header');
  assert.ok(!html.includes('id="nav-menu"'), 'signin.html: has a menu button');
});
