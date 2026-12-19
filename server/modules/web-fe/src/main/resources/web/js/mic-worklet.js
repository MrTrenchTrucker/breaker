// The capture processor: the worklet side of a take.
//
// It runs in the worklet global scope, where the page and its DOM are not
// reachable. Each render quantum of the microphone channel is copied into the
// port as a Float32Array, so the page side collects a take and hands the
// samples to the encoder. The name it registers is the name the capture module
// asks the worklet for.

class MicProcessor extends AudioWorkletProcessor {
  process(inputs) {
    const input = inputs[0];
    if (input && input.length > 0 && input[0]) {
      this.port.postMessage(Float32Array.from(input[0]));
    }
    return true;
  }
}

registerProcessor('mic-processor', MicProcessor);
