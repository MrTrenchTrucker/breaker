// Fakes for the page tests that need sessionStorage: a storage map, a storage that refuses every call, and a mount
// on the shared page fakes with the storage set on the window. This file is a helper, not a test file.
import { initSigninPage } from '../../main/resources/web/js/signin-page.js';
import {
  CLEAN_URL, fakeCrypto, fakeDocument, fakeFetch, fakeHistory, fakeLocation, fakeWindow, happyRoutes,
} from './signin-page-fixtures.mjs';
import { VALID_HASH } from './signin-fixtures.mjs';

// A storage with a map of its text. Its methods record nothing else, so a test reads the map directly.
export function fakeStorage(initial = {}) {
  const map = new Map(Object.entries(initial));
  return {
    map,
    getItem: (key) => (map.has(key) ? map.get(key) : null),
    setItem: (key, value) => { map.set(key, String(value)); },
    removeItem: (key) => { map.delete(key); },
  };
}

// A storage whose every method throws, as a private mode or a blocked storage does.
export function refusingStorage() {
  const refuse = () => { throw new Error('storage refused'); };
  return { getItem: refuse, setItem: refuse, removeItem: refuse };
}

// Mounts the page on fresh fakes. Options: storage (the window's sessionStorage, absent when set to undefined),
// answers and crypto.
export function mountEnv(options = {}) {
  const log = [];
  const doc = fakeDocument();
  const win = fakeWindow();
  win.sessionStorage = 'storage' in options ? options.storage : fakeStorage();
  const loc = fakeLocation(VALID_HASH, log);
  const net = fakeFetch(options.answers ?? happyRoutes(), log);
  const crypto = options.crypto ?? fakeCrypto(log);
  initSigninPage({
    document: doc, window: win, location: loc, history: fakeHistory(), fetch: net.fn, crypto, cleanUrl: CLEAN_URL,
  });
  return { els: doc.elements, win, loc, calls: net.calls, log, crypto, storage: win.sessionStorage };
}
