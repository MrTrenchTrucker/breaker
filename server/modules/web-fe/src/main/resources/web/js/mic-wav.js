// Microphone WAV encode: 16-bit PCM samples in, 16-bit WAV bytes out.
//
// The take is 16 kHz mono 16-bit PCM; the capture step resamples before the
// encode, so this module only packs bytes. The answer is a Uint8Array holding
// a RIFF header, one fmt chunk pinning the PCM form and one data chunk, or
// null for every refusal. It throws nothing. No DOM, no network and no
// storage: the flow owns those.

export const SAMPLE_RATE = 16000;
export const CHANNELS = 1;

// The PCM form of the fmt chunk: format one, sixteen bits a sample, two bytes
// a frame. The header is 44 bytes: RIFF plus WAVE, fmt and data chunks.
const FORMAT_PCM = 1;
const BITS_PER_SAMPLE = 16;
const HEADER_BYTES = 44;

function putText(bytes, at, text) {
  for (let i = 0; i < text.length; i += 1) {
    bytes[at + i] = text.charCodeAt(i);
  }
}

function putUint16(bytes, at, value) {
  bytes[at] = value & 0xff;
  bytes[at + 1] = (value >>> 8) & 0xff;
}

function putUint32(bytes, at, value) {
  bytes[at] = value & 0xff;
  bytes[at + 1] = (value >>> 8) & 0xff;
  bytes[at + 2] = (value >>> 16) & 0xff;
  bytes[at + 3] = (value >>> 24) & 0xff;
}

export function encodeWav(samples) {
  if (!(samples instanceof Int16Array)) return null;
  const dataBytes = samples.length * 2;
  const bytes = new Uint8Array(HEADER_BYTES + dataBytes);
  putText(bytes, 0, 'RIFF');
  putUint32(bytes, 4, HEADER_BYTES - 8 + dataBytes);
  putText(bytes, 8, 'WAVE');
  putText(bytes, 12, 'fmt ');
  putUint32(bytes, 16, 16);
  putUint16(bytes, 20, FORMAT_PCM);
  putUint16(bytes, 22, CHANNELS);
  putUint32(bytes, 24, SAMPLE_RATE);
  putUint32(bytes, 28, SAMPLE_RATE * CHANNELS * (BITS_PER_SAMPLE / 8));
  putUint16(bytes, 32, CHANNELS * (BITS_PER_SAMPLE / 8));
  putUint16(bytes, 34, BITS_PER_SAMPLE);
  putText(bytes, 36, 'data');
  putUint32(bytes, 40, dataBytes);
  for (let i = 0; i < samples.length; i += 1) {
    const value = samples[i];
    bytes[HEADER_BYTES + i * 2] = value & 0xff;
    bytes[HEADER_BYTES + i * 2 + 1] = (value >> 8) & 0xff;
  }
  return bytes;
}
