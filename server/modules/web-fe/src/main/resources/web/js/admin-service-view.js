// Admin transcription-service view: a read-only status line. The server's installer sets the
// transcription service, so this view holds no settings, no input, no button and no network
// call. The panel passes it a state taken from the status answer. Every sentence goes in
// with textContent, so a string is always literal text and never markup.

export const SERVICE_TEXTS = Object.freeze({
  checking: 'Transcription service: checking.',
  up: 'Transcription service: reachable.',
  down: 'Transcription service: not reachable.',
  installer: 'Transcription service: set by the server\'s installer.',
  note: 'This is set by the server\'s installer and cannot be changed here.',
});

// Maps a state to its sentence. Any value other than the named states gives the checking sentence.
function sentenceOf(state) {
  if (state === 'up') return SERVICE_TEXTS.up;
  if (state === 'down') return SERVICE_TEXTS.down;
  if (state === 'absent') return SERVICE_TEXTS.installer;
  return SERVICE_TEXTS.checking;
}

export function mountAdminService(root) {
  const line = document.createElement('p');
  line.className = 'service-state';
  line.setAttribute('role', 'status');
  line.textContent = SERVICE_TEXTS.checking;
  root.appendChild(line);

  const note = document.createElement('p');
  note.className = 'note';
  note.textContent = SERVICE_TEXTS.note;
  root.appendChild(note);

  return {
    state: line,
    setState(state) {
      line.textContent = sentenceOf(state);
    },
  };
}
