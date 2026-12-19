import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { mountAdminSettings } from '../../main/resources/web/js/admin-settings-view.js';
import { ADMIN_SETTINGS_TEXTS } from '../../main/resources/web/js/admin-settings.js';
import { TOGGLE_TEXTS } from '../../main/resources/web/js/toggle-button.js';

const HOSTILE = '<img src=x onerror=alert(1)>';

// The page this view mounts into installs a minimal document. The view builds
// its own elements with document.createElement and never looks anything up by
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
    listeners: [],
    writes: [],
    attributes: {},
    text: '',
    className: '',
    disabled: false,
    hidden: false,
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
    set: () => { throw new Error('innerHTML write attempted'); },
  });
  Object.defineProperty(element, 'outerHTML', {
    get: () => '',
    set: () => { throw new Error('outerHTML write attempted'); },
  });
  element.insertAdjacentHTML = () => { throw new Error('insertAdjacentHTML call attempted'); };
  element.appendChild = (child) => { element.children.push(child); return child; };
  Object.defineProperty(element, 'firstChild', {
    get() { return element.children[0] ?? null; },
  });
  element.removeChild = (child) => {
    const index = element.children.indexOf(child);
    if (index >= 0) element.children.splice(index, 1);
    return child;
  };
  element.setAttribute = (name, value) => { element.attributes[name] = String(value); };
  element.getAttribute = (name) => (name in element.attributes ? element.attributes[name] : null);
  element.removeAttribute = (name) => { delete element.attributes[name]; };
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  element.click = () => {
    for (const listener of element.listeners) {
      if (listener.type === 'click') listener.fn();
    }
  };
  return element;
}

// A fake settings-calls object that records every call it is given.
function netOf(answers = {}) {
  const calls = [];
  const make = (op) => async (token, enabled) => {
    calls.push({ op, token, enabled });
    return answers[op] ?? { status: 200, body: { enabled: true } };
  };
  return {
    calls,
    getWrongPwLimit: make('getWrongPwLimit'),
    setWrongPwLimit: make('setWrongPwLimit'),
    getRateLimits: make('getRateLimits'),
    setRateLimits: make('setRateLimits'),
    getRegistrationOpen: make('getRegistrationOpen'),
    setRegistrationOpen: make('setRegistrationOpen'),
  };
}

async function flush() {
  for (let i = 0; i < 30; i += 1) await Promise.resolve();
}

// root.children[0..2] are the three setting boxes, [3] is the message.
function messageOf(root) { return root.children[3]; }
function controlOf(root, key) { return root.children[key].children[1]; }
// The state words of a row: On, Off or Unknown as whole words of the row text.
function stateWordsOf(root, key) {
  const text = root.children[key].children.map((child) => child.textContent).join(' ');
  return (text.match(/\b(On|Off|Unknown)\b/g) ?? []).length;
}

// Every element under a node that is an input or a checkbox.
function inputsIn(node) {
  let found = [];
  for (const child of node.children) {
    if (child.tag === 'input' || child.type === 'checkbox') found.push(child);
    found = found.concat(inputsIn(child));
  }
  return found;
}

function mount(options = {}) {
  const net = options.net ?? netOf();
  const root = fakeElement('root');
  const view = mountAdminSettings(root, {
    getToken: options.getToken ?? (() => 'tok-abc'),
    net,
  });
  return { root, net, view };
}

test('the view builds three rows inside the given root and never sets markup', async () => {
  const { root } = mount();
  await flush();
  assert.equal(root.children.length, 4, 'three setting boxes and one message');
  const labels = [0, 1, 2].map((index) => root.children[index].children[0].textContent);
  assert.deepEqual(labels, [
    ADMIN_SETTINGS_TEXTS.wrong_pw_limit_label,
    ADMIN_SETTINGS_TEXTS.rate_limits_label,
    ADMIN_SETTINGS_TEXTS.registration_open_label,
  ]);
  for (const box of root.children.slice(0, 3)) {
    // A label, a switch and the span that draws the Unknown word before the first answer.
    assert.equal(box.children.length, 3);
    // Each row control is a toggle button with role switch, not a checkbox.
    assert.equal(box.children[1].tag, 'button');
    assert.equal(box.children[1].getAttribute('role'), 'switch');
  }
});

test('a hostile message renders as literal text and the markup setters are never called', async () => {
  const { root, view } = mount();
  await flush();
  view.render.showMessage(HOSTILE);
  assert.equal(messageOf(root).textContent, HOSTILE);
  assert.deepEqual(messageOf(root).writes, [HOSTILE]);
});

test('load renders the three states into the controls', async () => {
  const { root, net } = mount({
    net: netOf({
      getWrongPwLimit: { status: 200, body: { enabled: true } },
      getRateLimits: { status: 200, body: { enabled: false } },
      getRegistrationOpen: { status: 200, body: { enabled: true } },
    }),
  });
  await flush();
  // The toggle draws its state as aria-checked and as its text, not as a checked property.
  assert.equal(controlOf(root, 0).getAttribute('aria-checked'), 'true');
  assert.equal(controlOf(root, 0).textContent, TOGGLE_TEXTS.on);
  assert.equal(stateWordsOf(root, 0), 1, 'the on row draws its state word once');
  assert.equal(controlOf(root, 1).getAttribute('aria-checked'), 'false');
  assert.equal(controlOf(root, 1).textContent, TOGGLE_TEXTS.off);
  assert.equal(stateWordsOf(root, 1), 1, 'the off row draws its state word once');
  assert.equal(controlOf(root, 2).getAttribute('aria-checked'), 'true');
  assert.equal(net.calls.length, 3);
});

test('a settings toggle sends the new value with no confirm step', async () => {
  const { root, net } = mount();
  await flush();
  // A click requests the opposite of the state drawn by the load, which is true here.
  controlOf(root, 0).click();
  await flush();
  const sets = net.calls.filter((call) => call.op === 'setWrongPwLimit');
  assert.equal(sets.length, 1, 'one call, no confirm control in between');
  assert.equal(sets[0].enabled, false, 'the click requests the opposite of the drawn state');
  assert.equal(sets[0].token, 'tok-abc');
});

test('the view shows the server answer when it differs from the request', async () => {
  const { root, net } = mount({
    net: netOf({ setWrongPwLimit: { status: 200, body: { enabled: true } } }),
  });
  await flush();
  // The load draws true, the click requests false, and the server answers true.
  const control = controlOf(root, 0);
  control.click();
  await flush();
  assert.equal(net.calls.filter((call) => call.op === 'setWrongPwLimit').length, 1);
  assert.equal(control.getAttribute('aria-checked'), 'true', 'the control shows the server answer true, not the requested false');
  assert.equal(control.textContent, TOGGLE_TEXTS.on);
  assert.equal(stateWordsOf(root, 0), 1, 'the row shows the server answer once');
});

test('the toggle is not sent twice while the first call is pending', async () => {
  let resolveSet = null;
  const calls = [];
  const net = netOf();
  net.setWrongPwLimit = async () => {
    calls.push('set');
    return new Promise((resolve) => { resolveSet = resolve; });
  };
  const { root } = mount({ net });
  await flush();
  // Clicks on the toggle button replace change events on the checkbox.
  const control = controlOf(root, 0);
  control.click();
  control.click();
  await flush();
  assert.equal(calls.length, 1, 'the second change while the first is pending must not send');
  resolveSet({ status: 200, body: { enabled: true } });
  await flush();
  assert.equal(control.disabled, false, 'the control is enabled again once the flow answers');
});

test('the view shows the message the flow sends', async () => {
  const { root } = mount({
    net: netOf({ getWrongPwLimit: { status: 503, body: null } }),
  });
  await flush();
  assert.equal(messageOf(root).textContent, ADMIN_SETTINGS_TEXTS.wrong_pw_limit_unavailable);
});

test('a toggle with no token shows the no-token sentence and sends nothing', async () => {
  const { root, net } = mount({ getToken: () => '' });
  await flush();
  // A click on the toggle button replaces the change event on the checkbox.
  controlOf(root, 0).click();
  await flush();
  assert.equal(net.calls.filter((call) => call.op === 'setWrongPwLimit').length, 0);
  assert.equal(messageOf(root).textContent, ADMIN_SETTINGS_TEXTS.no_token);
});

test('the three view source files contain no forbidden tokens', () => {
  const files = [
    new URL('../../main/resources/web/js/admin-settings.js', import.meta.url),
    new URL('../../main/resources/web/js/admin-settings-net.js', import.meta.url),
    new URL('../../main/resources/web/js/admin-settings-view.js', import.meta.url),
  ];
  const tokens = ['innerHTML', 'outerHTML', 'insertAdjacentHTML', 'localStorage', 'sessionStorage', 'document.cookie', 'window.confirm', 'console.'];
  for (const file of files) {
    const source = readFileSync(file, 'utf8');
    for (const token of tokens) {
      assert.equal(source.includes(token), false, file.pathname + ' contains forbidden token: ' + token);
    }
  }
});

test('the settings view holds no checkbox in the unknown, on, off or busy state', async () => {
  const down = { status: 503, body: null };
  const off = { status: 200, body: { enabled: false } };
  const busyNet = netOf();
  busyNet.setWrongPwLimit = () => new Promise(() => {});
  // An unknown row has no aria-checked attribute: mixed is not a valid value on role switch.
  const cases = [
    { view: mount({ net: netOf({ getWrongPwLimit: down, getRateLimits: down, getRegistrationOpen: down }) }), aria: null },
    { view: mount(), aria: 'true' },
    { view: mount({ net: netOf({ getWrongPwLimit: off, getRateLimits: off, getRegistrationOpen: off }) }), aria: 'false' },
    { view: mount({ net: busyNet }), aria: 'true' },
  ];
  await flush();
  const busy = cases[3].view;
  controlOf(busy.root, 0).click();
  await flush();
  for (const { view, aria } of cases) {
    assert.equal(controlOf(view.root, 0).getAttribute('aria-checked'), aria, 'the first row draws aria-checked ' + (aria ?? 'no attribute'));
    assert.equal(inputsIn(view.root).length, 0, 'the settings view holds no input or checkbox element');
  }
  assert.equal(controlOf(busy.root, 0).disabled, true, 'the control is disabled while the call is pending');
});

test('settings: a row with no answer draws the Unknown word', async () => {
  const down = { status: 503, body: null };
  const { root } = mount({ net: netOf({ getWrongPwLimit: down, getRateLimits: down, getRegistrationOpen: down }) });
  await flush();
  for (const key of [0, 1, 2]) {
    assert.equal(controlOf(root, key).getAttribute('aria-checked'), null, 'the switch has no answer');
    assert.equal(stateWordsOf(root, key), 1, 'an unknown row draws the Unknown word');
  }
  assert.equal(root.children[0].children[2].textContent, ADMIN_SETTINGS_TEXTS.unknown_label);
});
