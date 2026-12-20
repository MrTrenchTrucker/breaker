// The home status wiring: the status card rows, the mic card's signed-in look and the last dictation.
// The page module hands it the document and the origin host; every element is looked up by id and
// guarded, every sentence is written with textContent, and nothing is read from any storage.
export function createHomeStatus({ document, host }) {
  const $ = (id) => document.getElementById(id);
  const serverValue = $('server-value');
  const micCard = $('mic-card');
  const dictationRow = $('last-dictation-row');
  const dictationValue = $('last-dictation-value');
  const transcriptCard = $('transcript-card');
  const transcriptText = $('last-transcript');
  if (serverValue !== null) serverValue.textContent = host;

  // Shows the mic card with its art only while the visitor is signed in, and hides the last
  // dictation row and the last transcript card with it, and empties their words: the page keeps no
  // dictation of a past session, so both wait for the next real one.
  function setSignedIn(signedIn) {
    if (micCard !== null) micCard.hidden = !signedIn;
    if (!signedIn) {
      if (dictationRow !== null) dictationRow.hidden = true;
      if (transcriptCard !== null) transcriptCard.hidden = true;
      if (dictationValue !== null) dictationValue.textContent = '';
      if (transcriptText !== null) transcriptText.textContent = '';
    }
  }

  // Takes the text of a finished dictation, the real value the microphone card keeps, and shows
  // the last dictation row and the last transcript card with it.
  function showDictation(text) {
    if (typeof text !== 'string' || text === '') return;
    if (dictationValue !== null) dictationValue.textContent = text;
    if (dictationRow !== null) dictationRow.hidden = false;
    if (transcriptText !== null) transcriptText.textContent = text;
    if (transcriptCard !== null) transcriptCard.hidden = false;
  }

  return { setSignedIn, showDictation };
}
