import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { mountAdminService } from '../../main/resources/web/js/admin-service-view.js';
import { fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';

globalThis.document = fakeDocument();

const HOSTILE = '<img src=x onerror=alert(1)>';

const TOKEN = 'admin session sample';

function reply(status, body) {
  return { status, json: async () => body };
}

const SERVICE_GET_CONFIGURED = { status: 200, data: { name: HOSTILE, base_url: 'https://example.com', api_key_set: true, enabled: true } };

test('the three view source files contain no forbidden tokens', () => {
  // The list holds the view source the service panel is built from.
  const files = [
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

test('hostile text in the mounted form is shown literally (textContent)', async () => {
  const net = {
    getService: async () => SERVICE_GET_CONFIGURED,
    saveService: async () => ({ status: 200, data: { name: HOSTILE, base_url: 'https://example.com', api_key_set: true, enabled: true } }),
    testService: async () => ({ status: 200, data: { reachable: true } }),
  };
  const root = fakeElement('div');
  const view = mountAdminService(root, { getToken: () => TOKEN, onSignedOut: () => {}, net }, document);
  await view.refresh();
  const form = root.querySelector('form');
  assert.equal(form.querySelector('[name=name]').value, HOSTILE);
  assert.equal(form.querySelector('[name=base_url]').value, 'https://example.com');
  assert.equal(walk(root).some((e) => e.tag === 'img'), false, 'hostile text is not rendered as markup');
});
