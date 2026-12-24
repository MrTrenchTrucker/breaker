import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { mountAdminTokens } from '../../main/resources/web/js/admin-tokens-view.js';
import { ADMIN_TOKENS_TEXTS } from '../../main/resources/web/js/admin-tokens.js';

// The create form of the agent tokens: every box has a visible label tied to it, three of them have a hint, and the
// create click refuses in a set order. The words are written out here, so a changed word turns a test red.

const LABELS = ['Token name', 'Owner', 'What it may do', 'Expires (optional)'];
const IDS = ['token-name', 'token-owner', 'token-scope', 'token-expiry'];
const HINT_IDS = ['token-owner-hint', 'token-scope-hint', 'token-expiry-hint'];
const OWNER_HINT = "What the agent sends lands in this account's History.";
const SCOPE_HINT = 'transcribe: can send audio. admin: can also reset accounts; only for an admin owner.';
const EXPIRY_HINT = 'Empty: it does not expire. Otherwise it works until the end of that day, UTC time.';
const NO_OWNER = 'Choose an owner first.';
const NOW = Date.parse('2030-06-15T12:00:00Z');

// The landed fakes have no setAttribute; `attributes: false` gives an element like theirs.
let withAttributes = true;
let scrolled = [];

function fakeElement(tag) {
  const element = { tag, children: [], listeners: [], textContent: '', value: '', className: '', disabled: false, hidden: false };
  element.appendChild = (child) => { element.children.push(child); return child; };
  element.removeChild = (child) => { element.children = element.children.filter((one) => one !== child); return child; };
  Object.defineProperty(element, 'firstChild', { get: () => element.children[0] ?? null });
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  if (withAttributes) {
    element.attributes = {};
    element.setAttribute = (name, value) => { element.attributes[name] = String(value); };
    element.scrollIntoView = (options) => { scrolled.push([element, options]); };
  }
  element.click = () => Promise.all(element.listeners.filter((entry) => entry.type === 'click').map((entry) => entry.fn()));
  return element;
}

globalThis.document = { createElement: (tag) => fakeElement(tag) };

const flush = async () => { for (let index = 0; index < 30; index += 1) await Promise.resolve(); };

function mount({ listUsers, answers = [], lists = [], token = () => 'tok' } = {}) {
  scrolled = [];
  const creates = [];
  const root = fakeElement('root');
  const net = {
    listTokens: async () => lists.shift() ?? { status: 200, body: [] },
    createToken: async (bearer, request) => { creates.push(request); return answers.shift() ?? { status: 400, body: null }; },
    revokeToken: async () => ({ status: 204, body: null }),
  };
  const deps = { getToken: token, onSignedOut() {}, net, format: (value) => String(value), listUsers, now: () => NOW };
  const mounted = mountAdminTokens(root, deps);
  return { root, creates, ...mounted };
}

const SHEET = new URL('../../main/resources/web/css/admin-tokens-look.css', import.meta.url);
const sheetText = () => readFileSync(SHEET, 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
const rowsOf = (root) => root.children.slice(3, 7);
const labelOf = (row) => row.children[0];
const controlOf = (row) => row.children[1];
const hintsOf = (row) => row.children.filter((child) => child.tag === 'p' && child.textContent !== '' && child.ariaLive === undefined);
const userList = (...names) => async () => ({ status: 200, body: { users: names.map((username) => ({ username })), truncated: false } });

test('each of the four boxes has a visible label with its words', () => {
  const { root } = mount();
  assert.deepEqual(rowsOf(root).map((row) => labelOf(row).tag), ['label', 'label', 'label', 'label']);
  assert.deepEqual(rowsOf(root).map((row) => labelOf(row).textContent), LABELS);
  assert.deepEqual(rowsOf(root).map((row) => labelOf(row).hidden), [false, false, false, false]);
});

test('each label is tied to its own box, and the four ids differ', () => {
  const { root } = mount();
  assert.deepEqual(rowsOf(root).map((row) => controlOf(row).id), IDS);
  assert.deepEqual(rowsOf(root).map((row) => labelOf(row).htmlFor), IDS);
  assert.deepEqual(rowsOf(root).map((row) => controlOf(row).tag), ['input', 'select', 'select', 'input']);
  assert.equal(new Set(rowsOf(root).map((row) => controlOf(row).id)).size, 4);
});

test('owner, scope and expiry each have their own hint and the name has none', () => {
  const { root } = mount();
  const rows = rowsOf(root);
  assert.deepEqual(rows.map((row) => hintsOf(row).map((hint) => hint.textContent)), [[], [OWNER_HINT], [SCOPE_HINT], [EXPIRY_HINT]]);
  for (const row of rows.slice(1)) {
    assert.equal(row.children[2].className, 'service-hint', 'the hint stands directly behind the box');
  }
});

test('the scope hint does not speak of deleting accounts', () => {
  const { root } = mount();
  const words = rowsOf(root)[2].children[2].textContent;
  assert.match(words, /reset accounts/);
  assert.doesNotMatch(words, /delet/i);
});

test('the rows stand at places 3 to 6 and the create button at 7', () => {
  const { root } = mount();
  assert.equal(root.children.length, 9);
  for (const row of rowsOf(root)) assert.equal(row.className, 'form-field service-row admin-tokens-form-row');
  assert.equal(root.children[7].textContent, 'Create agent token');
});

test('the screen-reader name of each box is the words of its visible label', () => {
  const { root } = mount();
  assert.deepEqual(rowsOf(root).map((row) => controlOf(row).ariaLabel), LABELS);
  assert.deepEqual(rowsOf(root).map((row) => controlOf(row).ariaLabel), rowsOf(root).map((row) => labelOf(row).textContent));
});

test('each hint has its own id and its box names it as the description', () => {
  const { root } = mount();
  const rows = rowsOf(root).slice(1);
  assert.deepEqual(rows.map((row) => row.children[2].id), HINT_IDS);
  assert.deepEqual(rows.map((row) => controlOf(row).attributes['aria-describedby']), HINT_IDS);
});

test('the name box, which has no hint, names no description', () => {
  const { root } = mount();
  assert.equal(controlOf(rowsOf(root)[0]).attributes['aria-describedby'], undefined);
});

test('the form is built where elements have no setAttribute', async () => {
  withAttributes = false;
  try {
    const { root } = mount();
    assert.equal(root.children.length, 9);
    await root.children[7].click();
    assert.notEqual(root.children[1].textContent, '');
  } finally {
    withAttributes = true;
  }
});

test('each box keeps the field class, and the scope offers transcribe first', () => {
  const { root } = mount();
  const controls = rowsOf(root).map(controlOf);
  for (const control of controls) assert.match(control.className, /(^| )admin-tokens-field( |$)/);
  assert.equal(controls[3].type, 'date');
  assert.deepEqual(controls[2].children.map((option) => [option.value, option.textContent]),
    [['transcribe', 'transcribe'], ['admin', 'admin']]);
});

test('the owner row holds the note and the typed field behind the hint, and the typed label is tied to it', () => {
  const { root } = mount();
  const children = rowsOf(root)[1].children;
  assert.deepEqual(children.map((child) => child.tag), ['label', 'select', 'p', 'p', 'label', 'input']);
  assert.equal(children[4].htmlFor, children[5].id);
  assert.notEqual(children[5].id, 'token-owner');
});

test('the words of the form are the exported table', async () => {
  const { TOKEN_FORM_WORDS } = await import('../../main/resources/web/js/admin-tokens-form.js');
  assert.equal(Object.isFrozen(TOKEN_FORM_WORDS), true);
  assert.deepEqual({ ...TOKEN_FORM_WORDS }, {
    name: LABELS[0], owner: LABELS[1], scope: LABELS[2], expiry: LABELS[3],
    ownerHint: OWNER_HINT, scopeHint: SCOPE_HINT, expiryHint: EXPIRY_HINT, noOwner: NO_OWNER,
  });
});

test('with a list of users and no owner chosen the click says to choose one and sends nothing', async () => {
  const { root, creates } = mount({ listUsers: userList('alice', 'bob') });
  await flush();
  controlOf(rowsOf(root)[0]).value = 'ci';
  root.children[7].click();
  await flush();
  assert.equal(root.children[1].textContent, NO_OWNER);
  assert.equal(creates.length, 0);
});

test('a blank name is refused before a blank owner when the list is there', async () => {
  const { root, creates } = mount({ listUsers: userList('alice') });
  await flush();
  root.children[7].click();
  await flush();
  assert.equal(root.children[1].textContent, ADMIN_TOKENS_TEXTS.create_name_required);
  assert.equal(creates.length, 0);
});

test('a blank owner is refused before a bad expiry, and a bad expiry sends nothing', async () => {
  const { root, creates } = mount();
  await flush();
  const rows = rowsOf(root);
  controlOf(rows[0]).value = 'ci';
  controlOf(rows[3]).value = '2030-06-14';
  root.children[7].click();
  await flush();
  assert.equal(root.children[1].textContent, ADMIN_TOKENS_TEXTS.create_owner_required);
  rows[1].children[5].value = 'alice';
  root.children[7].click();
  await flush();
  assert.equal(root.children[1].textContent, 'That day is already over in UTC time. Pick a later day, or leave the box empty.');
  assert.equal(root.children[7].disabled, false);
  assert.equal(creates.length, 0);
});

test('the request takes the chosen owner, the scope and the value the expiry box reads', async () => {
  const { root, creates } = mount({ listUsers: userList('alice', 'bob') });
  await flush();
  const rows = rowsOf(root);
  controlOf(rows[0]).value = 'ci';
  controlOf(rows[1]).value = 'bob';
  controlOf(rows[2]).value = 'admin';
  controlOf(rows[3]).value = '2030-06-20';
  root.children[7].click();
  await flush();
  assert.deepEqual(creates, [{ name: 'ci', owner_username: 'bob', scope: 'admin', expires_at: '2030-06-20T23:59:59Z' }]);
});

test('the view reads the users at mount and again on reloadUsers', async () => {
  let reads = 0;
  const list = userList('alice');
  const { reloadUsers } = mount({ listUsers: (token) => { reads += 1; return list(token); } });
  await flush();
  assert.equal(reads, 1);
  await reloadUsers();
  assert.equal(reads, 2);
});

test('the sheet puts label, box and hint of a row under each other over the whole width', () => {
  const sheet = sheetText();
  const blockOf = (selector) => {
    const start = sheet.indexOf(selector + ' {');
    assert.notEqual(start, -1, 'no rule for ' + selector);
    return sheet.slice(start, sheet.indexOf('}', start));
  };
  const row = blockOf('.service-row.admin-tokens-form-row');
  assert.match(row, /flex-direction:\s*column;/);
  assert.match(row, /align-items:\s*stretch;/);
  const field = blockOf('.admin-tokens-form-row > .admin-tokens-field');
  assert.match(field, /flex:\s*0 0 auto;/);
  assert.match(field, /width:\s*100%;/);
  assert.doesNotMatch(sheet, /\.admin-tokens-form-row[^{]*\{[^}]*display:/, 'a display rule would show the hidden typed field');
});

test('the calendar sign of the date box is drawn for a dark page, by the system and by the chosen theme', () => {
  const sheet = sheetText();
  const box = '.admin-tokens-form-row > input\\[type="date"\\] {\\s*color-scheme: dark;';
  assert.match(sheet, new RegExp('@media \\(prefers-color-scheme: dark\\) {\\s*:root:not\\(\\[data-theme="light"\\]\\) ' + box));
  assert.match(sheet, new RegExp(':root\\[data-theme="dark"\\] ' + box));
});

// Fills the boxes a create needs and clicks the button.
async function create(root, { name = 'ci', owner = 'alice', day = '' } = {}) {
  const rows = rowsOf(root);
  controlOf(rows[0]).value = name;
  rows[1].children[5].value = owner;
  controlOf(rows[3]).value = day;
  root.children[7].click();
  await flush();
}
const inView = (root) => scrolled.map(([element, options]) => [root.children.indexOf(element), options.block]);
const MADE = { status: 201, body: { token: 'atk_x' } };

test('a refused click brings the message line into view, and the mount brings nothing', async () => {
  for (const fields of [{ name: '' }, { owner: '' }, { day: '2030-06-14' }]) {
    const { root } = mount();
    await flush();
    assert.deepEqual(inView(root), []);
    await create(root, fields);
    assert.deepEqual(inView(root), [[1, 'nearest']]);
  }
});

test('a made token brings its panel into view, a later error answer the message line', async () => {
  const { root } = mount({ answers: [MADE, { status: 404, body: null }] });
  await flush();
  await create(root);
  assert.deepEqual(inView(root), [[2, 'nearest']]);
  await create(root);
  assert.deepEqual(inView(root), [[2, 'nearest'], [1, 'nearest']]);
  // The token is there although the list can not be read again.
  const unread = mount({ answers: [MADE], lists: [undefined, { status: 503, body: null }] });
  await flush();
  await create(unread.root);
  assert.deepEqual(inView(unread.root), [[2, 'nearest']]);
});

test('a click that ends signed out brings nothing into view', async () => {
  for (const options of [{ answers: [{ status: 401, body: null }] }, { answers: [MADE], lists: [undefined, { status: 401, body: null }] }]) {
    const { root } = mount(options);
    await flush();
    await create(root);
    assert.deepEqual(inView(root), []);
  }
  let bearer = 'tok';
  const { root } = mount({ token: () => bearer });
  await flush();
  bearer = '';
  await create(root);
  assert.deepEqual(inView(root), []);
});

test('the create button stands a large space below the last row of the form', () => {
  const sheet = sheetText();
  assert.match(sheet, /\n\.admin-tokens-form-row \+ button {\s*margin-top: var\(--space-l\);\s*}/);
});
