// The mounted password change form over the fake server of the waiting agent results, and the copies that can never be
// saved, for the tests of the form. The modules, the keys and the sealed boxes are real. This file is a helper, not a
// test file.
import { mountPasswordChangeSection } from '../../main/resources/web/js/password-change-mount.js';
import { fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';
import {
  NEW_TEXT, OLD_TEXT, OLD_VERSION, TOKEN, USER, crypto,
} from './password-change-waiting-fixtures.mjs';
import { bodyOf } from './transcriptions-fixtures.mjs';

// Mounts the section and submits the form once. The run is finished when this resolves. press(text) clicks the
// button with that text, and its run is finished when that resolves.
export async function changeThroughForm(server, { current = OLD_TEXT } = {}) {
  globalThis.document = fakeDocument();
  const live = Uint8Array.from(server.dek);
  const root = fakeElement('div');
  const ui = { ended: 0, lost: [] };
  mountPasswordChangeSection(root, {
    session: { getToken: () => TOKEN, username: () => USER, dek: () => live, keyVersion: () => OLD_VERSION },
    fetchFn: server.fetch,
    crypto,
    onSignedOut: () => { ui.ended += 1; },
    onChanged: (lost) => { ui.lost.push(lost); },
    document: globalThis.document,
    wait: async () => {},
  });
  const nodes = walk(root);
  const byId = (id) => nodes.find((el) => el.getAttribute('id') === id);
  ui.boxes = ['password-change-current', 'password-change-new', 'password-change-repeat'].map(byId);
  ui.boxes[0].value = current;
  ui.boxes[1].value = NEW_TEXT;
  ui.boxes[2].value = NEW_TEXT;
  ui.form = nodes.find((el) => el.tag === 'form');
  ui.submitButton = nodes.find((el) => el.tag === 'button');
  ui.statusLine = nodes.find((el) => el.getAttribute('role') === 'status');
  ui.find = (text) => walk(root).find((el) => el.tag === 'button' && el.text === text);
  ui.press = async (text) => {
    await ui.find(text).click();
    ui.status = ui.statusLine.text;
  };
  await ui.form.fire('submit');
  ui.status = ui.statusLine.text;
  return ui;
}

export const ANYWAY = 'Change the password anyway';
export const OTHER_KEY = Uint8Array.from({ length: 32 }, (_, i) => i + 1);

export const count = (server, event) => server.events.filter((seen) => seen.startsWith(event)).length;

// A copy sealed to another key.
export function otherKey(server) {
  server.addCopy(2, { publicKey: crypto.boxPublicKey(OTHER_KEY) });
}

export function bodyOfBytes(size) {
  const short = bodyOf('', '2026-10-11T12:00:00.000Z', 'server');
  return bodyOf('a'.repeat(size - short.length), '2026-10-11T12:00:00.000Z', 'server');
}

export function refusedWith(status) {
  return (server) => {
    server.refuseStatus = status;
    server.refuseUpload.add(server.addCopy(2));
  };
}
