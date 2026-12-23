// The gain bars measure from the room, as the app's do (LevelMeter.kt and NoiseFloor.kt): a steady noise lights no bar,
// a voice above it does, the shown value falls gently, and each take learns its room anew. The clock and the analyser
// are fakes, so every step of the meter is driven by hand.

import test from 'node:test';
import assert from 'node:assert/strict';
import { createRoomMeter, litCount } from '../../main/resources/web/js/mic-level.js';
import { createCapture } from '../../main/resources/web/js/mic-capture.js';

const STEP = (1067 / 16000) * 1000;

// An analyser whose samples all stand at one level in dBFS; -Infinity is digital silence.
function room(dbfs) {
  const analyser = { fftSize: 256, dbfs, getFloatTimeDomainData: (target) => target.fill(10 ** (analyser.dbfs / 20)) };
  return analyser;
}

function meter(dbfs) {
  const clock = { at: 1000 };
  const analyser = room(dbfs);
  const one = createRoomMeter(() => clock.at);
  return {
    analyser,
    at: (ms) => { clock.at += ms; return one.read(analyser); },
    // Runs the updates of some seconds and returns every value shown on the way.
    run(seconds) { const seen = []; for (let i = 0; i < Math.round((seconds * 1000) / STEP); i += 1) seen.push(this.at(STEP + 0.001)); return seen; },
  };
}
const near = (value, want, what) => assert.ok(Math.abs(value - want) < 0.005, `${what}: ${value} is not ${want}`);

test('a steady noise of the room lights no bar, from the first moment on', () => {
  for (const noise of [-58, -55, -50, -45, -40, -35, -30]) {
    const lit = meter(noise).run(3).map((level) => litCount(level, 6));
    assert.equal(Math.max(...lit), 0, `a steady noise of ${noise} dBFS lights bars`);
  }
});

test('a voice is measured from 8 dB above the room up to -6 dBFS', () => {
  const one = meter(-50);
  one.run(1);
  one.analyser.dbfs = -20;
  // The zero point is -42 dBFS, a little higher once the room has risen by one step.
  near(one.at(STEP + 0.001), 22 / 36, 'a voice of -20 dBFS in a room of -50 dBFS');
  one.analyser.dbfs = -6;
  near(one.at(STEP + 0.001), 1, 'a voice at the ceiling');
});

test('a loud start leaves 12 dB of span, so a shout lights every bar', () => {
  near(meter(-6).at(0), 1, 'a first sound of -6 dBFS');
  near(meter(-12).at(0), 0.5, 'a first sound of -12 dBFS');
});

test('the shown value falls at most a twelfth at each step and rises at once', () => {
  const one = meter(-50);
  one.run(1);
  one.analyser.dbfs = -6;
  near(one.at(STEP + 0.001), 1, 'the rise');
  one.analyser.dbfs = -50;
  near(one.at(STEP + 0.001), 11 / 12, 'the first step down');
  near(one.at(STEP + 0.001), 10 / 12, 'the second step down');
  assert.equal(one.run(1).at(-1), 0, 'the bars do not go dark after the voice');
});

test('the value moves about fifteen times a second, however often the page draws', () => {
  const one = meter(-50);
  one.run(1);
  one.analyser.dbfs = -20;
  const seen = [];
  for (let i = 0; i < 60; i += 1) { one.analyser.dbfs = -20 - (i % 2); seen.push(one.at(1000 / 60)); }
  const moves = seen.filter((value, i) => i > 0 && value !== seen[i - 1]).length;
  assert.ok(moves >= 5 && moves <= 15, `the value moved ${moves} times in a second`);
});

test('the room is followed: down 30 dB in a second, up 1 dB in a second', () => {
  const down = meter(-30);
  down.run(1);
  down.analyser.dbfs = -55;
  down.run(1);
  down.analyser.dbfs = -40;
  assert.ok(down.at(STEP + 0.001) > 0, 'a room that goes quiet keeps the zero point of the loud room');
  const up = meter(-50);
  up.run(1);
  up.analyser.dbfs = -38;
  const levels = up.run(6);
  assert.ok(levels[0] > 0, 'a louder room is not seen at first');
  assert.equal(levels.at(-1), 0, 'a room that stays louder keeps its bars lit');
});

test('digital silence is no information about the room and shows nothing', () => {
  const one = meter(-Infinity);
  assert.deepEqual([...new Set(one.run(1))], [0]);
  one.analyser.dbfs = -40;
  assert.equal(one.at(STEP + 0.001), 0, 'the first sound after silence is not taken as the room');
});

test('a take of the capture measures from its own room, and the next take learns a new one', async () => {
  const clock = { at: 0 };
  const analyser = room(-40);
  const node = { connect() {}, disconnect() {} };
  class Context {
    constructor() { this.sampleRate = 16000; this.destination = {}; }
    createMediaStreamSource() { return { ...node }; }
    createScriptProcessor() { return { ...node }; }
    createAnalyser() { return { ...node, fftSize: 256, getFloatTimeDomainData: (target) => analyser.getFloatTimeDomainData(target) }; }
    close() {}
  }
  const stream = { getAudioTracks: () => [{}], getTracks: () => [{ stop() {} }] };
  const capture = createCapture({ getUserMedia: async () => stream, AudioContext: Context, now: () => clock.at });
  const levels = () => { const seen = []; for (let i = 0; i < 20; i += 1) { clock.at += STEP + 0.001; seen.push(capture.level()); } return Math.max(...seen); };
  assert.equal(await capture.start(), null);
  assert.equal(levels(), 0, 'a room of -40 dBFS lights bars');
  capture.stop();
  analyser.dbfs = -30;
  assert.equal(await capture.start(), null);
  assert.equal(levels(), 0, 'the second take measures from the room of the first');
  capture.stop();
});

// The last value a fresh meter shows after one step at each level given. The reading at the start comes first.
function after(...levels) {
  const one = meter(levels[0]);
  one.at(0);
  return levels.map((dbfs) => { one.analyser.dbfs = dbfs; return one.at(STEP + 0.001); }).at(-1);
}
const times = (count, dbfs) => new Array(count).fill(dbfs);
const exact = (value, want, what) => assert.ok(Math.abs(value - want) < 0.0001, `${what}: ${value} is not ${want}`);

test('the reading at the start of a take, when the analyser is hardly filled, does not set the room', () => {
  const one = meter(-58);
  assert.equal(one.at(0), 0);
  one.analyser.dbfs = -46;
  assert.equal(Math.max(...one.run(1)), 0, 'the noise of the room lights a bar');
});

test('the room of the first half second is the lower median of its levels', () => {
  exact(after(-50, -30), 12 / 36, 'the lower of two');
  assert.equal(after(-40, -58, -40), 0, 'the middle one of three');
});

test('the seventh step belongs to the first half second, the eighth moves the floor by one step', () => {
  exact(after(...times(3, -40), ...times(3, -60), -40, -20), 0.460155, 'seven levels in the median');
  exact(after(...times(7, -40), -60, -20), 0.498817, 'the eighth level');
});

test('after the first half second the floor falls by 30 dB and rises by 1 dB in a second', () => {
  exact(after(...times(7, -30), ...times(5, -55), -20), 0.460219, 'the fall');
  exact(after(...times(15, -50), ...times(45, -20)), 0.575744, 'the rise');
});

test('the floor never goes under the bottom of the bar', () => {
  exact(after(-80, -50), 2 / 46, 'a sound of -50 dBFS after a level of -80 dBFS');
});

test('the steps keep their pace at every frame rate, and a page that slept takes one step', () => {
  for (const rate of [30, 60, 120]) {
    const clock = { at: 0 };
    let reads = 0;
    const analyser = { fftSize: 4, getFloatTimeDomainData: (target) => { reads += 1; target.fill(0.01); } };
    const one = createRoomMeter(() => clock.at);
    for (let frame = 0; frame <= rate * 10; frame += 1) { clock.at = (frame * 1000) / rate; one.read(analyser); }
    assert.equal(reads, 150, `readings in ten seconds at ${rate} frames a second`);
  }
  const one = meter(-6);
  exact(one.at(STEP + 0.001), 1, 'a loud sound');
  one.analyser.dbfs = -Infinity;
  exact(one.at(STEP * 100.5), 11 / 12, 'the step after the sleep');
  exact(one.at(1), 11 / 12, 'the frame after it');
});
