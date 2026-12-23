// Microphone capture: the take the page records, in 16 kHz mono.
//
// The browser pieces are handed in: the stream request, the audio context
// factory, the worklet node factory and the worklet path, so a test can drive
// the whole graph with fakes. The worklet path is the first choice; the
// script processor is the fallback when the worklet is not there. Samples
// arrive as Float32Array, leave as Int16Array at the take rate, and the
// encoder packs them. It throws nothing: every refusal is a frozen answer with
// a reason. No DOM, no network and no storage of its own: the flow owns those.

import { SAMPLE_RATE } from './mic-wav.js';
import { createRoomMeter } from './mic-level.js';

// The worklet module the page loads through audioWorklet.addModule. It is a
// served file of its own, not a blob, so the page's script-src 'self' covers
// the load and the served tree holds the bytes the worklet runs.
export const WORKLET_PATH = 'js/mic-worklet.js';

// The processor name the worklet registers and the capture node asks for.
export const PROCESSOR_NAME = 'mic-processor';

// The script processor buffer size, in render quantum frames.
const FALLBACK_BUFFER = 4096;

// Every refusal, by reason. The answer carries the reason and no samples.
export const REFUSALS = Object.freeze({
  NO_STREAM: Object.freeze({ ok: false, reason: 'no-stream', samples: null }),
  NO_AUDIO: Object.freeze({ ok: false, reason: 'no-audio', samples: null }),
  REFUSED: Object.freeze({ ok: false, reason: 'refused', samples: null }),
  NO_CONTEXT: Object.freeze({ ok: false, reason: 'no-context', samples: null }),
  NO_SOURCE: Object.freeze({ ok: false, reason: 'no-source', samples: null }),
});

// One channel of a take, averaged when the stream carries more than one.
function monoChannel(channels) {
  if (channels.length === 0) return new Float32Array(0);
  if (channels.length === 1) return Float32Array.from(channels[0]);
  const width = channels[0].length;
  const out = new Float32Array(width);
  for (let frame = 0; frame < width; frame += 1) {
    let sum = 0;
    for (let channel = 0; channel < channels.length; channel += 1) {
      sum += channels[channel][frame];
    }
    out[frame] = sum / channels.length;
  }
  return out;
}

// Linear interpolation onto the take rate. A take at the take rate is copied
// as it is, and an empty take stays empty.
export function resample(input, fromRate) {
  if (!input || input.length === 0) return new Float32Array(0);
  const rate = Number(fromRate);
  if (!isFinite(rate) || rate <= 0) return Float32Array.from(input);
  if (rate === SAMPLE_RATE) return Float32Array.from(input);
  const ratio = rate / SAMPLE_RATE;
  const frames = Math.max(1, Math.round(input.length / ratio));
  const out = new Float32Array(frames);
  for (let frame = 0; frame < frames; frame += 1) {
    const at = frame * ratio;
    const low = Math.floor(at);
    const high = Math.min(low + 1, input.length - 1);
    const blend = at - low;
    out[frame] = input[low] + (input[high] - input[low]) * blend;
  }
  return out;
}

// Unit samples to sixteen-bit signed samples, clamped at both ends. A sample
// that is not a number becomes silence rather than a garbage byte.
export function toPcm16(input) {
  const out = new Int16Array(input.length);
  for (let index = 0; index < input.length; index += 1) {
    const value = input[index];
    if (!isFinite(value)) {
      out[index] = 0;
      continue;
    }
    const clamped = value > 1 ? 1 : (value < -1 ? -1 : value);
    const scaled = clamped < 0 ? clamped * 32768 : clamped * 32767;
    out[index] = Math.round(scaled);
  }
  return out;
}

// The graph: stream in, samples out. The node runs through a silent sink
// (gain 0) to the destination, so the graph runs and the microphone is never
// played back into the room.
export function createCapture(deps) {
  const request = deps && deps.getUserMedia;
  const factory = deps && deps.AudioContext;
  const nodeFactory = deps && deps.AudioWorkletNode;
  const path = (deps && deps.workletPath) || WORKLET_PATH;
  const now = deps && typeof deps.now === 'function' ? deps.now : () => performance.now();
  const collected = [];
  let running = false;
  let context = null;
  let source = null;
  let node = null;
  let stream = null;
  let sink = null;
  let analyser = null;
  let meter = null;

  // Stop every track the stream carries, so the microphone is quiet once the
  // take ends or a refusal follows the stream. A stream without getTracks is
  // dropped without a stop call; the closure stream is cleared either way.
  function releaseStream() {
    if (!stream) return;
    if (typeof stream.getTracks === 'function') {
      stream.getTracks().forEach((track) => track.stop());
    }
    stream = null;
  }

  function detach() {
    if (node) {
      if (node.port) node.port.onmessage = null;
      if (node.onaudioprocess) node.onaudioprocess = null;
      if (typeof node.disconnect === 'function') node.disconnect();
      node = null;
    }
    if (sink) {
      if (typeof sink.disconnect === 'function') sink.disconnect();
      sink = null;
    }
    if (analyser && typeof analyser.disconnect === 'function') analyser.disconnect();
    analyser = null;
    meter = null;
    if (source && typeof source.disconnect === 'function') source.disconnect();
    source = null;
    if (context && typeof context.close === 'function') context.close();
    context = null;
    releaseStream();
    running = false;
  }

  function take(channels) {
    return toPcm16(resample(monoChannel(channels), context ? context.sampleRate : SAMPLE_RATE));
  }

  async function start() {
    if (typeof request !== 'function') return REFUSALS.NO_STREAM;
    if (typeof factory !== 'function') return REFUSALS.NO_CONTEXT;
    try {
      stream = await request({ audio: true });
    } catch (error) {
      return REFUSALS.REFUSED;
    }
    if (!stream) return REFUSALS.NO_STREAM;
    const tracks = typeof stream.getAudioTracks === 'function' ? stream.getAudioTracks() : [];
    if (tracks.length === 0) {
      releaseStream();
      return REFUSALS.NO_AUDIO;
    }
    let made = null;
    try {
      made = new factory();
    } catch (error) {
      releaseStream();
      return REFUSALS.NO_CONTEXT;
    }
    context = made;
    if (typeof context.createMediaStreamSource !== 'function') {
      detach();
      return REFUSALS.NO_SOURCE;
    }
    source = context.createMediaStreamSource(stream);
    const worklet = context.audioWorklet;
    if (worklet && typeof worklet.addModule === 'function' && typeof nodeFactory === 'function') {
      try {
        await worklet.addModule(path);
        node = new nodeFactory(context, PROCESSOR_NAME);
        node.port.onmessage = (event) => {
          collected.push(Float32Array.from(event.data));
        };
      } catch (error) {
        // The worklet is not available, so the script processor takes the take.
        node = null;
      }
    }
    if (!node) {
      if (typeof context.createScriptProcessor !== 'function') {
        detach();
        return REFUSALS.NO_SOURCE;
      }
      node = context.createScriptProcessor(FALLBACK_BUFFER, 1, 1);
      node.onaudioprocess = (event) => {
        collected.push(Float32Array.from(event.inputBuffer.getChannelData(0)));
      };
    }
    if (typeof source.connect === 'function') source.connect(node);
    // The level analyser hangs off the same source node, so the level comes
    // from the take's own stream and no second microphone request is made.
    if (typeof context.createAnalyser === 'function') {
      analyser = context.createAnalyser();
      meter = createRoomMeter(now);
      if (typeof source.connect === 'function') source.connect(analyser);
    }
    // The node runs only when it reaches a destination. The sink is silent
    // (gain 0), so nothing plays back into the room. A context without
    // createGain skips the sink; the graph then runs as it did before.
    if (typeof context.createGain === 'function') {
      sink = context.createGain();
      sink.gain.value = 0;
      if (typeof node.connect === 'function') node.connect(sink);
      if (analyser && typeof analyser.connect === 'function') analyser.connect(sink);
      if (typeof sink.connect === 'function') sink.connect(context.destination);
    }
    running = true;
    return null;
  }

  // The take's level above its room, 0..1. Zero when no take is running.
  function level() {
    if (!running || !analyser) return 0;
    return meter.read(analyser);
  }

  function stop() {
    if (!running) return null;
    const frames = collected.reduce((total, block) => total + block.length, 0);
    const merged = new Float32Array(frames);
    let at = 0;
    for (const block of collected) {
      merged.set(block, at);
      at += block.length;
    }
    collected.length = 0;
    const samples = take([merged]);
    detach();
    return samples;
  }

  return Object.freeze({ start, stop, level });
}
