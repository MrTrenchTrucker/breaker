import test from 'node:test';
import assert from 'node:assert/strict';
import { fakeDocument, walk } from './site-dom-fixtures.mjs';
import { mountSettingsSections } from '../../main/resources/web/js/settings-sections.js';
import { SECTION_HEADING as PASSWORD_HEADING } from '../../main/resources/web/js/password-change-mount.js';

// The delete-all control is built with the global document, so the fake is installed there too.
const doc = fakeDocument();
globalThis.document = doc;

function depsFor(signedIn) {
  return {
    session: { dek: () => (signedIn ? 'dek' : null), getToken: () => 'token' },
    fetchFn: async () => {},
    crypto: { available: true },
    onSignedOut: () => {},
    document: doc,
  };
}

test('mountSettingsSections mounts the password change and clear transcriptions sections when signed in', () => {
  const root = doc.createElement('div');
  mountSettingsSections(root, depsFor(true));
  const headings = walk(root).filter((el) => el.tag === 'h3').map((el) => el.text);
  assert.deepEqual(headings, [PASSWORD_HEADING, 'Clear my transcriptions'], 'both sections mounted, password change first');
});

test('mountSettingsSections mounts nothing when signed out', () => {
  const root = doc.createElement('div');
  mountSettingsSections(root, depsFor(false));
  assert.equal(root.children.length, 0, 'no section mounted when signed out');
});
