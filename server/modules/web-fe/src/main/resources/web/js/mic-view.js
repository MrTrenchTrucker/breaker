// The microphone card: the DOM view over the microphone flow. It builds its own
// elements with document.createElement inside the root it is given, never looks
// anything up by id and never touches window or storage. The flow, the capture and
// the net are built on the first tap, so no permission request, no audio context
// and no network call happens before that tap. The card shows no words: the text of
// a take leaves through onResult and every sentence through onSentence, and the page
// shows them. The token comes through the session getter and is never put in the DOM.

import { createMicFlow, STATES } from './mic-flow.js';
import { createCapture } from './mic-capture.js';
import { createTranscriptionsUpload } from './transcriptions-upload.js';
import { glowStrength, litCount, meterSegments, smoothLevel } from './mic-level.js';
import { createCancelButton } from './mic-cancel.js';
import { createSendButton } from './mic-send.js';
import { buildMicArt } from './mic-shapes.js';
import { MIC_TEXT, NOTHING_HEARD } from './mic-texts.js';

// The words of the live status line per flow state. The button carries the talk
// word as its label; the status line, which is read out and not shown, says the state.
// While a take is sent the page also shows the word, in the line for the sentences.
// The word for the recording state is not in the app's strings, so it is written here.
const STATUS_TEXT = Object.freeze({
  idle: MIC_TEXT.talk,
  recording: 'Recording',
  sending: MIC_TEXT.sending,
});

export function mountMic(root, deps) {
  const options = deps && typeof deps === 'object' ? deps : {};
  const getToken = options.getToken;
  const clock = typeof options.now === 'function' ? options.now : Date.now;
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

  // The card, built once inside the root. The button holds the art, and the art holds the gain bars.
  const micButton = document.createElement('button');
  micButton.type = 'button';
  micButton.className = 'cb-mic-button';
  micButton.setAttribute('data-mic', 'talk');
  micButton.setAttribute('aria-label', MIC_TEXT.talk);
  micButton.setAttribute('aria-pressed', 'false');

  // The art is an inline svg picture: its shapes come from the picture data and its colours from the card's style sheet.
  const { svg, glow, bars } = buildMicArt(document, 'cb-mic-art', segments);
  micButton.appendChild(svg);

  // X drops the take without sending it; check sends it through the same stop path as a second tap.
  const cancelButton = createCancelButton(document, cancelTake, MIC_TEXT.cancel);
  const sendButton = createSendButton(document, stopTake, MIC_TEXT.send);

  const statusLine = document.createElement('span');
  statusLine.className = 'cb-mic-status';
  statusLine.setAttribute('data-mic', 'status');
  statusLine.setAttribute('aria-live', 'polite');

  root.appendChild(micButton);
  root.appendChild(cancelButton);
  root.appendChild(sendButton);
  root.appendChild(statusLine);

  let flow = null;
  let capture = null;
  let starting = false;
  let detail = Object.freeze({ state: STATES.IDLE });
  // When the take that is sent ended: History sorts by the time a take was spoken, not by the time its text came.
  let takenAt = null;

  // Lights the first bars of the window and dims the glow. Every bar is lit and the glow is full when no take runs.
  function light(lit, strength) {
    for (let i = 0; i < bars.length; i += 1) bars[i].setAttribute('data-lit', i < lit ? 'true' : 'false');
    glow.setAttribute('opacity', String(Math.round(strength * 1000) / 1000));
  }

  // Paints the bars and the glow from the take's level on each animation frame while recording. The bars show the
  // level itself; the glow follows it gently, by the time since the frame before.
  let meterOn = false;
  let frame = null;
  let smoothed = 0;
  let paintedAt = null;
  function paint(time) {
    frame = null;
    if (!meterOn) return;
    const level = capture && typeof capture.level === 'function' ? capture.level() : 0;
    if (Number.isFinite(time)) {
      if (paintedAt !== null) smoothed = smoothLevel(smoothed, level, (time - paintedAt) / 1000);
      paintedAt = time;
    }
    light(litCount(level, segments), glowStrength(smoothed));
    if (typeof requestFrame === 'function') frame = requestFrame(paint);
  }
  function setMeter(on) {
    if (frame !== null && typeof cancelFrame === 'function') cancelFrame(frame);
    frame = null;
    if (on && !meterOn) {
      smoothed = 0;
      paintedAt = null;
    }
    meterOn = on;
    if (on) paint();
    else light(bars.length, 1);
  }

  // Hands the page its sentence, and '' when there is none, once per change. A fresh card starts with ''. The word of a
  // take that is sent goes out marked, because the status line of the card says it to a screen reader.
  let sentence = null;
  function say(text) {
    if (text === sentence) return;
    sentence = text;
    if (typeof options.onSentence === 'function') options.onSentence(text, text === MIC_TEXT.sending);
  }

  // The look the style sheet draws: the cross and the check make room beside the microphone in every look but idle.
  function lookOf(state) {
    if (state === STATES.RECORDING || state === STATES.SENDING) return state;
    return starting ? 'starting' : STATES.IDLE;
  }

  // Draws one state of the flow: the button, the controls, the bars and the status line follow the state.
  // A finished take hands its text to the page, and a take that ends without words hands it a sentence.
  function setState(state, nextDetail) {
    detail = nextDetail || detail;
    if (state === STATES.SENDING) takenAt = clock();
    const recording = state === STATES.RECORDING;
    micButton.setAttribute('aria-pressed', recording ? 'true' : 'false');
    micButton.setAttribute('data-state', lookOf(state));
    micButton.disabled = starting || state === STATES.SENDING;
    // The Cancel control stays in reach while the take is sent: pressing it drops the take.
    cancelButton.hidden = !(starting || recording || state === STATES.SENDING);
    sendButton.hidden = !recording;
    // The result, error and refusal looks are ready for a new take, so the status line shows the talk word.
    statusLine.textContent = Object.hasOwn(STATUS_TEXT, state) ? STATUS_TEXT[state] : MIC_TEXT.talk;
    setMeter(recording);
    if (state === STATES.RESULT) {
      const result = detail.result;
      const text = result && typeof result.text === 'string' ? result.text : '';
      const heard = text.trim() !== '';
      say(heard ? '' : NOTHING_HEARD);
      if (heard && typeof options.onResult === 'function') options.onResult(text, { durationMs: detail.durationMs, takenAt });
    } else if (state === STATES.ERROR || state === STATES.REFUSAL) {
      say(typeof detail.sentence === 'string' ? detail.sentence : '');
    } else {
      say(state === STATES.SENDING ? MIC_TEXT.sending : '');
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
    // The page writes sentences of its own into that line, such as the one of Copy, so it is cleared in any case.
    sentence = null;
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
    setMeter(false);
    if (flow !== null) flow.cancel();
  }

  // The click handler is named, so dispose can remove it from its button.
  function onMicClick() {
    const state = flow ? flow.getState() : STATES.IDLE;
    if (state === STATES.RECORDING) stopTake();
    else startTake();
  }
  micButton.addEventListener('click', onMicClick);

  setState(STATES.IDLE, detail);
  return { element: micButton, setState, getState: () => (flow ? flow.getState() : STATES.IDLE), dispose };
}
