import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { UPDATES_TEXTS } from '../../main/resources/web/js/admin-updates.js';

const FILES = [
  'admin-updates-net.js',
  'admin-updates.js',
  'admin-updates-view.js',
  'admin-panel.js',
  'site-page.js',
  'index.html',
  'signin.html',
];

test('UPDATES_TEXTS words appear only in admin-updates.js (not duplicated in other files)', () => {
  const jsDir = new URL('../../main/resources/web/js/', import.meta.url);
  const htmlDir = new URL('../../main/resources/web/', import.meta.url);

  const wordsToCheck = [
    UPDATES_TEXTS.heading,
    UPDATES_TEXTS.button,
    UPDATES_TEXTS.busy,
    UPDATES_TEXTS.result_version,
    UPDATES_TEXTS.result_notes,
    UPDATES_TEXTS.not_found,
    UPDATES_TEXTS.unavailable,
  ];

  for (const word of wordsToCheck) {
    let count = 0;
    let foundIn = [];
    for (const file of FILES) {
      let source;
      try {
        if (file.endsWith('.html')) {
          source = readFileSync(new URL(file, htmlDir), 'utf8');
        } else {
          source = readFileSync(new URL(file, jsDir), 'utf8');
        }
      } catch (e) {
        continue; // file might not exist yet in base
      }
      if (source.includes(word)) {
        count++;
        foundIn.push(file);
      }
    }
    // Each word should appear ONLY in admin-updates.js (the words file)
    assert.equal(count, 1, `Word "${word}" appears in ${count} files (${foundIn.join(', ')}), expected exactly 1 (admin-updates.js)`);
    assert.equal(foundIn[0], 'admin-updates.js', `Word "${word}" found in ${foundIn[0]}, expected admin-updates.js`);
  }
});
