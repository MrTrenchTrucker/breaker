import test from 'node:test';
import assert from 'node:assert/strict';
import { mountRegister, VIEW_TEXTS } from '../../main/resources/web/js/register-view.js';

const HINT = 'Required for the first account on a new server. Ask the server owner if you do not have it.';
const HINT_ID = 'register-install-code-hint';

// A plain element holding the members the view writes: text, attributes, children and listeners.
function fakeElement(tag) {
  const element = {
    tag, children: [], listeners: [], labels: {}, text: '', value: '', disabled: false, hidden: false, required: true, type: '', parent: null,
  };
  Object.defineProperty(element, 'textContent', {
    enumerable: true,
    get() { return element.text; },
    set(next) { element.text = next; },
  });
  element.appendChild = (child) => { child.parent = element; element.children.push(child); return child; };
  element.setAttribute = (name, value) => { element.labels[name] = value; };
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  return element;
}

globalThis.document = { createElement: (tag) => fakeElement(tag) };

// Every element under a root, depth first, the root included.
function walk(element) {
  return [element, ...element.children.flatMap(walk)];
}

function mount(options = {}) {
  const root = fakeElement('root');
  const view = mountRegister(root, {
    register: { run: async () => ({ ok: false, code: 'network', message: 'x' }) },
    onRegistered: () => {},
    installCodeField: options.installCodeField,
  });
  return { root, ...view };
}

test('the install code label reads as needed for the first account, on a real label element', () => {
  const view = mount();
  const label = view.installCode.parent.children[0];
  assert.equal(label.tag, 'label', 'register-view: the install code label is a label element');
  assert.equal(label.text, 'Install code (needed for the first account)', 'register-view: the install code label text');
  assert.equal(label.text, VIEW_TEXTS.install_code_label, 'register-view: the view text matches the label');
});

test('the hint paragraph sits under the install code box and names the box through aria-describedby', () => {
  const view = mount();
  const block = view.installCode.parent;
  const hint = block.children[2];
  assert.equal(block.children.length, 3, 'register-view: the install code block holds the label, the box and the hint');
  assert.equal(hint.tag, 'p', 'register-view: the hint is a paragraph');
  assert.equal(hint.className, 'note', 'register-view: the hint carries the note class');
  assert.equal(hint.text, HINT, 'register-view: the hint text is the expected sentence');
  assert.equal(VIEW_TEXTS.install_code_hint, HINT, 'register-view: the view text holds the hint');
  assert.equal(hint.id, HINT_ID, 'register-view: the hint has the id the box names');
  assert.equal(view.installCode.labels['aria-describedby'], HINT_ID, 'register-view: the box names the hint id');
});

test('with the install code box left out, no hint paragraph is built', () => {
  const view = mount({ installCodeField: false });
  const paragraphs = walk(view.root).filter((element) => element.tag === 'p');
  assert.deepEqual(paragraphs, [], 'register-view: no hint without the install code box');
});

test('with the install code box in place, exactly the hint paragraph is built', () => {
  const view = mount();
  const paragraphs = walk(view.root).filter((element) => element.tag === 'p');
  assert.equal(paragraphs.length, 1, 'register-view: the hint paragraph count with the install code box');
});
