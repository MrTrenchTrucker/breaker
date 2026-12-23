// The login keep box is marked autocomplete off, so the browser does not refill it.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const WEB = new URL('../../main/resources/web/', import.meta.url);

test('the login keep input is marked autocomplete off', () => {
  const html = readFileSync(new URL('index.html', WEB), 'utf8');
  const tag = html.match(/<input id="login-keep"[^>]*>/);
  assert.ok(tag !== null, 'index.html: no login-keep input tag');
  assert.match(tag[0], /\sautocomplete="off"/, 'index.html: the login-keep input tag lacks autocomplete="off": ' + tag[0]);
});
