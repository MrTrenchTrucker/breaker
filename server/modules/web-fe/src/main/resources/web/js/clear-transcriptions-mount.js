// Clear my transcriptions section on the settings page: mounts the delete-all control from the
// transcriptions flow (transcriptions-view.js). The section is built only while a person is
// signed in. It reuses the real delete-all logic from transcriptions.js, wired with the
// transcriptions net calls.
import { createTranscriptions } from './transcriptions.js';
import { createTranscriptionsNet } from './transcriptions-net.js';
import { mountDeleteAll } from './transcriptions-view.js';

const SECTION_HEADING = 'Clear my transcriptions';

// The sentence for a run that deleted every transcription. The flow has none for that answer.
const DELETED_ALL = 'Your transcriptions were deleted.';

function flowFor(fetchFn, dek, getToken, showMessage) {
  const net = createTranscriptionsNet({ baseUrl: '', fetchFn });
  return createTranscriptions({
    getToken,
    net,
    dek,
    copy: async () => 'FAILED',
    format: (iso) => iso,
    // This page draws no list. A sign-out is reported by the answer of deleteAll, not here.
    render: { showRows: () => {}, showMessage, showSignedOut: () => {} },
  });
}

// Mounts the section into root. Nothing is mounted while no one is signed in.
export function mountClearTranscriptions(root, { session, fetchFn, onSignedOut, document }) {
  if (session.dek() === null) return;
  const section = document.createElement('section');
  const heading = document.createElement('h3');
  heading.textContent = SECTION_HEADING;
  const body = document.createElement('div');
  section.appendChild(heading);
  section.appendChild(body);
  root.appendChild(section);

  const message = document.createElement('p');
  message.setAttribute('role', 'status');
  const showMessage = (text) => { message.textContent = text; };
  const flow = flowFor(fetchFn, session.dek(), session.getToken, showMessage);

  // The answer 'signed_out' comes back for no token, a 401 or a 403. The page signs out here, once.
  async function deleteAll() {
    showMessage('');
    const answer = await flow.deleteAll();
    if (answer === 'signed_out') onSignedOut();
    if (answer === 'ok') showMessage(DELETED_ALL);
    return answer;
  }

  // This page has no search, so there is no search term to re-apply after a run.
  mountDeleteAll(body, {
    getToken: session.getToken,
    showSignedOut: onSignedOut,
    deleteAll,
    reapply: () => {},
  });
  body.appendChild(message);
}
