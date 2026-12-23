// The words of the Home microphone, one frozen table. Talk, cancel and send are the app's own
// words for the same controls: the app's Home texts give "Tap to talk" (HomeTexts.TAP_TO_TALK),
// "Cancel" (HomeTexts.CANCEL) and "Done" (HomeTexts.DONE, the check's label). The parity test
// reads those app sources and fails, naming the constant, when a word here differs from them.
// The app has no word for the wait after a take, so sending is the page's own word.

export const MIC_TEXT = Object.freeze({
  talk: 'Tap to talk',
  cancel: 'Cancel',
  send: 'Done',
  sending: 'Sending',
});

// The sentence for a take that ends with no words, the app's own (RunnerSentences.NOTHING_HEARD).
export const NOTHING_HEARD = 'Nothing was heard.';
