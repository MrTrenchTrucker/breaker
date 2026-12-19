// The microphone capture tests. The capture core is driven with fakes: a fake
// stream request, a fake audio context, a fake worklet node and a fake script
// processor node, so the whole graph runs without a browser. The tests pin the
// served worklet file, the resample onto the take rate, the sixteen-bit
// conversion, the graph wiring, the fallback path and the refusals, and the
// purity of the module source. Every path is relative to this test file, as
// the assembled tree keeps the folders at their original positions.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import {
  PROCESSOR_NAME,
  REFUSALS,
  WORKLET_PATH,
  createCapture,
  resample,
  toPcm16,
} from '../../main/resources/web/js/mic-capture.js';
import { SAMPLE_RATE, encodeWav } from '../../main/resources/web/js/mic-wav.js';

const WEB_ROOT = '../../main/resources/web';
const WORKLET_FILE = new URL(`${WEB_ROOT}/${WORKLET_PATH}`, import.meta.url);
const CAPTURE_SOURCE = readFileSync(new URL('../../main/resources/web/js/mic-capture.js', import.meta.url), 'utf8');
const WORKLET_SOURCE = readFileSync(WORKLET_FILE, 'utf8');

// A fake graph: a stream, a context, a worklet node, a script processor node
// and a silent sink gain. Every call is recorded so a test can assert on the
// wiring. The stream carries tracks that count stop calls, so a test can watch
// the microphone go quiet when the take ends or a refusal follows the stream.
function harness({ rate = SAMPLE_RATE, worklet = true, workletFails = false, tracks = 1, refuse = null, processor = true } = {}) {
  const calls = [];
  const made = [];
  const streamTracks = [];
  const gains = [];
  const destination = { kind: 'destination' };
  if (tracks !== 0) {
    for (let index = 0; index < 2; index += 1) {
      const track = { kind: 'audio', stopped: 0 };
      track.stop = () => { track.stopped += 1; };
      streamTracks.push(track);
    }
  }
  const stream = {
    getAudioTracks: () => (tracks === 0 ? [] : [{ kind: 'audio' }]),
    getTracks: () => streamTracks.slice(),
  };

  function getUserMedia(constraints) {
    calls.push({ request: constraints });
    return refuse ? Promise.reject(refuse) : Promise.resolve(stream);
  }

  class WorkletNode {
    constructor(context, name) {
      this.port = { onmessage: null };
      this.links = [];
      this.cut = false;
      made.push({ kind: 'worklet', name, node: this });
    }
    connect(target) {
      this.links.push(target);
    }
    disconnect() {
      this.cut = true;
    }
    emit(block) {
      if (this.port.onmessage) this.port.onmessage({ data: block });
    }
  }

  class ScriptNode {
    constructor(size, inputs, outputs) {
      this.size = size;
      this.onaudioprocess = null;
      this.links = [];
      this.cut = false;
      made.push({ kind: 'script', node: this });
    }
    connect(target) {
      this.links.push(target);
    }
    disconnect() {
      this.cut = true;
    }
    emit(channel) {
      if (this.onaudioprocess) this.onaudioprocess({ inputBuffer: { getChannelData: () => channel } });
    }
  }

  function AudioContext() {
    this.sampleRate = rate;
    this.closed = false;
    calls.push({ context: rate });
    this.audioWorklet = worklet
      ? {
          addModule: (url) => {
            calls.push({ addModule: url });
            return workletFails ? Promise.reject(new Error('worklet unavailable')) : Promise.resolve();
          },
        }
      : undefined;
    this.createMediaStreamSource = (source) => {
      calls.push({ source });
      return { connect: (target) => calls.push({ link: target }), disconnect: () => {} };
    };
    this.createScriptProcessor = processor
      ? (size, inputs, outputs) => new ScriptNode(size, inputs, outputs)
      : undefined;
    this.destination = destination;
    this.createGain = () => {
      const gain = { gain: { value: 1 }, links: [], cut: false };
      gain.connect = (target) => { gain.links.push(target); };
      gain.disconnect = () => { gain.cut = true; };
      gains.push(gain);
      return gain;
    };
    this.close = () => {
      this.closed = true;
      calls.push({ closed: true });
      return Promise.resolve();
    };
  }

  return { calls, made, gains, destination, streamTracks, getUserMedia, AudioContext, AudioWorkletNode: WorkletNode };
}

// A take of the given length, every sample at the given level.
function take(length, level) {
  const out = new Float32Array(length);
  out.fill(level);
  return out;
}

// Every line of a text that holds one of the tokens, as "line:token".
function scanFor(tokens, text) {
  const hits = [];
  const lines = text.split('\n');
  for (let index = 0; index < lines.length; index += 1) {
    for (const token of tokens) {
      if (lines[index].includes(token)) hits.push(`${index + 1}:${token}`);
    }
  }
  return hits;
}

const RECORDING_TOKENS = ['MediaRecorder'];
const PAGE_TOKENS = ['document.', 'window.', 'fetch(', 'XMLHttpRequest', 'localStorage', 'sessionStorage', 'setTimeout'];
const SINK_TOKENS = ['.destination'];

test('the worklet path the capture module loads is a served file', () => {
  assert.ok(existsSync(WORKLET_FILE), 'the worklet file is missing from the served tree');
  assert.ok(WORKLET_SOURCE.includes('registerProcessor'), 'the served worklet file registers no processor');
});

test('the processor name the capture module asks for is the name the worklet registers', () => {
  assert.ok(
    WORKLET_SOURCE.includes(`registerProcessor('${PROCESSOR_NAME}'`),
    'the worklet registers a name the capture module does not ask for',
  );
});

test('the capture modules name no recording element', () => {
  assert.deepEqual(scanFor(RECORDING_TOKENS, CAPTURE_SOURCE), []);
  assert.deepEqual(scanFor(RECORDING_TOKENS, WORKLET_SOURCE), []);
  assert.ok(scanFor(RECORDING_TOKENS, '// MediaRecorder').length > 0, 'the scan missed a planted line');
});

test('the capture modules hold no page, network, storage or speaker token', () => {
  assert.deepEqual(scanFor(PAGE_TOKENS, CAPTURE_SOURCE), []);
  assert.deepEqual(scanFor(PAGE_TOKENS, WORKLET_SOURCE), []);
  assert.ok(scanFor(PAGE_TOKENS, '// window.location').length > 0, 'the scan missed a planted line');
  // The one destination use is the silent sink: gain 0, so nothing plays back.
  const sinkHits = scanFor(SINK_TOKENS, CAPTURE_SOURCE);
  assert.ok(sinkHits.length > 0, 'the capture module holds no silent sink');
  for (const hit of sinkHits) {
    const line = CAPTURE_SOURCE.split('\n')[Number(hit.split(':')[0]) - 1];
    assert.ok(line.includes('sink'), 'the destination use is not the silent sink: ' + line);
  }
  assert.ok(CAPTURE_SOURCE.includes('sink.gain.value = 0'), 'the sink is not silent (gain 0)');
});

test('a take at the take rate is copied unchanged', () => {
  const input = Float32Array.of(0.1, -0.2, 0.3);
  assert.deepEqual(Array.from(resample(input, SAMPLE_RATE)), Array.from(input));
});

test('a take at the device rate lands on the take rate length', () => {
  const out = resample(take(300, 0.5), 48000);
  assert.equal(out.length, 100);
  assert.ok(Math.abs(out[0] - 0.5) < 0.000001);
});

test('an empty take stays empty', () => {
  assert.equal(resample(new Float32Array(0), 48000).length, 0);
  assert.equal(toPcm16(new Float32Array(0)).length, 0);
});

test('a one-sample take survives the resample', () => {
  const out = resample(Float32Array.of(0.25), 48000);
  assert.equal(out.length, 1);
  assert.ok(Math.abs(out[0] - 0.25) < 0.000001);
});

test('the samples clamp at both ends and a sample that is not a number becomes silence', () => {
  const out = toPcm16(Float32Array.of(1, -1, 2, -2, NaN, 0.5));
  assert.equal(out[0], 32767);
  assert.equal(out[1], -32768);
  assert.equal(out[2], 32767);
  assert.equal(out[3], -32768);
  assert.equal(out[4], 0);
  assert.equal(out[5], 16384);
});

test('the worklet path feeds the node and the take leaves as samples the encoder accepts', async () => {
  const graph = harness({ rate: 48000 });
  const capture = createCapture(graph);
  assert.equal(await capture.start(), null);
  assert.equal(graph.calls.filter((call) => 'addModule' in call).length, 1);
  assert.equal(graph.calls.find((call) => 'addModule' in call).addModule, WORKLET_PATH);
  assert.equal(graph.made.length, 1);
  assert.equal(graph.made[0].kind, 'worklet');
  assert.equal(graph.made[0].name, PROCESSOR_NAME);
  for (let block = 0; block < 6; block += 1) {
    graph.made[0].node.emit(take(50, 0.5));
  }
  const samples = capture.stop();
  assert.ok(samples instanceof Int16Array);
  assert.equal(samples.length, 100);
  assert.ok(encodeWav(samples) instanceof Uint8Array);
});

test('the script processor takes the take when the worklet is not there', async () => {
  const graph = harness({ worklet: false });
  const capture = createCapture(graph);
  assert.equal(await capture.start(), null);
  assert.equal(graph.calls.filter((call) => 'addModule' in call).length, 0);
  assert.equal(graph.made.length, 1);
  assert.equal(graph.made[0].kind, 'script');
  graph.made[0].node.emit(Float32Array.of(0.5, -0.5));
  const samples = capture.stop();
  assert.ok(samples instanceof Int16Array);
  assert.equal(samples.length, 2);
});

test('the script processor takes the take when the worklet load fails', async () => {
  const graph = harness({ workletFails: true });
  const capture = createCapture(graph);
  assert.equal(await capture.start(), null);
  assert.equal(graph.made.length, 1);
  assert.equal(graph.made[0].kind, 'script');
  graph.made[0].node.emit(Float32Array.of(0.5));
  assert.ok(capture.stop() instanceof Int16Array);
});

test('the graph links the node only to the silent gain-0 sink, so the microphone is not played back', async () => {
  const graph = harness();
  const capture = createCapture(graph);
  assert.equal(await capture.start(), null);
  assert.equal(graph.gains.length, 1);
  const sink = graph.gains[0];
  assert.equal(sink.gain.value, 0, 'the sink is not silent');
  assert.deepEqual(graph.made[0].node.links, [sink]);
  assert.deepEqual(sink.links, [graph.destination]);
  capture.stop();
  assert.ok(graph.calls.some((call) => 'closed' in call));
});

test('the worklet path links the node to the silent sink and the sink to the destination', async () => {
  const graph = harness({ rate: 48000 });
  const capture = createCapture(graph);
  assert.equal(await capture.start(), null);
  assert.equal(graph.gains.length, 1);
  const sink = graph.gains[0];
  assert.equal(sink.gain.value, 0, 'the sink is not silent');
  assert.ok(graph.made[0].node.links.includes(sink), 'the worklet node is not linked to the silent sink');
  assert.ok(sink.links.includes(graph.destination), 'the sink is not linked to the destination');
  assert.ok(capture.stop() instanceof Int16Array);
});

test('the fallback path links the node to the silent sink and the sink to the destination', async () => {
  const graph = harness({ worklet: false });
  const capture = createCapture(graph);
  assert.equal(await capture.start(), null);
  assert.equal(graph.made[0].kind, 'script');
  assert.equal(graph.gains.length, 1);
  const sink = graph.gains[0];
  assert.equal(sink.gain.value, 0, 'the sink is not silent');
  assert.ok(graph.made[0].node.links.includes(sink), 'the script processor node is not linked to the silent sink');
  assert.ok(sink.links.includes(graph.destination), 'the sink is not linked to the destination');
  assert.ok(capture.stop() instanceof Int16Array);
});

test('stopping the take disconnects the silent sink', async () => {
  const graph = harness();
  const capture = createCapture(graph);
  assert.equal(await capture.start(), null);
  assert.equal(graph.gains.length, 1);
  const sink = graph.gains[0];
  assert.ok(capture.stop() instanceof Int16Array);
  assert.ok(sink.cut, 'the silent sink is not disconnected when the take stops');
});

test('a context without createGain still starts', async () => {
  const graph = harness();
  const capture = createCapture({
    getUserMedia: graph.getUserMedia,
    AudioContext: function () {
      graph.AudioContext.call(this);
      this.createGain = undefined;
    },
  });
  assert.equal(await capture.start(), null);
  assert.equal(graph.gains.length, 0, 'the module asked a context without createGain for a gain');
  assert.ok(capture.stop() instanceof Int16Array);
});

test('a refused stream answers the refusal and no samples', async () => {
  const capture = createCapture(harness({ refuse: new Error('denied') }));
  const answer = await capture.start();
  assert.equal(answer, REFUSALS.REFUSED);
  assert.equal(answer.reason, 'refused');
  assert.equal(answer.samples, null);
});

test('a stream without an audio track answers the refusal for no audio', async () => {
  const capture = createCapture(harness({ tracks: 0 }));
  const answer = await capture.start();
  assert.equal(answer, REFUSALS.NO_AUDIO);
  assert.equal(answer.samples, null);
});

test('stopping the take stops every stream track', async () => {
  const graph = harness();
  const capture = createCapture(graph);
  assert.equal(await capture.start(), null);
  assert.ok(capture.stop() instanceof Int16Array);
  assert.equal(graph.streamTracks.length, 2);
  for (const track of graph.streamTracks) {
    assert.equal(track.stopped, 1);
  }
});

test('a context factory that throws after the stream is obtained releases the stream tracks', async () => {
  const graph = harness();
  const capture = createCapture({
    getUserMedia: graph.getUserMedia,
    AudioContext: function () {
      throw new Error('context unavailable');
    },
  });
  const answer = await capture.start();
  assert.equal(answer, REFUSALS.NO_CONTEXT);
  assert.equal(answer.samples, null);
  assert.equal(graph.streamTracks.length, 2);
  for (const track of graph.streamTracks) {
    assert.equal(track.stopped, 1);
  }
});

test('a stream without an audio track releases its tracks', async () => {
  const tracks = [];
  for (let index = 0; index < 2; index += 1) {
    const track = { kind: 'audio', stopped: 0 };
    track.stop = () => { track.stopped += 1; };
    tracks.push(track);
  }
  const stream = { getAudioTracks: () => [], getTracks: () => tracks.slice() };
  const capture = createCapture({
    getUserMedia: () => Promise.resolve(stream),
    AudioContext: function () {
      this.sampleRate = SAMPLE_RATE;
    },
  });
  const answer = await capture.start();
  assert.equal(answer, REFUSALS.NO_AUDIO);
  assert.equal(answer.samples, null);
  for (const track of tracks) {
    assert.equal(track.stopped, 1);
  }
});

test('a missing stream request answers the refusal for no stream', async () => {
  const capture = createCapture({});
  const answer = await capture.start();
  assert.equal(answer, REFUSALS.NO_STREAM);
  assert.equal(answer.samples, null);
});

test('a missing context factory answers the refusal for no context', async () => {
  const graph = harness();
  const capture = createCapture({ getUserMedia: graph.getUserMedia });
  const answer = await capture.start();
  assert.equal(answer, REFUSALS.NO_CONTEXT);
  assert.equal(answer.samples, null);
});

test('a context that cannot make a source answers the refusal for no source', async () => {
  const graph = harness();
  const capture = createCapture({
    getUserMedia: graph.getUserMedia,
    AudioContext: function () {
      this.createMediaStreamSource = undefined;
    },
  });
  const answer = await capture.start();
  assert.equal(answer, REFUSALS.NO_SOURCE);
  assert.equal(answer.samples, null);
});

test('stopping before starting answers nothing', () => {
  const capture = createCapture(harness());
  assert.equal(capture.stop(), null);
});
