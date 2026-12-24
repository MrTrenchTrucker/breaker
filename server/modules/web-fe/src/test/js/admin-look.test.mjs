import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';
import { mountAdminUsers } from '../../main/resources/web/js/admin-users-view.js';
import { mountAdminTokens } from '../../main/resources/web/js/admin-tokens-view.js';
import { mountAdminStore } from '../../main/resources/web/js/admin-store-view.js';
import { mountAdminUpdates } from '../../main/resources/web/js/admin-updates-view.js';
import { UPDATES_TEXTS } from '../../main/resources/web/js/admin-updates.js';
import { mountAdminService } from '../../main/resources/web/js/admin-service-view.js';
import { mountAdminSettings } from '../../main/resources/web/js/admin-settings-view.js';

// The look of the admin cards inside Settings. The views build their buttons with the global document, so the
// fixture document is installed first. A button's look is read from its class, and the look class must have a base
// rule in css/controls.css that sets a colour token: a pseudo-class rule of the same class does not stand in for it.

globalThis.document = fakeDocument();

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');

const CONTROLS = read('css/controls.css');
const LOOK = ['button-primary', 'button-outline', 'button-danger'];

const ADMIN_VIEWS = [
  'js/admin-users-view.js',
  'js/admin-tokens-view.js',
  'js/admin-store-view.js',
  'js/admin-updates-view.js',
  'js/admin-service-view.js',
  'js/admin-settings-view.js',
];

// The rules of a sheet: each selector with its declarations. Comments are removed first.
function rulesOf(css) {
  const flat = css.replace(/\/\*[\s\S]*?\*\//g, '');
  const rules = [];
  for (const chunk of flat.split('}')) {
    const brace = chunk.lastIndexOf('{');
    if (brace < 0) continue;
    rules.push({
      selectors: chunk.slice(0, brace).split(',').map((selector) => selector.trim()),
      body: chunk.slice(brace + 1),
    });
  }
  return rules;
}

// True when a rule lists exactly this class among its selectors and its declarations set a background from a
// colour token.
function classHasTokenBackground(css, name) {
  return rulesOf(css).some((rule) => rule.selectors.includes('.' + name)
    && /(^|[;\s{])background\s*:\s*var\(--color-/.test(rule.body));
}

const classNamesOf = (element) => element.className.split(' ').filter((name) => name !== '');
const looksOf = (element) => classNamesOf(element).filter((name) => LOOK.includes(name));
const buttons = (root) => walk(root).filter((element) => element.tag === 'button');
const buttonNamed = (root, text) => buttons(root).find((button) => button.textContent === text);

const answer = (body) => async () => ({ status: 200, body });
const down = async () => ({ status: 503, body: null });

async function flush() {
  for (let i = 0; i < 30; i += 1) await Promise.resolve();
}

test('users: Make admin is primary, Remove admin and Reset account are danger, Cancel and Dismiss are outline', () => {
  const root = fakeElement('div');
  mountAdminUsers(root, {
    getToken: () => 'tok',
    onSignedOut() {},
    net: { listUsers: down, setRole: down, resetAccount: down },
  });
  assert.deepEqual(looksOf(buttonNamed(root, 'Make admin')), ['button-primary']);
  assert.deepEqual(looksOf(buttonNamed(root, 'Remove admin')), ['button-danger']);
  assert.deepEqual(looksOf(buttonNamed(root, 'Reset account')), ['button-danger']);
  assert.deepEqual(looksOf(buttonNamed(root, 'Cancel')), ['button-outline']);
  assert.deepEqual(looksOf(buttonNamed(root, 'Dismiss the code')), ['button-outline']);
});

test('users: the confirm button is primary for a grant and danger for a remove or a reset', async () => {
  const root = fakeElement('div');
  mountAdminUsers(root, {
    getToken: () => 'tok',
    onSignedOut() {},
    net: { listUsers: down, setRole: down, resetAccount: down },
  });
  const select = walk(root).find((element) => element.tag === 'select');
  select.value = 'alice';
  const confirmButton = buttonNamed(root, 'Reset this account');
  await buttonNamed(root, 'Make admin').click();
  assert.deepEqual(looksOf(confirmButton), ['button-primary']);
  await buttonNamed(root, 'Remove admin').click();
  assert.deepEqual(looksOf(confirmButton), ['button-danger']);
  await buttonNamed(root, 'Reset account').click();
  assert.deepEqual(looksOf(confirmButton), ['button-danger']);
});

test('agent tokens: Create agent token is primary, each Revoke and the revoke confirm are danger, Cancel and Dismiss are outline', async () => {
  const root = fakeElement('div');
  const view = mountAdminTokens(root, {
    getToken: () => 'tok',
    onSignedOut() {},
    net: { listTokens: down, createToken: down, revokeToken: down },
    format: (x) => String(x),
  });
  view.render.showTokens([{ id: 'a1', name: 'ci', owner_username: 'alice', scope: 'transcribe', expires_text: 'never' }]);
  assert.deepEqual(looksOf(buttonNamed(root, 'Create agent token')), ['button-primary']);
  const revoke = buttonNamed(root, 'Revoke');
  assert.deepEqual(looksOf(revoke), ['button-danger']);
  await revoke.click();
  assert.deepEqual(looksOf(buttonNamed(root, 'Revoke this token')), ['button-danger']);
  assert.deepEqual(looksOf(buttonNamed(root, 'Cancel')), ['button-outline']);
  assert.deepEqual(looksOf(buttonNamed(root, 'Dismiss')), ['button-outline']);
});

test("store: Delete this user's transcriptions, Delete all users' transcriptions and the Delete confirm are danger, Cancel is outline", () => {
  const root = fakeElement('div');
  mountAdminStore(root, {
    getToken: () => 'tok',
    onSignedOut() {},
    net: { clearStore: down },
  });
  assert.deepEqual(looksOf(buttonNamed(root, "Delete this user's transcriptions")), ['button-danger']);
  assert.deepEqual(looksOf(buttonNamed(root, "Delete all users' transcriptions")), ['button-danger']);
  assert.deepEqual(looksOf(buttonNamed(root, 'Delete')), ['button-danger']);
  assert.deepEqual(looksOf(buttonNamed(root, 'Cancel')), ['button-outline']);
});

test('app updates: the check button is a primary button', () => {
  const root = fakeElement('div');
  mountAdminUpdates(root, { net: { getLatest: down }, onSignedOut() {} });
  assert.deepEqual(looksOf(buttonNamed(root, UPDATES_TEXTS.button)), ['button-primary']);
});

test('transcription service: Save is a primary button and Test connection an outline button', () => {
  const root = fakeElement('div');
  mountAdminService(root, {
    getToken: () => 'tok',
    onSignedOut() {},
    net: { getService: down, saveService: down, testService: down },
  }, fakeDocument());
  const form = walk(root).find((element) => element.tag === 'form');
  assert.deepEqual(looksOf(buttonNamed(form, 'Save')), ['button-primary']);
  assert.deepEqual(looksOf(buttonNamed(form, 'Test connection')), ['button-outline']);
});

test('transcription service: the Enabled switch sits in a row beside a visible Enabled label', () => {
  const root = fakeElement('div');
  mountAdminService(root, {
    getToken: () => 'tok',
    onSignedOut() {},
    net: { getService: down, saveService: down, testService: down },
  }, fakeDocument());
  const form = walk(root).find((element) => element.tag === 'form');
  const sw = walk(form).find((element) => element.attributes.role === 'switch');
  assert.ok(sw, 'the enabled control is a switch');
  const label = sw.parent ? sw.parent.children.find((child) => child !== sw && child.textContent === 'Enabled') : undefined;
  assert.ok(label, 'a visible text Enabled sits in the same row as the switch');
});

test('transcription service: a click on the Enabled switch flips the drawn state', async () => {
  const root = fakeElement('div');
  mountAdminService(root, {
    getToken: () => 'tok',
    onSignedOut() {},
    net: { getService: down, saveService: down, testService: down },
  }, fakeDocument());
  const form = walk(root).find((element) => element.tag === 'form');
  const sw = walk(form).find((element) => element.attributes.role === 'switch');
  assert.equal(sw.attributes['aria-checked'], 'false', 'the switch starts off');
  await sw.click();
  assert.equal(sw.attributes['aria-checked'], 'true', 'the first click draws On');
  assert.equal(sw.textContent, 'On');
  await sw.click();
  assert.equal(sw.attributes['aria-checked'], 'false', 'the next click draws Off');
  assert.equal(sw.textContent, 'Off');
});

test('settings: the switches carry the toggle look classes, on and off, that controls.css defines', async () => {
  const root = fakeElement('div');
  mountAdminSettings(root, {
    getToken: () => 'tok',
    onSignedOut() {},
    net: {
      getWrongPwLimit: answer({ enabled: true }),
      setWrongPwLimit: answer({ enabled: true }),
      getRateLimits: answer({ enabled: false }),
      setRateLimits: answer({ enabled: false }),
      getRegistrationOpen: answer({ enabled: true }),
      setRegistrationOpen: answer({ enabled: true }),
    },
  });
  await flush();
  const [on, off] = walk(root).filter((element) => element.attributes.role === 'switch');
  assert.ok(classNamesOf(on).includes('toggle-on'), 'the first switch draws the on look');
  assert.ok(classNamesOf(off).includes('toggle-off'), 'the second switch draws the off look');
  const rules = rulesOf(CONTROLS);
  assert.ok(rules.some((rule) => rule.selectors.includes('.toggle-on')), 'controls.css has a base rule for .toggle-on');
  assert.ok(rules.some((rule) => rule.selectors.includes('.toggle-off')), 'controls.css has a base rule for .toggle-off');
});

test('admin views: every button look class they set has a base rule in controls.css with a colour token background', () => {
  const used = new Set();
  for (const view of ADMIN_VIEWS) {
    for (const match of read(view).matchAll(/\bbutton-[a-z]+\b/g)) used.add(match[0]);
  }
  assert.ok(used.has('button-danger'), 'the scan reads the views: button-danger is set by a view');
  for (const name of used) {
    assert.ok(LOOK.includes(name), `an admin view sets the class ${name}, which is not a controls.css look class`);
    assert.equal(classHasTokenBackground(CONTROLS, name), true,
      `controls.css has no base rule for .${name} with a background from a colour token`);
  }
});

test('admin views: no colour literal in the source, the colours come from the tokens', () => {
  for (const view of ADMIN_VIEWS) {
    assert.doesNotMatch(read(view), /#[0-9A-Fa-f]{3,8}\b|rgba?\(|hsla?\(/, `${view} holds a colour literal`);
  }
});
