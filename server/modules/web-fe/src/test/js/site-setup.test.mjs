// The re-scoped sign-in surface: the sign-in page contains only the normal sign-in, and the small link in the
// login card opens the first-time setup screen. These pins read the served pages and the router, relative to
// this test file, so the assembled tree and the repo tree answer the same.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { ROUTES, hashFor, parseHash, resolve } from '../../main/resources/web/js/web-router.js';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (name) => readFileSync(new URL(name, WEB), 'utf8');

const LINK_TEXT = 'First time on this server? Set up the admin account';

// One section of a page, from its opening tag to its first closing tag.
function sectionOf(html, id) {
  const start = html.indexOf('<section id="' + id + '"');
  if (start < 0) return null;
  const end = html.indexOf('</section>', start);
  return end < 0 ? null : html.substring(start, end + '</section>'.length);
}

const fields = (html) => [...html.matchAll(/<(input|select|textarea)\b/g)].map((match) => match[1]).sort();

test('index.html: the home sign-in area contains no setup fields', () => {
  const html = read('index.html');
  assert.ok(!html.includes('id="register-card"'), 'index.html: the home contains the register card');
  const login = sectionOf(html, 'login-card');
  assert.ok(login !== null, 'index.html: no login-card section');
  assert.ok(!login.includes('id="register-'), 'index.html: the login card contains a register field');
  assert.ok(!/install code/i.test(login), 'index.html: the login card contains an install code field');
  assert.ok(!login.includes('Create account'), 'index.html: the login card contains the create account button');
  assert.deepEqual(fields(login), ['input', 'input'], 'index.html: the login card does not contain exactly the two sign-in fields');
});

test('index.html: the login card contains the first-time setup link', () => {
  const login = sectionOf(read('index.html'), 'login-card');
  assert.ok(login !== null, 'index.html: no login-card section');
  assert.ok(login.includes('<a href="#setup">' + LINK_TEXT + '</a>'), 'index.html: the login card contains no first-time setup link');
});

test('index.html: the setup screen contains the register root under its own heading', () => {
  const html = read('index.html');
  const setup = sectionOf(html, 'view-setup');
  assert.ok(setup !== null, 'index.html: no view-setup section');
  assert.ok(setup.startsWith('<section id="view-setup" class="view" hidden>'), 'index.html: the setup screen does not start hidden');
  assert.ok(setup.includes('<h1>Set up the admin account</h1>'), 'index.html: the setup screen has no heading');
  assert.ok(setup.includes('id="register-root"'), 'index.html: the setup screen contains no register root');
});

test('index.html: every register field id sits inside the setup screen', () => {
  const html = read('index.html');
  const setup = sectionOf(html, 'view-setup') || '';
  const all = (html.match(/id="register-[a-z-]*"/g) || []).sort();
  const inside = (setup.match(/id="register-[a-z-]*"/g) || []).sort();
  assert.ok(all.length > 0, 'index.html: the page contains no register root');
  assert.deepEqual(all, inside, 'index.html: a register field sits outside the setup screen');
});

test('signin.html: the app hand-off sign-in page contains no setup fields', () => {
  const html = read('signin.html');
  assert.ok(!html.includes('id="register-'), 'signin.html: contains a register field');
  assert.ok(!/install code/i.test(html), 'signin.html: contains an install code field');
  assert.ok(!html.includes('Create account'), 'signin.html: contains the create account button');
  assert.deepEqual(fields(html), ['input', 'input'], 'signin.html: does not contain exactly the two sign-in fields');
});

test('the router opens the setup screen for signed-out and signed-in visitors', () => {
  assert.equal(ROUTES.setup, 'any');
  assert.equal(parseHash('#setup'), 'setup');
  assert.equal(resolve('#setup', { signedIn: false }), 'setup');
  assert.equal(resolve('#setup', { signedIn: true }), 'setup');
  assert.equal(resolve('#setup', {}), 'setup');
  assert.equal(hashFor('setup'), '#setup');
});
