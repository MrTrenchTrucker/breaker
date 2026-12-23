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
    closest(selector) { return selector.split(',').map((part) => part.trim()).includes(this.tag) ? this : null; },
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

// The drawer behaviour the app's drawer has: a tap on the dim closes it, a tap outside the panel closes it and
// returns focus to the button, and opening moves focus into the panel.

test('the dim tap closes an open panel', () => {
  const { button, nav } = setup();
  fire(button, 'click');
  assert.equal(nav.classList.contains(OPEN), true, 'the panel is open before the dim tap');
  const dim = fakeElement('div');
  dim.classList.add('nav-dim');
  fire(nav, 'click', { target: dim });
  assert.equal(nav.classList.contains(OPEN), false, 'the dim tap closes the panel');
});

test('the outside tap closes the panel and returns focus to the button', () => {
  const { button, nav, doc } = setup();
  fire(button, 'click');
  assert.equal(nav.classList.contains(OPEN), true, 'the panel is open before the outside tap');
  const outside = fakeElement('div');
  fire(doc, 'click', { target: outside });
  assert.equal(nav.classList.contains(OPEN), false, 'the outside tap closes the panel');
  assert.equal(button.focused, true, 'the outside tap returns focus to the button');
});

test('opening moves focus into the drawer and closing returns it to the button', () => {
  const button = fakeElement('button');
  const nav = fakeElement('nav');
  const link = fakeElement('a');
  nav.querySelector = () => link;
  const doc = fakeDocument();
  button.setAttribute('aria-expanded', 'false');
  const menu = mountMenu({ button, nav, document: doc });
  menu.open();
  assert.equal(link.focused, true, 'opening moves focus into the drawer');
  menu.close();
  assert.equal(button.focused, true, 'closing returns focus to the button');
});

test('the drawer rows that have no page show the notice and close the drawer', () => {
  const button = fakeElement('button');
  const nav = fakeElement('nav');
  const doc = fakeDocument();
  button.setAttribute('aria-expanded', 'false');
  const row = fakeElement('button');
  let notice = '';
  const menu = mountMenu({ button, nav, document: doc, rows: [row], onRow: () => { notice = 'Not available yet.'; } });
  menu.open();
  assert.equal(nav.classList.contains(OPEN), true, 'the drawer is open before the row tap');
  fire(row, 'click');
  assert.equal(nav.classList.contains(OPEN), false, 'the row tap closes the drawer');
  assert.equal(notice, 'Not available yet.', 'the row tap shows the notice');
});

// A drawer row: a link or a button, hidden when the attribute is set.
function fakeRow(tag, hidden) {
  const row = fakeElement(tag);
  if (hidden) row.setAttribute('hidden', '');
  return row;
}

// A drawer nav holding its rows in markup order. Its querySelector follows the selector it is given, as a browser
// does: a part that ends in :not([hidden]) skips the rows with the hidden attribute, a bare tag name does not.
function fakeDrawer(rows) {
  const nav = fakeElement('nav');
  nav.querySelector = (selector) => {
    const parts = selector.split(',').map((part) => part.trim());
    const row = rows.find((candidate) => parts.some((part) => part.split(':')[0] === candidate.tag
      && (!part.includes(':not([hidden])') || candidate.getAttribute('hidden') === null)));
    return row === undefined ? null : row;
  };
  return nav;
}

test('opening focuses the first visible drawer row, not a hidden one', () => {
  const button = fakeElement('button');
  const history = fakeRow('a', true);
  const settings = fakeRow('a', true);
  const how = fakeRow('button', false);
  const nav = fakeDrawer([history, settings, how]);
  button.setAttribute('aria-expanded', 'false');
  const menu = mountMenu({ button, nav, document: fakeDocument() });
  menu.open();
  assert.equal(history.focused, false, 'opening does not focus the hidden History row');
  assert.equal(how.focused, true, 'opening focuses the first visible drawer row');
});

test('a tap on the sign out row closes an open drawer', () => {
  const { button, nav } = setup();
  fire(button, 'click');
  assert.equal(nav.classList.contains(OPEN), true, 'the drawer is open before the sign out tap');
  fire(nav, 'click', { target: fakeElement('button') });
  assert.equal(nav.classList.contains(OPEN), false, 'a tap on the sign out row closes the drawer');
});

// Runs the click listeners from the target up through its parent links, the way a browser bubbles a click.
function bubble(target, type) {
  for (let node = target; node; node = node.parent) {
    for (const listener of node.listeners) if (listener.type === type) listener.fn({ target });
  }
}

test('a tap on a bar inside the menu button opens the drawer and leaves it open', () => {
  const button = fakeElement('button');
  const nav = fakeElement('nav');
  const doc = fakeDocument();
  const bar = fakeElement('span');
  bar.parent = button;
  button.parent = doc;
  button.contains = (node) => {
    for (let current = node; current; current = current.parent) if (current === button) return true;
    return false;
  };
  button.setAttribute('aria-expanded', 'false');
  mountMenu({ button, nav, document: doc });
  bubble(bar, 'click');
  assert.equal(nav.classList.contains(OPEN), true, 'a tap on a bar inside the menu button leaves the drawer open');
  assert.equal(button.getAttribute('aria-expanded'), 'true', 'a tap on a bar inside the menu button reports aria-expanded true');
});
