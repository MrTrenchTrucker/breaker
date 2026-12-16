import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createSettings, SETTINGS_MESSAGES } from '../../main/resources/web/js/settings.js';

// A fake setTheme function that records every call it is given.
function recordingSetTheme() {
  const calls = [];
  const fn = (value) => { calls.push(value); };
  fn.calls = calls;
  return fn;
}

test('createSettings returns choose and current', () => {
  const setTheme = recordingSetTheme();
  const settings = createSettings({ setTheme });
  assert.equal(typeof settings.choose, 'function');
  assert.equal(typeof settings.current, 'function');
});

test('initial current() is null (System)', () => {
  const setTheme = recordingSetTheme();
  const settings = createSettings({ setTheme });
  assert.equal(settings.current(), null);
});

test('initial sets current() to light or dark and anything else counts as System', () => {
  assert.equal(createSettings({ setTheme: recordingSetTheme(), initial: 'dark' }).current(), 'dark');
  assert.equal(createSettings({ setTheme: recordingSetTheme(), initial: 'light' }).current(), 'light');
  assert.equal(createSettings({ setTheme: recordingSetTheme(), initial: 'sepia' }).current(), null);
  assert.equal(createSettings({ setTheme: recordingSetTheme(), initial: null }).current(), null);
});

test('with initial dark, the first choose of dark still calls setTheme once', () => {
  const setTheme = recordingSetTheme();
  const settings = createSettings({ setTheme, initial: 'dark' });
  settings.choose('dark');
  assert.deepEqual(setTheme.calls, ['dark']);
});

test('choose(null) calls setTheme with null and current becomes null', () => {
  const setTheme = recordingSetTheme();
  const settings = createSettings({ setTheme });
  settings.choose(null);
  assert.deepEqual(setTheme.calls, [null]);
  assert.equal(settings.current(), null);
});

test('choose("light") calls setTheme with "light" and current becomes "light"', () => {
  const setTheme = recordingSetTheme();
  const settings = createSettings({ setTheme });
  settings.choose('light');
  assert.deepEqual(setTheme.calls, ['light']);
  assert.equal(settings.current(), 'light');
});

test('choose("dark") calls setTheme with "dark" and current becomes "dark"', () => {
  const setTheme = recordingSetTheme();
  const settings = createSettings({ setTheme });
  settings.choose('dark');
  assert.deepEqual(setTheme.calls, ['dark']);
  assert.equal(settings.current(), 'dark');
});

test('second choose of same value does nothing (no extra call)', () => {
  const setTheme = recordingSetTheme();
  const settings = createSettings({ setTheme });
  settings.choose('light');
  settings.choose('light');
  assert.deepEqual(setTheme.calls, ['light']);
  assert.equal(settings.current(), 'light');
});

test('switching from light to dark calls setTheme again', () => {
  const setTheme = recordingSetTheme();
  const settings = createSettings({ setTheme });
  settings.choose('light');
  settings.choose('dark');
  assert.deepEqual(setTheme.calls, ['light', 'dark']);
  assert.equal(settings.current(), 'dark');
});

test('switching from dark to System (null) calls setTheme with null', () => {
  const setTheme = recordingSetTheme();
  const settings = createSettings({ setTheme });
  settings.choose('dark');
  settings.choose(null);
  assert.deepEqual(setTheme.calls, ['dark', null]);
  assert.equal(settings.current(), null);
});

test('setTheme is called with exactly the value passed to choose', () => {
  const setTheme = recordingSetTheme();
  const settings = createSettings({ setTheme });
  settings.choose('light');
  assert.equal(setTheme.calls[0], 'light');
  settings.choose('dark');
  assert.equal(setTheme.calls[1], 'dark');
  settings.choose(null);
  assert.equal(setTheme.calls[2], null);
});

test('settings.js contains no forbidden tokens', () => {
  const source = readFileSync(new URL('../../main/resources/web/js/settings.js', import.meta.url), 'utf8');
  for (const token of ['innerHTML', 'outerHTML', 'insertAdjacentHTML', 'localStorage', 'sessionStorage', 'document.cookie', 'window.confirm', 'console.']) {
    assert.equal(source.includes(token), false, 'forbidden token present: ' + token);
  }
});

test('SETTINGS_MESSAGES holds the exact words', () => {
  assert.equal(Object.isFrozen(SETTINGS_MESSAGES), true);
  assert.equal(SETTINGS_MESSAGES.system, 'System');
  assert.equal(SETTINGS_MESSAGES.light, 'Light');
  assert.equal(SETTINGS_MESSAGES.dark, 'Dark');
  assert.equal(SETTINGS_MESSAGES.appearance, 'Appearance');
  assert.equal(SETTINGS_MESSAGES.help, 'System matches your device\'s light or dark setting. Your choice lasts until you close this page.');
});
