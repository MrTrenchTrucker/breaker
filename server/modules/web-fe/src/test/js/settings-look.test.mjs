import test from 'node:test';
import assert from 'node:assert/strict';
import { mountSettings } from '../../main/resources/web/js/settings-view.js';
import { mountPasswordChange } from '../../main/resources/web/js/password-change-view.js';
import { fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';

// The Settings theme buttons and the password change submit, drawn by the real view code. A look is read from the
// class of a button. The theme buttons add and remove their classes through classList, so the fixture element gets
// a class list backed by its className.

const LOOKS = ['button-primary', 'button-outline', 'button-danger'];

function classNamesOf(element) {
  return element.className.split(' ').filter((name) => name !== '');
}

function withClassList(element) {
  const store = (names) => { element.className = [...new Set(names)].join(' '); };
  element.classList = {
    add(name) { store([...classNamesOf(element), name]); },
    remove(name) { store(classNamesOf(element).filter((item) => item !== name)); },
    contains(name) { return classNamesOf(element).includes(name); },
  };
  return element;
}

const doc = {
  ...fakeDocument(),
  createElement: (tag) => withClassList(fakeElement(tag)),
};
globalThis.document = doc;

const looksOf = (button) => classNamesOf(button).filter((name) => LOOKS.includes(name));

function themeButtons(root) {
  return walk(root).filter((element) => element.tag === 'button' && classNamesOf(element).includes('theme-btn'));
}

test('settings: the theme buttons are outline buttons, and the theme in use is the primary one at start', () => {
  const root = fakeElement('section');
  mountSettings(root, { setTheme() {}, document: doc, initial: null });
  const buttons = themeButtons(root);
  assert.equal(buttons.length, 3, 'System, Light and Dark');
  assert.deepEqual(buttons.map(looksOf), [['button-primary'], ['button-outline'], ['button-outline']]);
});

test('settings: a theme click moves the primary look to the chosen theme', () => {
  const root = fakeElement('section');
  mountSettings(root, { setTheme() {}, document: doc, initial: null });
  const [system, light, dark] = themeButtons(root);
  dark.click();
  assert.deepEqual(looksOf(system), ['button-outline']);
  assert.deepEqual(looksOf(light), ['button-outline']);
  assert.deepEqual(looksOf(dark), ['button-primary']);
});

test('password change: the submit button is a primary button', () => {
  const root = fakeElement('section');
  mountPasswordChange(root, { run: async () => 'changed', onDone() {} });
  const buttons = walk(root).filter((element) => element.tag === 'button');
  assert.equal(buttons.length, 1, 'the form has only the submit button');
  assert.equal(buttons[0].className, 'button-primary');
});
