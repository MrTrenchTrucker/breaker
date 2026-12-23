import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { mountRegister } from '../../main/resources/web/js/register-view.js';

// The register face takes the create-account look of the app: its own form class, a status line class
// that the look sheet styles, and captions drawn in the muted text token. The sheet is linked once, after
// the controls sheet, so the button and field looks from the controls sheet apply first.

const WEB = new URL('../../main/resources/web/', import.meta.url);

// A minimal page: elements are plain records, and textContent and className are plain fields.
globalThis.document = {
  createElement(tag) {
    return {
      tag,
      children: [],
      className: '',
      textContent: '',
      attributes: {},
      listeners: [],
      value: '',
      disabled: false,
      type: '',
      id: '',
      htmlFor: '',
      required: true,
      appendChild(child) {
        this.children.push(child);
        return child;
      },
      setAttribute(name, value) {
        this.attributes[name] = String(value);
      },
      addEventListener(type, fn) {
        this.listeners.push({ type, fn });
      },
    };
  },
};

test('the register form and its status line carry the look classes', () => {
  const root = globalThis.document.createElement('div');
  const view = mountRegister(root, { register: { run: async () => ({ ok: false, message: 'x' }) } });
  assert.equal(view.form.className, 'register-form');
  assert.equal(view.message.className, 'register-status');
});

test('the register look sheet exists and is linked once, after the controls sheet', () => {
  assert.equal(existsSync(new URL('css/register-look.css', WEB)), true, 'css/register-look.css is missing');
  const html = readFileSync(new URL('index.html', WEB), 'utf8');
  const link = '<link rel="stylesheet" href="css/register-look.css">';
  const controls = '<link rel="stylesheet" href="css/controls.css">';
  assert.equal(html.split(link).length - 1, 1, 'register-look.css must be linked exactly once');
  assert.ok(html.indexOf(link) > html.indexOf(controls), 'register-look.css must come after controls.css');
});

test('the register look sheet draws the captions in the muted text token', () => {
  const sheet = new URL('css/register-look.css', WEB);
  const css = existsSync(sheet) ? readFileSync(sheet, 'utf8') : '';
  const rule = /\.register-form \.field label\s*\{([^}]*)\}/.exec(css);
  assert.ok(rule, 'a .register-form .field label rule must exist');
  assert.match(rule[1], /color:\s*var\(--color-text-muted\)/);
});
