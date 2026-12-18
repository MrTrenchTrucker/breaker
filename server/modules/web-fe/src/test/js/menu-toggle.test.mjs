import test from 'node:test';
import assert from 'node:assert/strict';
import { mountMenu } from '../../main/resources/web/js/menu-toggle.js';

// A fake element: a class set, attributes, listeners and focus. Enough for the menu to wire itself.
function fakeElement(tag) {
  const classes = new Set();
  const attributes = {};
  return {
    tag,
    listeners: [],
    focused: false,
    classList: {
      add(name) { classes.add(name); },
      remove(name) { classes.delete(name); },
      contains(name) { return classes.has(name); },
    },
    setAttribute(name, value) { attributes[name] = String(value); },
    getAttribute(name) { return Object.hasOwn(attributes, name) ? attributes[name] : null; },
    addEventListener(type, fn) { this.listeners.push({ type, fn }); },
    focus() { this.focused = true; },
    closest(selector) { return selector === 'a' && this.tag === 'a' ? this : null; },
  };
}

// A document that records the key listeners the menu adds to it.
function fakeDocument() {
  return { listeners: [], addEventListener(type, fn) { this.listeners.push({ type, fn }); } };
}

// Runs every listener of a type on an owner, with the event a browser would pass.
function fire(owner, type, event = {}) {
  const full = { target: owner, ...event };
  for (const listener of owner.listeners) if (listener.type === type) listener.fn(full);
  return full;
}

// The button starts with the markup's aria-expanded value, as index.html sets it.
function setup() {
  const button = fakeElement('button');
  const nav = fakeElement('nav');
  const doc = fakeDocument();
  button.setAttribute('aria-expanded', 'false');
  const menu = mountMenu({ button, nav, document: doc });
  return { button, nav, doc, menu };
}

const OPEN = 'site-nav-open';

test('menu-toggle: the button opens and closes the panel and flips aria-expanded', () => {
  const { button, nav } = setup();
  assert.equal(button.getAttribute('aria-expanded'), 'false', 'menu-toggle: the button reports closed on mount');
  assert.equal(nav.classList.contains(OPEN), false, 'menu-toggle: the panel starts closed');
  fire(button, 'click');
  assert.equal(nav.classList.contains(OPEN), true, 'menu-toggle: the first click opens the panel');
  assert.equal(button.getAttribute('aria-expanded'), 'true', 'menu-toggle: an open panel reports aria-expanded true');
  fire(button, 'click');
  assert.equal(nav.classList.contains(OPEN), false, 'menu-toggle: the second click closes the panel');
  assert.equal(button.getAttribute('aria-expanded'), 'false', 'menu-toggle: a closed panel reports aria-expanded false');
});

test('menu-toggle: a click on a link inside the nav closes an open panel', () => {
  const { button, nav } = setup();
  fire(button, 'click');
  fire(nav, 'click', { target: fakeElement('a') });
  assert.equal(nav.classList.contains(OPEN), false, 'menu-toggle: a link click closes the panel');
  assert.equal(button.getAttribute('aria-expanded'), 'false', 'menu-toggle: a link click sets aria-expanded false');
});

test('menu-toggle: a click inside the nav that is not on a link leaves the panel open', () => {
  const { button, nav } = setup();
  fire(button, 'click');
  fire(nav, 'click', { target: fakeElement('span') });
  assert.equal(nav.classList.contains(OPEN), true, 'menu-toggle: a non-link click keeps the panel open');
});

test('menu-toggle: Escape closes an open panel and returns focus to the button', () => {
  const { button, nav, doc } = setup();
  fire(button, 'click');
  fire(doc, 'keydown', { key: 'Escape' });
  assert.equal(nav.classList.contains(OPEN), false, 'menu-toggle: Escape closes the panel');
  assert.equal(button.focused, true, 'menu-toggle: Escape moves focus to the button');
  assert.equal(button.getAttribute('aria-expanded'), 'false', 'menu-toggle: Escape sets aria-expanded false');
});

test('menu-toggle: Escape while the panel is closed does nothing', () => {
  const { button, nav, doc } = setup();
  fire(doc, 'keydown', { key: 'Escape' });
  assert.equal(nav.classList.contains(OPEN), false, 'menu-toggle: a closed panel stays closed on Escape');
  assert.equal(button.focused, false, 'menu-toggle: Escape on a closed panel does not move focus');
  assert.equal(button.getAttribute('aria-expanded'), 'false', 'menu-toggle: aria-expanded stays false on Escape');
});

test('menu-toggle: keys other than Escape leave an open panel open', () => {
  const { button, nav, doc } = setup();
  fire(button, 'click');
  fire(doc, 'keydown', { key: 'Enter' });
  assert.equal(nav.classList.contains(OPEN), true, 'menu-toggle: Enter does not close the panel');
  assert.equal(button.focused, false, 'menu-toggle: Enter does not move focus');
});

test('menu-toggle: open, close and isOpen set and report the same state the button does', () => {
  const { button, nav, menu } = setup();
  menu.open();
  assert.equal(menu.isOpen(), true, 'menu-toggle: isOpen reports true after open()');
  assert.equal(nav.classList.contains(OPEN), true, 'menu-toggle: open() adds the panel class');
  assert.equal(button.getAttribute('aria-expanded'), 'true', 'menu-toggle: open() sets aria-expanded true');
  menu.close();
  assert.equal(menu.isOpen(), false, 'menu-toggle: isOpen reports false after close()');
  assert.equal(nav.classList.contains(OPEN), false, 'menu-toggle: close() removes the panel class');
  assert.equal(button.getAttribute('aria-expanded'), 'false', 'menu-toggle: close() sets aria-expanded false');
});
