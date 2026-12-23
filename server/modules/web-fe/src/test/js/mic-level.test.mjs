// The gain-bar level tests. litCount is the app's own rule (LedMeter.lit in the
// overlay module), meterSegments reads the segment count the tokens publish, and
// levelOf turns an analyser's time-domain samples into a level from 0 to 1. The
// tests use fakes only: a fake document root and fake analysers.

import test from 'node:test';
import assert from 'node:assert/strict';
import { glowStrength, litCount, levelOf, meterSegments, smoothLevel } from '../../main/resources/web/js/mic-level.js';

// A fake document with a root element. The module reads the tokens from the root
// through getComputedStyle, which tests install as a global for the call.
function fakeDoc() {
  return { documentElement: {} };
}

// Installs a getComputedStyle that answers the given tokens for the root, runs
// the callback, and restores the previous global.
function withComputed(tokens, run) {
  const previous = globalThis.getComputedStyle;
  globalThis.getComputedStyle = () => ({
    getPropertyValue: (name) => tokens[name] ?? '',
  });
  try {
    return run();
  } finally {
    if (previous === undefined) delete globalThis.getComputedStyle;
    else globalThis.getComputedStyle = previous;
  }
}

test('litCount: silence, zero and below, and not-a-number light nothing', () => {
  assert.equal(litCount(0, 6), 0);
  assert.equal(litCount(-1, 6), 0);
  assert.equal(litCount(NaN, 6), 0);
  assert.equal(litCount(undefined, 6), 0);
});

test('litCount: a level of 1 or more lights every segment', () => {
  assert.equal(litCount(1, 6), 6);
  assert.equal(litCount(1.2, 6), 6);
});

test('litCount: a middle level is the level times the segments, taken up', () => {
  assert.equal(litCount(0.5, 6), 3);
  assert.equal(litCount(0.01, 6), 1, 'any sound at all lights the first segment');
  assert.equal(litCount(0.5, 16), 8);
});

test('litCount: no whole segment count above zero gives zero', () => {
  assert.equal(litCount(0.5, 0), 0);
  assert.equal(litCount(1, 0), 0);
  assert.equal(litCount(0.5, 2.5), 0);
  assert.equal(litCount(0.5, '6'), 0);
  assert.equal(litCount(0.5, NaN), 0);
});

test('litCount: the segment counts the tokens can publish light the app way', () => {
  assert.equal(litCount(1, 16), 16);
  assert.equal(litCount(0.99, 6), 6);
});

test('meterSegments: a whole number above zero from the root token', () => {
  withComputed({ '--mic-meter-segments': '6' }, () => {
    assert.equal(meterSegments(fakeDoc()), 6);
  });
});

test('meterSegments: a missing, empty, text or fractional token gives zero, never a fallback', () => {
  withComputed({}, () => assert.equal(meterSegments(fakeDoc()), 0));
  withComputed({ '--mic-meter-segments': '' }, () => assert.equal(meterSegments(fakeDoc()), 0));
  withComputed({ '--mic-meter-segments': 'x' }, () => assert.equal(meterSegments(fakeDoc()), 0));
  withComputed({ '--mic-meter-segments': '2.5' }, () => assert.equal(meterSegments(fakeDoc()), 0));
  withComputed({ '--mic-meter-segments': '0' }, () => assert.equal(meterSegments(fakeDoc()), 0));
});

test('levelOf: silence is 0, a missing analyser is 0', () => {
  const silent = fakeAnalyser(new Float32Array(256));
  assert.equal(levelOf(silent), 0);
  assert.equal(levelOf(null), 0);
  assert.equal(levelOf(undefined), 0);
});

test('levelOf: a full-scale square wave reads 1', () => {
  const square = new Float32Array(256);
  for (let index = 0; index < square.length; index += 1) square[index] = index % 2 === 0 ? 1 : -1;
  assert.ok(Math.abs(levelOf(fakeAnalyser(square)) - 1) < 0.000001);
});

test('levelOf: a sine of 0.5 amplitude reads about 0.354 (RMS of a sine)', () => {
  const sine = new Float32Array(256);
  for (let index = 0; index < sine.length; index += 1) sine[index] = 0.5 * Math.sin((2 * Math.PI * index) / 64);
  const level = levelOf(fakeAnalyser(sine));
  assert.ok(Math.abs(level - 0.9438722) < 0.000001, 'the level read ' + level);
});

test('levelOf: the level is clamped to 0..1', () => {
  const loud = new Float32Array(256).fill(3);
  assert.equal(levelOf(fakeAnalyser(loud)), 1);
});

test('levelOf: a constant 0.5 reads 0.9996185, the bar is in dBFS and not linear', () => {
  const half = new Float32Array(256).fill(0.5);
  const level = levelOf(fakeAnalyser(half));
  assert.ok(Math.abs(level - 0.9996185) < 0.000001, 'the level read ' + level);
});

test('levelOf: at the floor, -60 dBFS, the level is 0', () => {
  const floor = new Float32Array(256).fill(0.001);
  const level = levelOf(fakeAnalyser(floor));
  assert.ok(Math.abs(level) < 0.000001, 'the level read ' + level);
});

test('levelOf: below the floor the level is 0 exactly', () => {
  const under = new Float32Array(256).fill(0.0009);
  assert.equal(levelOf(fakeAnalyser(under)), 0);
});

test('levelOf: -33 dBFS, the middle of the bar, reads 0.5', () => {
  const middle = new Float32Array(256).fill(10 ** (-33 / 20));
  const level = levelOf(fakeAnalyser(middle));
  assert.ok(Math.abs(level - 0.5) < 0.000001, 'the level read ' + level);
});

test('levelOf: a constant 0.1, -20 dBFS, reads 40/54 of the bar', () => {
  const quiet = new Float32Array(256).fill(0.1);
  const level = levelOf(fakeAnalyser(quiet));
  assert.ok(Math.abs(level - 40 / 54) < 0.000001, 'the level read ' + level);
});

test('levelOf: -6 dBFS, the ceiling, reads 1', () => {
  const top = new Float32Array(256).fill(10 ** (-6 / 20));
  const level = levelOf(fakeAnalyser(top));
  assert.ok(Math.abs(level - 1) < 0.000001, 'the level read ' + level);
});

// A fake analyser with a fftSize and the time-domain read the module calls.
function fakeAnalyser(samples) {
  return {
    fftSize: samples.length,
    getFloatTimeDomainData(target) {
      target.set(samples.subarray(0, target.length));
    },
  };
}

test('smoothLevel: one step of a fifteenth of a second is the app step, up 0.35 and down 0.08 of the gap', () => {
  assert.ok(Math.abs(smoothLevel(0, 1, 1 / 15) - 0.35) < 1e-9);
  assert.ok(Math.abs(smoothLevel(1, 0, 1 / 15) - 0.92) < 1e-9);
  assert.ok(Math.abs(smoothLevel(smoothLevel(0, 1, 1 / 30), 1, 1 / 30) - 0.35) < 1e-9, 'two half steps are not one step');
});

test('smoothLevel: no time or a time that is no number leaves the level, a level that is no number reads as silence', () => {
  assert.equal(smoothLevel(0.4, 1, 0), 0.4);
  assert.equal(smoothLevel(0.4, 1, NaN), 0.4);
  assert.equal(smoothLevel(0.4, 1, -1), 0.4);
  assert.ok(smoothLevel(0.4, NaN, 1 / 15) < 0.4);
});

test('glowStrength: 0.6 at silence, 1 at the top, a straight line between and never outside', () => {
  assert.equal(glowStrength(0), 0.6);
  assert.equal(glowStrength(1), 1);
  assert.equal(glowStrength(0.5), 0.8);
  assert.equal(glowStrength(-3), 0.6);
  assert.equal(glowStrength(9), 1);
});
