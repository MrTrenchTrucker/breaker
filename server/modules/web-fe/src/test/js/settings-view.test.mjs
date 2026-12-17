import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { mountSettings, SETTINGS_MESSAGES } from '../../main/resources/web/js/settings-view.js';

function makeRoot() {
  const nodes = new Map();
  let idCounter = 0;
  function newId() { return 'id-' + (++idCounter); }
  const root = {
    _children: [],
    appendChild(child) {
      this._children.push(child);
      child._parent = this;
    },
    querySelector(sel) {
      if (sel.startsWith('#')) {
        const id = sel.slice(1);
        function find(n) {
          if (n.id === id) return n;
          for (const c of n._children || []) { const r = find(c); if (r) return r; }
          return null;
        }
        return find(this);
      }
      if (sel.startsWith('.')) {
        const cls = sel.slice(1);
        function find(n) {
          if (n.classList && n.classList.contains(cls)) return n;
          for (const c of n._children || []) { const r = find(c); if (r) return r; }
          return null;
        }
        return find(this);
      }
      // Tag selector (e.g., 'fieldset', 'legend')
      function findByTag(n) {
        if (n.tag === sel) return n;
        for (const c of n._children || []) { const r = findByTag(c); if (r) return r; }
        return null;
      }
      return findByTag(this);
    },
    querySelectorAll(sel) {
      const out = [];
      if (sel.startsWith('.')) {
        const cls = sel.slice(1);
        function find(n) {
          if (n.classList && n.classList.contains(cls)) out.push(n);
          for (const c of n._children || []) find(c);
        }
        find(this);
      }
      return out;
    },
    get textContent() {
      return this._children.map(c => c.textContent).join('');
    },
    set textContent(v) {
      this._children = [{ _type: 'text', _text: v, get textContent() { return this._text; } }];
    },
    _type: 'root',
  };
  return root;
}

function makeElement(tag) {
  const el = {
    tag,
    id: '',
    classList: { _set: new Set(), add(c) { this._set.add(c); }, remove(c) { this._set.delete(c); }, contains(c) { return this._set.has(c); } },
    _children: [],
    _attributes: new Map(),
    _eventListeners: new Map(),
    _type: 'element',
    setAttribute(name, value) { this._attributes.set(name, value); },
    getAttribute(name) { return this._attributes.get(name) ?? null; },
    removeAttribute(name) { this._attributes.delete(name); },
    appendChild(child) { this._children.push(child); child._parent = this; },
    addEventListener(type, listener) {
      if (!this._eventListeners.has(type)) this._eventListeners.set(type, []);
      this._eventListeners.get(type).push(listener);
    },
    removeEventListener(type, listener) {
      if (this._eventListeners.has(type)) {
        const arr = this._eventListeners.get(type);
        const idx = arr.indexOf(listener);
        if (idx >= 0) arr.splice(idx, 1);
      }
    },
    click() {
      if (this._eventListeners.has('click')) {
        for (const listener of this._eventListeners.get('click')) {
          listener({ type: 'click', target: this });
        }
      }
    },
    querySelector(sel) {
      if (sel.startsWith('.')) {
        const cls = sel.slice(1);
        function find(n) { if (n.classList && n.classList.contains(cls)) return n; for (const c of n._children || []) { const r = find(c); if (r) return r; } return null; }
        return find(this);
      }
      // Tag selector (e.g., 'legend', 'p')
      function findByTag(n) {
        if (n.tag === sel) return n;
        for (const c of n._children || []) { const r = findByTag(c); if (r) return r; }
        return null;
      }
      return findByTag(this);
    },
    querySelectorAll(sel) {
      const out = [];
      if (sel.startsWith('.')) {
        const cls = sel.slice(1);
        function find(n) { if (n.classList && n.classList.contains(cls)) out.push(n); for (const c of n._children || []) find(c); }
        find(this);
      }
      return out;
    },
    get textContent() { return this._children.map(c => c.textContent).join(''); },
    set textContent(v) { this._children = [{ _type: 'text', _text: v, get textContent() { return this._text; } }]; },
  };
  return el;
}

function makeDocument() {
  const doc = {
    createElement(tag) { return makeElement(tag); },
    createTextNode(text) { return { _type: 'text', _text: text, get textContent() { return this._text; } }; },
    _type: 'document',
  };
  return doc;
}

test('mountSettings builds a fieldset with the appearance heading', () => {
  const root = makeRoot();
  const setTheme = (v) => {};
  const doc = makeDocument();
  mountSettings(root, { setTheme, document: doc });
  const fs = root.querySelector('fieldset');
  assert.ok(fs, 'fieldset exists');
  const legend = fs.querySelector('legend');
  assert.ok(legend, 'legend exists');
  assert.equal(legend.textContent, SETTINGS_MESSAGES.appearance);
});

test('mountSettings builds three buttons in order: System, Light, Dark', () => {
  const root = makeRoot();
  const setTheme = (v) => {};
  const doc = makeDocument();
  mountSettings(root, { setTheme, document: doc });
  const btns = root.querySelectorAll('.theme-btn');
  assert.equal(btns.length, 3, 'three theme buttons');
  assert.equal(btns[0].textContent.trim(), SETTINGS_MESSAGES.system);
  assert.equal(btns[1].textContent.trim(), SETTINGS_MESSAGES.light);
  assert.equal(btns[2].textContent.trim(), SETTINGS_MESSAGES.dark);
});

test('buttons have aria-pressed reflecting current choice (System pressed at start)', () => {
  const root = makeRoot();
  const setTheme = (v) => {};
  const doc = makeDocument();
  mountSettings(root, { setTheme, document: doc });
  const btns = root.querySelectorAll('.theme-btn');
  assert.equal(btns[0].getAttribute('aria-pressed'), 'true', 'System pressed at start');
  assert.equal(btns[1].getAttribute('aria-pressed'), 'false', 'Light not pressed at start');
  assert.equal(btns[2].getAttribute('aria-pressed'), 'false', 'Dark not pressed at start');
});

test('a mount with the page already dark presses Dark, not System', () => {
  for (const [initial, pressed] of [['dark', 2], ['light', 1], [null, 0], ['sepia', 0]]) {
    const root = makeRoot();
    mountSettings(root, { setTheme: (v) => {}, document: makeDocument(), initial });
    const btns = root.querySelectorAll('.theme-btn');
    assert.deepEqual(btns.map((b) => b.getAttribute('aria-pressed')), [0, 1, 2].map((i) => (i === pressed ? 'true' : 'false')), 'initial ' + initial);
  }
});

test('clicking System button calls setTheme(null) and updates pressed state', () => {
  const calls = [];
  const root = makeRoot();
  const setTheme = (v) => { calls.push(v); };
  const doc = makeDocument();
  mountSettings(root, { setTheme, document: doc });
  const btns = root.querySelectorAll('.theme-btn');
  // Click System (already pressed, should do nothing if same logic applies - but first click after render)
  // Actually the initial state is System, so clicking System again should be a no-op
  // Let's click Light first
  btns[1].click();
  assert.deepEqual(calls, ['light']);
  assert.equal(btns[0].getAttribute('aria-pressed'), 'false');
  assert.equal(btns[1].getAttribute('aria-pressed'), 'true');
  assert.equal(btns[2].getAttribute('aria-pressed'), 'false');
  // Click Light again - no extra call
  btns[1].click();
  assert.deepEqual(calls, ['light']);
  // Click Dark
  btns[2].click();
  assert.deepEqual(calls, ['light', 'dark']);
  assert.equal(btns[0].getAttribute('aria-pressed'), 'false');
  assert.equal(btns[1].getAttribute('aria-pressed'), 'false');
  assert.equal(btns[2].getAttribute('aria-pressed'), 'true');
  // Click System
  btns[0].click();
  assert.deepEqual(calls, ['light', 'dark', null]);
  assert.equal(btns[0].getAttribute('aria-pressed'), 'true');
  assert.equal(btns[1].getAttribute('aria-pressed'), 'false');
  assert.equal(btns[2].getAttribute('aria-pressed'), 'false');
});

test('help text is set via textContent and matches SETTINGS_MESSAGES.help', () => {
  const root = makeRoot();
  const setTheme = (v) => {};
  const doc = makeDocument();
  mountSettings(root, { setTheme, document: doc });
  const help = root.querySelector('.help-text');
  assert.ok(help, 'help element exists');
  assert.equal(help.textContent, SETTINGS_MESSAGES.help);
});

test('settings-view.js contains no forbidden tokens', () => {
  const source = readFileSync(new URL('../../main/resources/web/js/settings-view.js', import.meta.url), 'utf8');
  for (const token of ['innerHTML', 'outerHTML', 'insertAdjacentHTML', 'localStorage', 'sessionStorage', 'document.cookie', 'document.documentElement', 'window.confirm', 'console.']) {
    assert.equal(source.includes(token), false, 'forbidden token present: ' + token);
  }
});

test('mountSettings never touches document.documentElement', () => {
  const root = makeRoot();
  const setTheme = (v) => {};
  let docTouched = false;
  const doc = makeDocument();
  const origCreate = doc.createElement.bind(doc);
  doc.createElement = (tag) => { if (tag === 'html' || tag === 'documentElement') docTouched = true; return origCreate(tag); };
  let rootRead = false;
  Object.defineProperty(doc, 'documentElement', { get() { rootRead = true; return null; } });
  mountSettings(root, { setTheme, document: doc });
  assert.equal(docTouched, false, 'an html element was created');
  assert.equal(rootRead, false, 'document.documentElement was read');
  assert.equal(root._children.length, 1, 'the view did not mount exactly one element into its root');
  assert.equal(root._children[0].tag, 'fieldset', 'the mounted element is not the settings fieldset');

  // Controls: the same two probes see a create and a read that do happen, so the checks above can go red.
  let controlCreate = false;
  let controlRead = false;
  const control = makeDocument();
  const origControlCreate = control.createElement.bind(control);
  control.createElement = (tag) => { if (tag === 'html') controlCreate = true; return origControlCreate(tag); };
  Object.defineProperty(control, 'documentElement', { get() { controlRead = true; return null; } });
  control.createElement('html');
  void control.documentElement;
  assert.equal(controlCreate, true, 'the control create was not seen');
  assert.equal(controlRead, true, 'the control read was not seen');
});
