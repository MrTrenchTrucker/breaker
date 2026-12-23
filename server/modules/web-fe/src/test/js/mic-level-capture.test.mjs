// The take's level tests. The capture core gets an analyser on the same source
// node as the take, and level() reads it. The graph is driven with fakes: one
// stream request, one audio context, one analyser. The tests pin that the
// analyser is made once on the take's own context, that the source feeds it,
// that no second microphone request is made, and that level() is 0 outside a take.

import test from 'node:test';
import assert from 'node:assert/strict';
import { createCapture } from '../../main/resources/web/js/mic-capture.js';

// A fake graph with one stream, one context, one analyser and a worklet node.
// Every createAnalyser and connect call is recorded.
function harness({ samples = null } = {}) {
  const calls = [];
  const analysers = [];
  const sources = [];
  const stream = {
    getAudioTracks: () => [{ kind: 'audio' }],
    getTracks: () => [{ kind: 'audio', stop() {} }],
  };
  const getUserMedia = (constraints) => {
    calls.push({ request: constraints });
    return Promise.resolve(stream);
  };
  class WorkletNode {
    constructor() {
      this.port = { onmessage: null };
      this.links = [];
    }
    connect(target) {
      this.links.push(target);
    }
    disconnect() {}
  }
  function AudioContext() {
    this.sampleRate = 16000;
    this.destination = { kind: 'destination' };
    this.audioWorklet = {
      addModule: () => Promise.resolve(),
    };
    this.createMediaStreamSource = (input) => {
      const source = {
        input,
        links: [],
        connect(target) {
          this.links.push(target);
        },
        disconnect() {},
      };
      sources.push(source);
      return source;
    };
    this.createAnalyser = () => {
      const analyser = {
        fftSize: 256,
        getFloatTimeDomainData(target) {
          if (samples) target.set(samples.subarray(0, target.length));
          else target.fill(0);
        },
      };
      analysers.push({ analyser, context: this });
      return analyser;
    };
    this.createGain = () => ({ gain: { value: 1 }, connect() {}, disconnect() {} });
    this.close = () => Promise.resolve();
    calls.push({ context: this });
  }
  return { calls, analysers, sources, getUserMedia, AudioContext, AudioWorkletNode: WorkletNode };
}

// A square wave at full scale: the level of the take is 1.
function fullScale() {
  const out = new Float32Array(256);
  for (let index = 0; index < out.length; index += 1) out[index] = index % 2 === 0 ? 1 : -1;
  return out;
}

test('level() is 0 before a take starts', () => {
  const graph = harness({ samples: fullScale() });
  const capture = createCapture({ getUserMedia: graph.getUserMedia, AudioContext: graph.AudioContext, AudioWorkletNode: graph.AudioWorkletNode });
  assert.equal(capture.level(), 0);
});

test('a take makes one analyser on its own context and feeds it from the same source node', async () => {
  const graph = harness({ samples: fullScale() });
  const capture = createCapture({ getUserMedia: graph.getUserMedia, AudioContext: graph.AudioContext, AudioWorkletNode: graph.AudioWorkletNode });
  assert.equal(await capture.start(), null);
  assert.equal(graph.analysers.length, 1, 'the analyser count is not exactly one');
  assert.equal(graph.sources.length, 1);
  const { analyser, context } = graph.analysers[0];
  assert.equal(graph.calls.find((call) => 'context' in call).context, context, 'the analyser is on another context');
  assert.ok(graph.sources[0].links.includes(analyser), 'the source node does not feed the analyser');
  capture.stop();
});

test('one take asks the microphone once', async () => {
  const graph = harness({ samples: fullScale() });
  const capture = createCapture({ getUserMedia: graph.getUserMedia, AudioContext: graph.AudioContext, AudioWorkletNode: graph.AudioWorkletNode });
  await capture.start();
  assert.equal(graph.calls.filter((call) => 'request' in call).length, 1, 'the getUserMedia count is not exactly one');
  capture.stop();
});

test('level() reads the take level while the take runs, and 0 after it stops', async () => {
  const graph = harness({ samples: fullScale() });
  const capture = createCapture({ getUserMedia: graph.getUserMedia, AudioContext: graph.AudioContext, AudioWorkletNode: graph.AudioWorkletNode });
  await capture.start();
  assert.ok(Math.abs(capture.level() - 1) < 0.000001, 'the level during the take read ' + capture.level());
  capture.stop();
  assert.equal(capture.level(), 0, 'the level after stop is not 0');
});

test('a silent take reads 0 while it runs', async () => {
  const graph = harness({ samples: new Float32Array(256) });
  const capture = createCapture({ getUserMedia: graph.getUserMedia, AudioContext: graph.AudioContext, AudioWorkletNode: graph.AudioWorkletNode });
  await capture.start();
  assert.equal(capture.level(), 0);
  capture.stop();
});
