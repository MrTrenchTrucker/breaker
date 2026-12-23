import test from 'node:test';
import assert from 'node:assert/strict';
import { getCoarseBrowserLabel } from '../../main/resources/web/js/browser-label.js';

// Test that getCoarseBrowserLabel returns a valid coarse label
test('getCoarseBrowserLabel returns browser family + OS family, max 40 chars', () => {
  // Mock navigator.userAgent for testing
  const originalUA = globalThis.navigator?.userAgent;

  try {
    // Test with a typical Firefox on Linux UA
    Object.defineProperty(globalThis, 'navigator', {
      value: { userAgent: 'Mozilla/5.0 (X11; Linux x86_64; rv:109.0) Gecko/20100101 Firefox/121.0' },
      writable: true,
      configurable: true,
    });

    const label = getCoarseBrowserLabel();

    assert.equal(typeof label, 'string');
    assert.ok(label.length > 0, 'label is empty');
    assert.ok(label.length <= 40, `label too long: ${label.length} chars`);
    assert.equal(/\d/.test(label), false, 'label contains version numbers');
    assert.ok(label.includes('Firefox') || label.includes('Chrome') || label.includes('Safari') || label.includes('Edge'),
      'label does not contain browser family');
  } finally {
    // Restore original userAgent
    if (originalUA !== undefined) {
      Object.defineProperty(globalThis, 'navigator', {
        value: { userAgent: originalUA },
        writable: true,
        configurable: true,
      });
    }
  }
});
