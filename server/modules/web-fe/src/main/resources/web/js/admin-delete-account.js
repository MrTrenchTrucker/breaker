// "Delete account" in the admin users part: the button, the question under it, the message and the one call,
// POST /v1/admin/delete-account. The users view appends the box as the last child of its root, closes its own
// question when this one opens and calls close() when one of its own buttons is pressed. Nothing is sent before
// Delete is pressed. Every text goes in with textContent. The words are picked by the status and the `error`
// word of the answer; a sentence from the server is never shown.
import { withTimeout } from './fetch-timeout.js';

export const DELETE_ACCOUNT_TEXTS = Object.freeze({
  button: 'Delete account',
  question: 'Delete the account {name} and everything it holds on the server? This cannot be undone. What is on their phone stays there.',
  confirm: 'Delete',
  cancel: 'Cancel',
  running: 'Deleting. This can take half a minute.',
  deleted: 'The account {name} and everything it held on the server are deleted.',
  finishing: 'The account {name} is gone. The server is still making sure that nothing of it is left. It does that by itself.',
  forbidden: 'You need the admin role to delete an account.',
  not_found: 'That account was not found.',
  own_account: 'You can not delete your own account.',
  is_admin: 'Take away the admin role first.',
  training_off: 'Training is switched off, so recordings can not be removed. Switch it on, then delete.',
  not_accepted: 'The delete was not accepted. Load the page again and try once more.',
  speech_queue_unavailable: 'The speech queue did not answer. The account is still there, but signed out. Try again.',
  training_unavailable: 'The training server did not answer. The account is still there, but signed out. Try again.',
  server_parts_unavailable: 'The speech queue and the training server did not answer. The account is still there, but signed out. Try again.',
  unavailable: 'The server is unavailable. Try again in a moment.',
  no_answer: 'No answer came. Load the page again to see if the account is still there.',
  unknown: 'The server answered with a status this panel does not know.',
});

const CONFLICTS = ['own_account', 'is_admin', 'training_off'];
const PARTS_DOWN = ['speech_queue_unavailable', 'training_unavailable', 'server_parts_unavailable'];

// The name of the sentence for an answer that is not a 401.
function sentenceFor(status, body) {
  const error = body?.error;
  if (status === 200 && body?.status === 'deleted') return 'deleted';
  if (status === 202 && body?.status === 'finishing') return 'finishing';
  if (status === 400 || status === 413) return 'not_accepted';
  if (status === 403) return 'forbidden';
  if (status === 404) return 'not_found';
  if (status === 409) return CONFLICTS.includes(error) ? error : 'unknown';
  if (status === 503) return PARTS_DOWN.includes(error) ? error : 'unavailable';
  return 'unknown';
}

// The sentence with the name in it. The name is handed over by a function, so a "$" in it stays what it is.
function withName(key, name) {
  return DELETE_ACCOUNT_TEXTS[key].replace('{name}', () => name);
}

function element(tag, className, text) {
  const made = document.createElement(tag);
  made.className = className;
  if (text !== undefined) made.textContent = text;
  return made;
}

function actionButton(className, text) {
  const button = element('button', className, text);
  button.type = 'button';
  return button;
}

export function createDeleteAccount({ getToken, baseUrl, fetchFn, onSignedOut, onListStale, getName, isOwnName }) {
  const box = element('div', 'delete-account');
  const button = actionButton('button-danger', DELETE_ACCOUNT_TEXTS.button);
  button.disabled = true;
  const question = element('div', 'actions');
  question.hidden = true;
  const words = element('span', '');
  const confirmButton = actionButton('button-danger', DELETE_ACCOUNT_TEXTS.confirm);
  const cancelButton = actionButton('button-outline', DELETE_ACCOUNT_TEXTS.cancel);
  const message = element('div', '');
  question.appendChild(words);
  question.appendChild(confirmButton);
  question.appendChild(cancelButton);
  box.appendChild(button);
  box.appendChild(question);
  box.appendChild(message);

  // The name the open question names; it is the name that is sent.
  let asked = null;
  let busy = false;

  const usable = (name) => name.trim() !== '' && !isOwnName(name);

  function close() {
    asked = null;
    question.hidden = true;
  }

  // Called when the chosen name or the list changes.
  function refresh() {
    const free = usable(getName());
    if (!free) close();
    button.disabled = busy || !free;
  }

  async function send(token, name) {
    const response = await fetchFn(`${baseUrl}/v1/admin/delete-account`, withTimeout({
      method: 'POST',
      headers: { Authorization: 'Bearer ' + token, 'Content-Type': 'application/json' },
      credentials: 'omit',
      cache: 'no-store',
      body: JSON.stringify({ username: name, confirm: name }),
    }));
    let body = null;
    try {
      body = await response.json();
    } catch {
      body = null;
    }
    return { status: response.status, body };
  }

  function signOut() {
    message.textContent = '';
    onSignedOut();
  }

  async function remove(name) {
    const token = getToken();
    if (token === null || token === '') {
      signOut();
      return;
    }
    busy = true;
    button.disabled = true;
    message.textContent = DELETE_ACCOUNT_TEXTS.running;
    let answer = null;
    try {
      answer = await send(token, name);
    } catch {
      answer = null;
    }
    busy = false;
    refresh();
    if (answer === null) {
      message.textContent = DELETE_ACCOUNT_TEXTS.no_answer;
      return;
    }
    if (answer.status === 401) {
      signOut();
      return;
    }
    message.textContent = withName(sentenceFor(answer.status, answer.body), name);
    // The account is gone, or was not there: the list on screen is old.
    if ([200, 202, 404].includes(answer.status)) onListStale();
  }

  button.addEventListener('click', () => {
    const name = getName();
    if (busy || !usable(name)) return;
    asked = name;
    words.textContent = withName('question', name);
    message.textContent = '';
    question.hidden = false;
    cancelButton.focus?.();
  });

  // Cancel gives the focus back to the button that opened the question.
  cancelButton.addEventListener('click', () => {
    close();
    button.focus?.();
  });

  confirmButton.addEventListener('click', async () => {
    if (asked === null || busy) return;
    const name = asked;
    close();
    await remove(name);
  });

  return { box, refresh, close };
}
