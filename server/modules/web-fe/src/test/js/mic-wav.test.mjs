// The microphone WAV encoder tests. The encoder is a pure function over 16-bit
// PCM samples: it answers the bytes of a 16-bit WAV file, or null for every
// refusal. The tests pin the header fields, the little-endian sample bytes,
// the empty take, the refusals, and the purity of the module source. Every
// path is relative to this test file, as the assembled tree keeps the two
// folders at their original positions.

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { encodeWav } from '../../main/resources/web/js/mic-wav.js';

const MODULE_DIR = '../../main/resources/web/js';
const WAV_SOURCE = readFileSync(new URL(`${MODULE_DIR}/mic-wav.js`, import.meta.url), 'utf8');

// A sample take with a low byte, a high byte, the extremes and a run of values.
function take() {
  return Int16Array.of(0, 1, -1, 255, 256, -256, 32767, -32768, 1234, -4321);
}

// The answer read as text at a byte offset: the chunk id of a WAV file.
function chunkId(answer, at) {
  return String.fromCharCode(...answer.subarray(at, at + 4));
}

// A little-endian unsigned 32-bit read at a byte offset.
function uint32At(answer, at) {
  return (answer[at] | (answer[at + 1] << 8) | (answer[at + 2] << 16) | (answer[at + 3] << 24)) >>> 0;
}

// A little-endian unsigned 16-bit read at a byte offset.
function uint16At(answer, at) {
  return (answer[at] | (answer[at + 1] << 8)) >>> 0;
}

test('the answer opens with RIFF, WAVE and the size of the file minus eight', () => {
  const samples = take();
  const answer = encodeWav(samples);
  assert.ok(answer instanceof Uint8Array);
  assert.equal(chunkId(answer, 0), 'RIFF');
  assert.equal(chunkId(answer, 8), 'WAVE');
  assert.equal(uint32At(answer, 4), answer.length - 8);
});

test('the fmt chunk names the PCM form: format one, one channel, the take rate', () => {
  const answer = encodeWav(take());
  assert.equal(chunkId(answer, 12), 'fmt ');
  assert.equal(uint32At(answer, 16), 16);
  assert.equal(uint16At(answer, 20), 1);
  assert.equal(uint16At(answer, 22), 1);
  assert.equal(uint32At(answer, 24), 16000);
  assert.equal(uint32At(answer, 28), 32000);
  assert.equal(uint16At(answer, 32), 2);
  assert.equal(uint16At(answer, 34), 16);
});

test('the data chunk carries the samples as little-endian bytes, low byte first', () => {
  const answer = encodeWav(take());
  assert.equal(chunkId(answer, 36), 'data');
  assert.equal(uint32At(answer, 40), 20);
  const expected = Uint8Array.of(
    0x00, 0x00, 0x01, 0x00, 0xff, 0xff, 0xff, 0x00, 0x00, 0x01, 0x00, 0xff,
    0xff, 0x7f, 0x00, 0x80, 0xd2, 0x04, 0x1f, 0xef,
  );
  assert.deepEqual(Array.from(answer.subarray(44)), Array.from(expected));
});

test('the answer is the header plus two bytes for every sample', () => {
  for (const length of [0, 1, 10, 999]) {
    const answer = encodeWav(new Int16Array(length));
    assert.equal(answer.length, 44 + length * 2);
    assert.equal(uint32At(answer, 40), length * 2);
  }
});

test('an empty take answers a file whose data chunk is empty', () => {
  const answer = encodeWav(new Int16Array(0));
  assert.equal(answer.length, 44);
  assert.equal(uint32At(answer, 40), 0);
  assert.equal(uint32At(answer, 4), 36);
});

test('the data chunk gives the samples back byte for byte', () => {
  const samples = take();
  const answer = encodeWav(samples);
  const back = new Int16Array(answer.buffer, answer.byteOffset + 44, samples.length);
  assert.deepEqual(Array.from(back), Array.from(samples));
});

test('encodeWav refuses an input that is not an Int16Array', () => {
  const bad = [
    null, undefined, 'text', {}, [], new ArrayBuffer(8), new Uint8Array(4),
    new Float32Array(4), new Int8Array(4), new Int32Array(4), new Uint16Array(4),
  ];
  for (const value of bad) {
    assert.equal(encodeWav(value), null);
  }
});

test('encodeWav throws nothing: every refusal is a null', () => {
  let answer;
  assert.doesNotThrow(() => { answer = encodeWav(null); });
  assert.equal(answer, null);
  assert.doesNotThrow(() => { answer = encodeWav('nope'); });
  assert.equal(answer, null);
});

test('the encoder module holds no DOM, storage or network code of its own', () => {
  const forbidden = ['document.', 'window.', 'localStorage', 'sessionStorage', 'fetch(', 'XMLHttpRequest', 'setTimeout'];
  // Control: the scan reads the source text, so it ran over real code and not an empty text.
  assert.ok(WAV_SOURCE.includes('export function encodeWav('), 'the wav source is read');
  for (const token of forbidden) {
    assert.equal(WAV_SOURCE.includes(token), false, token);
  }
});
