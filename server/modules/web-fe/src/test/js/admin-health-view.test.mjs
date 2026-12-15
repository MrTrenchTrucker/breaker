import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { mountAdminHealth } from '../../main/resources/web/js/admin-health-view.js';
import { HEALTH_TEXTS } from '../../main/resources/web/js/admin-health.js';

const HOSTILE = '<img src=x onerror=alert(1)>';

// The page this view mounts into installs a minimal document. The view builds
// its own line with document.createElement and never looks anything up by
// id and never touches window.
globalThis.document = {
  createElement(tag) {
    return fakeElement(tag);
  },
};

// A plain element: textContent records every write, the markup setters throw,
// so a view that writes markup fails the test that drives it.
function fakeElement(tag) {
  const element = {
    tag,
    children: [],
    writes: [],
    text: '',
  };
  Object.defineProperty(element, 'textContent', {
    enumerable: true,
    get() { return element.text; },
    set(next) {
      element.writes.push(next);
      element.text = next;
    },
  });
  Object.defineProperty(element, 'innerHTML', {
    get: () => '',
    set: () => { throw new Error('innerHTML was set'); },
  });
  Object.defineProperty(element, 'outerHTML', {
    get: () => '',
    set: () => { throw new Error('outerHTML was set'); },
  });
  element.insertAdjacentHTML = () => { throw new Error('insertAdjacentHTML was called'); };
  element.appendChild = (child) => { element.children.push(child); return child; };
  return element;
}

// A fake health-calls object that answers with the given result.
function netOf(answer) {
  const calls = [];
  return {
    calls,
    getHealth: async (token) => {
      calls.push({ op: 'getHealth', token });
      return answer;
    },
  };
}

async function flush() {
  for (let i = 0; i < 30; i += 1) await Promise.resolve();
}

function mount(options = {}) {
  const net = options.net ?? netOf({ status: 200, body: { status: 'ok', git_tag: 'v1.2.3' } });
  const root = fakeElement('root');
  const view = mountAdminHealth(root, {
    getToken: options.getToken ?? (() => 'tok-abc'),
    net,
  });
  return { root, net, view };
}

test('the view builds one line inside the given root and never sets markup', () => {
  const { root } = mount();
  assert.equal(root.children.length, 1, 'one line');
  assert.equal(root.children[0].tag, 'div');
});

test('the line shows the server tag once the answer lands', async () => {
  const { root } = mount({ net: netOf({ status: 200, body: { status: 'ok', git_tag: 'v9.9.9' } }) });
  await flush();
  assert.equal(root.children[0].textContent, HEALTH_TEXTS.version_label + 'v9.9.9');
});

test('a hostile tag renders as literal text and the markup setters are never called', async () => {
  const { root } = mount({ net: netOf({ status: 200, body: { status: 'ok', git_tag: HOSTILE } }) });
  await flush();
  assert.equal(root.children[0].textContent, HEALTH_TEXTS.version_label + HOSTILE);
  assert.deepEqual(root.children[0].writes, [HEALTH_TEXTS.version_label + HOSTILE]);
});

test('the view shows the message the flow sends when the answer is not a tag', async () => {
  const { root } = mount({ net: netOf({ status: 403, body: null }) });
  await flush();
  assert.equal(root.children[0].textContent, HEALTH_TEXTS.forbidden);
});

test('the three view source files contain no forbidden tokens', () => {
  const files = [
    new URL('../../main/resources/web/js/admin-health.js', import.meta.url),
    new URL('../../main/resources/web/js/admin-health-net.js', import.meta.url),
    new URL('../../main/resources/web/js/admin-health-view.js', import.meta.url),
  ];
  const tokens = ['innerHTML', 'outerHTML', 'insertAdjacentHTML', 'localStorage', 'sessionStorage', 'document.cookie', 'window.confirm', 'console.'];
  for (const file of files) {
    const source = readFileSync(file, 'utf8');
    for (const token of tokens) {
      assert.equal(source.includes(token), false, file.pathname + ' contains forbidden token: ' + token);
    }
  }
});