// The microphone card: the DOM view over the microphone flow. It builds its own
// elements with document.createElement inside the root it is given, never looks
// anything up by id and never touches window or storage. The flow, the capture and
// the net are built on the first tap, so no permission request, no audio context
// and no network call happens before that tap. Every sentence is written with
// textContent only, and the token comes through the session getter and is never
// put in the DOM.

import { createMicFlow, STATES } from './mic-flow.js';
import { createCapture } from './mic-capture.js';
import { createTranscriptionsUpload } from './transcriptions-upload.js';

// The one label of the mic button per flow state. The button is a role switch:
// it starts a take from idle and stops it from recording.
const BUTTON_TEXT = Object.freeze({
  idle: 'Tap to talk',
  recording: 'Recording',
  sending: 'Sending',
});

export function mountMic(root, deps) {
  const options = deps && typeof deps === 'object' ? deps : {};
  const getToken = options.getToken;
  const copy = options.copy;

  // The browser pieces the capture is built from and the seams of the net. Both
  // are read on the first tap, when the flow is built.
  const captureOptions = {
    getUserMedia: options.getUserMedia,
    AudioContext: options.AudioContext,
    AudioWorkletNode: options.AudioWorkletNode,
    workletPath: options.workletPath,
  };
  const netOptions = { baseUrl: options.baseUrl, fetchFn: options.fetchFn, getToken };

  // The card, built once inside the root.
  const micButton = document.createElement('button');
  micButton.type = 'button';
  micButton.className = 'button button-primary';
  micButton.setAttribute('role', 'switch');
  micButton.setAttribute('aria-checked', 'false');

  const cancelButton = document.createElement('button');
  cancelButton.type = 'button';
  cancelButton.className = 'button button-outline';
  cancelButton.textContent = 'Cancel';
  cancelButton.hidden = true;

  const resultArea = document.createElement('div');
  resultArea.className = 'note';
  resultArea.hidden = true;
  const resultText = document.createElement('span');
  const copyButton = document.createElement('button');
  copyButton.type = 'button';
  copyButton.className = 'button button-outline';
  copyButton.textContent = 'Copy';
  resultArea.appendChild(resultText);
  resultArea.appendChild(copyButton);

  const sentenceArea = document.createElement('div');
  sentenceArea.className = 'note';
  sentenceArea.hidden = true;
  const sentenceText = document.createElement('span');
  sentenceArea.appendChild(sentenceText);

  root.appendChild(micButton);
  root.appendChild(cancelButton);
  root.appendChild(resultArea);
  root.appendChild(sentenceArea);

  let flow = null;
  let starting = false;
  let detail = Object.freeze({ state: STATES.IDLE });

  // Draws one state of the flow. The button label, the Cancel control, the result
  // area and the sentence area follow the state; the markup setters are never used.
  function setState(state, nextDetail) {
    detail = nextDetail || detail;
    micButton.textContent = Object.hasOwn(BUTTON_TEXT, state) ? BUTTON_TEXT[state] : BUTTON_TEXT.idle;
    micButton.setAttribute('aria-checked', state === STATES.RECORDING ? 'true' : 'false');
    micButton.disabled = starting || state === STATES.SENDING;
    cancelButton.hidden = !(starting || state === STATES.RECORDING);
    const showResult = state === STATES.RESULT;
    resultArea.hidden = !showResult;
    if (showResult) {
      const result = detail.result;
      const text = result && typeof result.text === 'string' ? result.text : '';
      resultText.textContent = text;
      // Hands the real result text to the page, so the home status card can carry the last dictation.
      if (text !== '' && typeof options.onResult === 'function') options.onResult(text);
    }
    const showSentence = state === STATES.ERROR || state === STATES.REFUSAL;
    sentenceArea.hidden = !showSentence;
    if (showSentence) {
      sentenceText.textContent = typeof detail.sentence === 'string' ? detail.sentence : '';
    }
  }

  // Builds the flow on the first tap. The capture and the net are made here, so a
  // page load makes no permission request, no audio context and no network call.
  function ensureFlow() {
    if (flow) return flow;
    const capture = options.capture ? options.capture : createCapture(captureOptions);
    const net = options.net ? options.net : createTranscriptionsUpload(netOptions);
    flow = createMicFlow({
      capture,
      net,
      getToken,
      isSecureContext: options.isSecureContext,
      maxDurationMs: options.maxDurationMs,
      setTimeout: options.setTimeout,
      clearTimeout: options.clearTimeout,
      wait: options.wait,
      onStateChange: (state, nextDetail) => { setState(state, nextDetail); },
    });
    return flow;
  }

  // Starts a take. The button is held out of reach while the start is pending, so a
  // second tap cannot reach start again before the first state change. A finished take
  // (a result, an error or a refusal) is dropped first, so the flow is idle for the new
  // start. A take that is recorded or sent is never dropped by a tap.
  async function startTake() {
    if (starting) return;
    const active = ensureFlow();
    const before = active.getState();
    if (before === STATES.RECORDING || before === STATES.SENDING) return;
    if (before !== STATES.IDLE) active.cancel();
    starting = true;
    setState(STATES.IDLE, detail);
    try {
      await active.start();
    } finally {
      starting = false;
      setState(active.getState(), active.getDetail());
    }
  }

  // Ends the take: the capture is stopped and the take is sent.
  function stopTake() {
    const active = ensureFlow();
    active.stop();
  }

  // Drops the take. Pressed while the prompt is open, the flow answers idle and the
  // card keeps its idle look; the flow never answers recording for a dropped start.
  function cancelTake() {
    starting = false;
    const active = ensureFlow();
    active.cancel();
    setState(active.getState(), active.getDetail());
  }

  // Ends the card's take without sending it, for a card that is leaving the page: the flow drops the
  // take, clears the cap timer and releases the capture. With no flow built there is nothing to end.
  function dispose() {
    if (flow !== null) flow.cancel();
  }

  micButton.addEventListener('click', () => {
    const state = flow ? flow.getState() : STATES.IDLE;
    if (state === STATES.RECORDING) stopTake();
    else startTake();
  });
  cancelButton.addEventListener('click', cancelTake);
  copyButton.addEventListener('click', async () => {
    if (typeof copy !== 'function') return;
    const result = detail.result;
    const text = result && typeof result.text === 'string' ? result.text : '';
    await copy(text);
  });

  setState(STATES.IDLE, detail);
  return { element: micButton, setState, getState: () => (flow ? flow.getState() : STATES.IDLE), dispose };
}
