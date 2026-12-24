// The re-scoped sign-in surface: the sign-in page contains only the normal sign-in, and the small link in the
// login card opens the first-time setup screen. These pins read the served pages and the router, relative to
// this test file, so the assembled tree and the repo tree answer the same.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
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

const USERNAME_TAG = '<input id="login-username" name="username" type="text" autocomplete="username" autocapitalize="off" spellcheck="false" required>';
const PASSWORD_TAG = '<input id="login-password" name="password" type="password" autocomplete="current-password" required>';
// The keep box ships unticked (no checked attribute) and with autocomplete off, so the browser does not refill it.
const KEEP_TAG = '<input id="login-keep" name="keep" type="checkbox" autocomplete="off">';
const RETYPED_KEEP_TAG = '<input id="login-keep" name="keep" type="text" checked>';
const EXTRA_TAG = '<input id="login-extra" name="extra" type="text">';

// The input tags of the login card in document order, each as the markup ships it.
const LOGIN_INPUT_TAGS = [USERNAME_TAG, PASSWORD_TAG, KEEP_TAG];

const inputTags = (html) => html.match(/<input\b[^>]*>/g) || [];

// The attributes of one input tag as a map from name to value; a bare attribute maps to an empty string.
function attributesOf(tag) {
  const body = tag.replace(/^<input\b/, '').replace(/\/?>$/, '');
  return new Map([...body.matchAll(/([a-zA-Z-]+)(?:="([^"]*)")?/g)].map((match) => [match[1], match[2] ?? '']));
}

// The differences between the field tags of a login section and the pinned tags; an empty list means none.
// Select and textarea tags count as fields too, so an added control fails the pin like an added input.
function loginInputProblems(login) {
  const tags = login.match(/<(input|select|textarea)\b[^>]*>/g) || [];
  const problems = [];
  if (tags.length !== LOGIN_INPUT_TAGS.length) problems.push('login card: the input tag count differs from the pinned list');
  LOGIN_INPUT_TAGS.forEach((pinned, index) => {
    if (tags[index] !== pinned) problems.push('login card: input tag differs from its pinned text: ' + pinned);
  });
  return problems;
}

test('index.html: the home sign-in area contains no setup fields', () => {
  const html = read('index.html');
  assert.ok(!html.includes('id="register-card"'), 'index.html: the home contains the register card');
  const login = sectionOf(html, 'login-card');
  assert.ok(login !== null, 'index.html: no login-card section');
  assert.ok(!login.includes('id="register-'), 'index.html: the login card contains a register field');
  assert.ok(!/install code/i.test(login), 'index.html: the login card contains an install code field');
  assert.ok(!login.includes('Create account'), 'index.html: the login card contains the create account button');
  // Each input tag of the login card is compared with its pinned text, so an attribute change fails as well as a count change.
  assert.deepEqual(loginInputProblems(login), [], 'index.html: an input tag of the login card differs from its pinned text');
  assert.notEqual(loginInputProblems(login + EXTRA_TAG).length, 0, 'the input pin passes a login card with an extra input tag');
  assert.notEqual(loginInputProblems(login.replace(KEEP_TAG, RETYPED_KEEP_TAG)).length, 0, 'the input pin passes a login card with the keep box typed as text');
  assert.notEqual(loginInputProblems(login + '<select id="login-role"></select>').length, 0, 'the input pin passes a login card with a select');
  assert.notEqual(loginInputProblems(login + '<textarea id="login-note"></textarea>').length, 0, 'the input pin passes a login card with a textarea');
});

test('index.html: the keep box in the login card is an unticked checkbox with its own label', () => {
  // The default is unticked: the box must carry no checked attribute.
  const login = sectionOf(read('index.html'), 'login-card');
  assert.ok(login !== null, 'index.html: no login-card section');
  const attrs = attributesOf(inputTags(login)[2] || '');
  assert.equal(attrs.get('id'), 'login-keep', 'index.html: the keep box has no login-keep id');
  assert.equal(attrs.get('type'), 'checkbox', 'index.html: the keep box is not a checkbox');
  assert.equal(attrs.has('checked'), false, 'index.html: the keep box is ticked by default');
  assert.ok(login.includes('<label for="login-keep">Keep me signed in</label>'), 'index.html: the keep box has no label reading Keep me signed in');
});

test('index.html: a stray input in the login card is caught by the field pin', () => {
  const login = sectionOf(read('index.html'), 'login-card');
  assert.ok(login !== null, 'index.html: no login-card section');
  assert.deepEqual(loginInputProblems(login + EXTRA_TAG), ['login card: the input tag count differs from the pinned list'], 'the field pin does not report the extra input tag');
  const retyped = login.replace(KEEP_TAG, RETYPED_KEEP_TAG);
  assert.notEqual(retyped, login, 'the keep box tag is not in the login card');
  assert.deepEqual(loginInputProblems(retyped), ['login card: input tag differs from its pinned text: ' + KEEP_TAG], 'the field pin does not report the keep box typed as text');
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

// The server asks for no code, so a page, a message or a comment that names one would send the owner looking for it.
// The folders are listed, not typed here, so a served file that is added later is read as well.
test('no page, script or sheet of the website names an install code', () => {
  const served = (folder) => readdirSync(new URL(folder, WEB)).filter((name) => /\.(js|css)$/.test(name)).map((name) => folder + name);
  const names = ['index.html', 'signin.html', ...served('js/'), ...served('css/')];
  assert.ok(names.length > 100, 'the website folders were not read');
  assert.deepEqual(names.filter((name) => /install[\s_-]*code/i.test(read(name))), [], 'a served file names an install code');
});
