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
import { litCount, meterSegments } from './mic-level.js';
import { createCancelButton } from './mic-cancel.js';
import { createSendButton } from './mic-send.js';
import { buildMicSvg } from './mic-shapes.js';
import { MIC_TEXT } from './mic-texts.js';

// The words of the live status line per flow state. The button carries the talk
// word as its label; the status line repeats the state words for screen readers.
// The word for the recording state is not in the app's strings, so it is written here.
const STATUS_TEXT = Object.freeze({
  idle: MIC_TEXT.talk,
  recording: 'Recording',
  sending: MIC_TEXT.sending,
});

export function mountMic(root, deps) {
  const options = deps && typeof deps === 'object' ? deps : {};
  const getToken = options.getToken;
  const copy = options.copy;
  const requestFrame = typeof options.requestAnimationFrame === 'function'
    ? options.requestAnimationFrame : globalThis.requestAnimationFrame;
  const cancelFrame = typeof options.cancelAnimationFrame === 'function'
    ? options.cancelAnimationFrame : globalThis.cancelAnimationFrame;

  // The browser pieces the capture is built from and the seams of the net. Both
  // are read on the first tap, when the flow is built.
  const captureOptions = {
    getUserMedia: options.getUserMedia,
    AudioContext: options.AudioContext,
    AudioWorkletNode: options.AudioWorkletNode,
    workletPath: options.workletPath,
  };
  const netOptions = { baseUrl: options.baseUrl, fetchFn: options.fetchFn, getToken };

  // The count of gain bars inside the mic, read once from the token sheet.
  const segments = meterSegments(document);

  // The card, built once inside the root. The button holds the art and the meter.
  const micButton = document.createElement('button');
  micButton.type = 'button';
  micButton.className = 'cb-mic-button';
  micButton.setAttribute('data-mic', 'talk');
  micButton.setAttribute('aria-label', MIC_TEXT.talk);
  micButton.setAttribute('aria-pressed', 'false');

  // The art is an inline svg picture: its shapes come from the picture data and its colours from the card's style sheet.
  const art = buildMicSvg(document, 'art', 'cb-mic-art');

  const meter = document.createElement('span');
  meter.className = 'cb-mic-meter';
  meter.setAttribute('data-mic', 'meter');
  meter.setAttribute('aria-hidden', 'true');
  const bars = [];
  for (let i = 0; i < segments; i += 1) {
    const bar = document.createElement('span');
    bar.className = 'cb-mic-seg';
    bar.setAttribute('data-lit', 'false');
    meter.appendChild(bar);
    bars.push(bar);
  }
  micButton.appendChild(art);
  micButton.appendChild(meter);

  // X drops the take without sending it; check sends it through the same stop path as a second tap.
  const cancelButton = createCancelButton(document, cancelTake, MIC_TEXT.cancel);
  const sendButton = createSendButton(document, stopTake, MIC_TEXT.send);

  const statusLine = document.createElement('span');
  statusLine.className = 'cb-mic-status';
  statusLine.setAttribute('data-mic', 'status');
  statusLine.setAttribute('aria-live', 'polite');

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
  root.appendChild(sendButton);
  root.appendChild(statusLine);

  let flow = null;
  let capture = null;
  let starting = false;
  let detail = Object.freeze({ state: STATES.IDLE });

  // Paints the gain bars from the take's level on each animation frame while recording.
  let meterOn = false;
  let frame = null;
  function paint() {
    frame = null;
    if (!meterOn) return;
    const level = capture && typeof capture.level === 'function' ? capture.level() : 0;
    const lit = litCount(level, segments);
    for (let i = 0; i < bars.length; i += 1) bars[i].setAttribute('data-lit', i < lit ? 'true' : 'false');
    if (typeof requestFrame === 'function') frame = requestFrame(paint);
  }
  function setMeter(on) {
    meterOn = on;
    if (on) {
      paint();
      return;
    }
    if (frame !== null && typeof cancelFrame === 'function') cancelFrame(frame);
    frame = null;
    for (let i = 0; i < bars.length; i += 1) bars[i].setAttribute('data-lit', 'false');
  }

  // Draws one state of the flow. The button state, the controls, the status line, the
  // result area and the sentence area follow the state; the markup setters are never used.
  function setState(state, nextDetail) {
    detail = nextDetail || detail;
    const recording = state === STATES.RECORDING;
    micButton.setAttribute('aria-pressed', recording ? 'true' : 'false');
    micButton.disabled = starting || state === STATES.SENDING;
    // The Cancel control stays in reach while the take is sent: pressing it drops the take.
    cancelButton.hidden = !(starting || recording || state === STATES.SENDING);
    sendButton.hidden = !recording;
    // The result, error and refusal looks are ready for a new take, so the status line shows the talk word.
    statusLine.textContent = Object.hasOwn(STATUS_TEXT, state) ? STATUS_TEXT[state] : MIC_TEXT.talk;
    setMeter(recording);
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
    capture = options.capture ? options.capture : createCapture(captureOptions);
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
      onSignedOut: options.onSignedOut,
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
    micButton.removeEventListener('click', onMicClick);
    copyButton.removeEventListener('click', onCopyClick);
    setMeter(false);
    if (flow !== null) flow.cancel();
  }

  // The two click handlers are named, so dispose can remove them from their buttons.
  function onMicClick() {
    const state = flow ? flow.getState() : STATES.IDLE;
    if (state === STATES.RECORDING) stopTake();
    else startTake();
  }
  async function onCopyClick() {
    if (typeof copy !== 'function') return;
    const result = detail.result;
    const text = result && typeof result.text === 'string' ? result.text : '';
    await copy(text);
  }
  micButton.addEventListener('click', onMicClick);
  copyButton.addEventListener('click', onCopyClick);

  setState(STATES.IDLE, detail);
  return { element: micButton, setState, getState: () => (flow ? flow.getState() : STATES.IDLE), dispose };
}
