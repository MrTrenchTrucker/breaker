import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { mountAdminService } from '../../main/resources/web/js/admin-service-view.js';
import { SERVICE_TEXTS } from '../../main/resources/web/js/admin-service.js';
import { ADMIN_SETTINGS_TEXTS } from '../../main/resources/web/js/admin-settings.js';

const HOSTILE = '<img src=x onerror=alert(1)>';

globalThis.document = {
  createElement(tag) {
    return fakeElement(tag);
  },
};

function fakeElement(tag) {
  const element = {
    tag,
    children: [],
    listeners: [],
    writes: [],
    text: '',
    disabled: false,
    hidden: false,
    checked: false,
    value: '',
    type: '',
    autocomplete: '',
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
  Object.defineProperty(element, 'firstChild', {
    get() { return element.children[0] ?? null; },
  });
  element.removeChild = (child) => {
    const index = element.children.indexOf(child);
    if (index >= 0) element.children.splice(index, 1);
    return child;
  };
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  element.click = () => {
    for (const listener of element.listeners) {
      if (listener.type === 'click') listener.fn();
    }
  };
  element.change = () => {
    for (const listener of element.listeners) {
      if (listener.type === 'change') listener.fn();
    }
  };
  element.fire = async (type) => {
    for (const listener of element.listeners) {
      if (listener.type === type) await listener.fn();
    }
  };
  return element;
}

function netOf(answers = {}) {
  const calls = [];
  const make = (op) => async (token, ...args) => {
    calls.push({ op, token, args });
    return answers[op] ?? { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } };
  };
  return {
    calls,
    getService: make('getService'),
    putService: make('putService'),
    testService: make('testService'),
  };
}

async function flush() {
  for (let i = 0; i < 30; i += 1) await Promise.resolve();
}

// The fields in order: 0 Name, 1 Address, 2 API key, 3 Turn on; the key hint sits under the key field, so the
// Turn on box is the fifth child of the root.
function control(root, index) {
  const box = root.children[index < 3 ? index : index + 1];
  return box.children[0].children[1];
}

function messageOf(root) {
  return root.children[root.children.length - 1];
}

const SESSION = 'sess-abc';

function mount(options = {}) {
  const net = options.net ?? netOf();
  const root = fakeElement('root');
  const sessionOf = options.getToken ?? (() => SESSION);
  const view = mountAdminService(root, { getToken: () => sessionOf(), net });
  return { root, net, view };
}

test('the view builds four labelled fields, key hint, two buttons, and a message element', async () => {
  const { root } = mount();
  await flush();
  // name, address, key, key hint, turn on, save, test, help, message = 9 children
  assert.equal(root.children.length, 9);
  const boxes = [0, 1, 2, 4];
  const labels = boxes.map((i) => root.children[i].children[0].children[0].textContent);
  assert.deepEqual(labels, ['Name', 'Address', 'API key', 'Turn on']);
  // Each label wraps its control
  for (const i of boxes) {
    const label = root.children[i].children[0];
    assert.equal(label.tag, 'label');
    assert.equal(label.children.length, 2);
    assert.equal(label.children[0].tag, 'span');
    assert.ok(['input'].includes(label.children[1].tag));
  }
  // Key hint
  assert.equal(root.children[3].tag, 'p');
  assert.equal(root.children[3].textContent, 'The key is kept on your server and is never shown again.');
  // Buttons
  assert.equal(root.children[5].tag, 'button');
  assert.equal(root.children[5].textContent, 'Save');
  assert.equal(root.children[6].tag, 'button');
  assert.equal(root.children[6].textContent, 'Test connection');
  // Message
  assert.equal(root.children[8].tag, 'div');
});

test('the view shows the one help line that says the setting is stored and not used for dictation yet', async () => {
  const SENTENCE = 'Saved for a later version. Dictation uses the transcription service set in the server\'s environment.';
  const { root } = mount();
  // No flush: the help line must be present before any load answer arrives.
  const help = root.children[7];
  assert.equal(help.tag, 'p');
  assert.equal(help.textContent, SENTENCE);
  assert.deepEqual(help.writes, [SENTENCE]);
  // The help line is not the message element.
  assert.notEqual(messageOf(root), help);
  assert.notEqual(messageOf(root).textContent, SENTENCE);
  // Control arm: the same extraction on the key hint gives the key hint text, not the help text.
  const keyHint = root.children[3];
  assert.equal(keyHint.tag, 'p');
  assert.equal(keyHint.textContent, 'The key is kept on your server and is never shown again.');
  assert.notEqual(keyHint.textContent, SENTENCE);
  // After the load answer the help line is still the one text it was given.
  await flush();
  assert.equal(root.children[7], help);
  assert.deepEqual(help.writes, [SENTENCE]);
});

test('a hostile message renders as literal text and the markup setters are never called', async () => {
  const { root, view } = mount();
  await flush();
  view.render.showMessage(HOSTILE);
  assert.equal(messageOf(root).textContent, HOSTILE);
  assert.deepEqual(messageOf(root).writes, [HOSTILE]);
});

test('load renders the form state into the fields and clears the key field', async () => {
  const { root, net } = mount({
    net: netOf({
      getService: { status: 200, body: { name: 'whisper', base_url: 'https://example', enabled: true, api_key_set: true } },
    }),
  });
  await flush();
  assert.equal(control(root, 0).value, 'whisper');
  assert.equal(control(root, 1).value, 'https://example');
  assert.equal(control(root, 3).checked, true);
  assert.equal(control(root, 2).value, '', 'key field is cleared after showForm');
  assert.equal(net.calls.length, 1);
  assert.equal(net.calls[0].op, 'getService');
});

test('Save with empty key field sends no api_key member', async () => {
  const { root, net } = mount({
    net: netOf({
      getService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } },
      putService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: false } },
    }),
  });
  await flush();
  control(root, 2).value = '';
  root.children[5].click(); // Save
  await flush();
  const putCalls = net.calls.filter((c) => c.op === 'putService');
  assert.equal(putCalls.length, 1);
  assert.equal('api_key' in putCalls[0].args[0], false);
});

test('Save with a key sends the api_key member', async () => {
  const { root, net } = mount({
    net: netOf({
      getService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } },
      putService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } },
    }),
  });
  await flush();
  control(root, 2).value = 'secret-key';
  root.children[5].click(); // Save
  await flush();
  const putCalls = net.calls.filter((c) => c.op === 'putService');
  assert.equal(putCalls.length, 1);
  assert.equal(putCalls[0].args[0].api_key, 'secret-key');
});

test('the saved message appears in the message element', async () => {
  const { root, net } = mount({
    net: netOf({
      getService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } },
      putService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } },
    }),
  });
  await flush();
  root.children[5].click(); // Save
  await flush();
  assert.equal(messageOf(root).textContent, SERVICE_TEXTS.saved);
});

test('the invalid message appears on 400', async () => {
  const { root, net } = mount({
    net: netOf({
      getService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } },
      putService: { status: 400, body: null },
    }),
  });
  await flush();
  root.children[5].click(); // Save
  await flush();
  assert.equal(messageOf(root).textContent, SERVICE_TEXTS.invalid);
});

test('the answered message appears on test reachable true', async () => {
  const { root, net } = mount({
    net: netOf({
      getService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } },
      testService: { status: 200, body: { reachable: true } },
    }),
  });
  await flush();
  root.children[6].click(); // Test connection
  await flush();
  assert.equal(messageOf(root).textContent, SERVICE_TEXTS.answered);
});

test('the did-not-answer message appears on test reachable false', async () => {
  const { root, net } = mount({
    net: netOf({
      getService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } },
      testService: { status: 200, body: { reachable: false } },
    }),
  });
  await flush();
  root.children[6].click(); // Test connection
  await flush();
  assert.equal(messageOf(root).textContent, SERVICE_TEXTS.did_not_answer);
});

test('the nothing-to-test message appears when service is disabled', async () => {
  const { root, net } = mount({
    net: netOf({
      getService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: false, api_key_set: true } },
    }),
  });
  await flush();
  root.children[6].click(); // Test connection
  await flush();
  assert.equal(messageOf(root).textContent, SERVICE_TEXTS.nothing_to_test);
  assert.equal(net.calls.filter(c => c.op === 'testService').length, 0);
});

test('the nothing-to-test message appears when baseUrl is empty', async () => {
  const { root, net } = mount({
    net: netOf({
      getService: { status: 200, body: { name: 'x', base_url: '', enabled: true, api_key_set: true } },
    }),
  });
  await flush();
  root.children[6].click(); // Test connection
  await flush();
  assert.equal(messageOf(root).textContent, SERVICE_TEXTS.nothing_to_test);
  assert.equal(net.calls.filter(c => c.op === 'testService').length, 0);
});

test('a hostile name is literal text in the field', async () => {
  const { root, net } = mount({
    net: netOf({
      getService: { status: 200, body: { name: HOSTILE, base_url: 'https://example', enabled: true, api_key_set: true } },
    }),
  });
  await flush();
  assert.equal(control(root, 0).value, HOSTILE);
});

test('a second click while busy sends only one call', async () => {
  let resolvePut = null;
  const { root, net } = mount({
    net: netOf({
      getService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } },
    }),
  });
  net.putService = async (token, settings) => {
    net.calls.push({ op: 'putService', token, args: [settings] });
    return new Promise((resolve) => { resolvePut = resolve; });
  };
  await flush();
  root.children[5].click(); // Save
  root.children[5].click(); // Save again while busy
  await flush();
  const putCalls = net.calls.filter((c) => c.op === 'putService');
  assert.equal(putCalls.length, 1);
  resolvePut({ status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } });
  await flush();
  assert.equal(root.children[5].disabled, false);
});

test('no token: Save shows no-token sentence and sends nothing', async () => {
  const { root, net } = mount({ getToken: () => '' });
  await flush();
  root.children[5].click(); // Save
  await flush();
  assert.equal(net.calls.filter(c => c.op === 'putService').length, 0);
  assert.equal(messageOf(root).textContent, ADMIN_SETTINGS_TEXTS.no_token);
});

test('no token: Test connection shows no-token sentence and sends nothing', async () => {
  const { root, net } = mount({ getToken: () => '' });
  await flush();
  root.children[6].click(); // Test connection
  await flush();
  assert.equal(net.calls.filter(c => c.op === 'testService').length, 0);
  assert.equal(messageOf(root).textContent, ADMIN_SETTINGS_TEXTS.no_token);
});

test('the three view source files contain no forbidden tokens', () => {
  const files = [
    new URL('../../main/resources/web/js/admin-service.js', import.meta.url),
    new URL('../../main/resources/web/js/admin-service-net.js', import.meta.url),
    new URL('../../main/resources/web/js/admin-service-view.js', import.meta.url),
  ];
  const tokens = ['innerHTML', 'outerHTML', 'insertAdjacentHTML', 'localStorage', 'sessionStorage', 'document.cookie', 'window.confirm', 'console.'];
  for (const file of files) {
    const source = readFileSync(file, 'utf8');
    for (const token of tokens) {
      assert.equal(source.includes(token), false, file.pathname + ' contains forbidden token: ' + token);
    }
  }
});

test('showForm empties a key that was typed before, and the typed key is not kept after a save', async () => {
  const { root, net, view } = mount({
    net: netOf({
      getService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } },
      putService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } },
    }),
  });
  await flush();
  control(root, 2).value = 'typed-key';
  view.render.showForm({ name: 'n', baseUrl: 'https://a', enabled: false, keySet: true });
  assert.equal(control(root, 2).value, '', 'the key field is emptied by showForm');
  control(root, 2).value = 'second-key';
  root.children[5].click(); // Save
  await flush();
  assert.equal(control(root, 2).value, '', 'the key field is empty after the save answer');
  const put = net.calls.find((c) => c.op === 'putService');
  assert.equal(put.args[0].api_key, 'second-key');
});

test('Save sends exactly the four field values it reads at the click', async () => {
  const { root, net } = mount({
    net: netOf({
      getService: { status: 200, body: { name: 'old', base_url: 'https://old', enabled: false, api_key_set: false } },
      putService: { status: 200, body: { name: 'New name', base_url: 'https://new.example', enabled: true, api_key_set: true } },
    }),
  });
  await flush();
  control(root, 0).value = 'New name';
  control(root, 1).value = 'https://new.example';
  control(root, 2).value = 'k-1';
  control(root, 3).checked = true;
  root.children[5].click(); // Save
  await flush();
  const put = net.calls.find((c) => c.op === 'putService');
  assert.deepEqual(put.args[0], { name: 'New name', base_url: 'https://new.example', enabled: true, api_key: 'k-1' });
});
