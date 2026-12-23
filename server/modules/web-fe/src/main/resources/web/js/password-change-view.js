// The password change form: the current password, the new password, the new password typed again, one submit
// button and one status line (role status, aria-live polite). The run is injected and the words come from the
// words table, unless a caller passes its own. Everything is built with document.createElement and textContent,
// so no markup is ever written. Both typed strings are cleared after every run, success or not, because a typed
// string cannot be zeroed; a second submit while a run is going is ignored. A run answer that is not one of the
// outcome keys, or a run that throws, shows the server_error sentence. The returned handle writes the
// status line, so a caller can show a sentence in it while a run waits.
import { MESSAGES as WORDS } from './password-change-words.js';

// The one sentence this view needs that the words table does not carry.
export const VIEW_TEXTS = Object.freeze({
  mismatch: 'The two new passwords do not match, so the password was not changed.',
});

const OUTCOMES = Object.freeze([
  'signed_out', 'too_short', 'kdf_refused', 'derive_refused', 'keys_failed', 'wrong_password',
  'reset_pending', 'held', 'refused', 'locked', 'rate_limited', 'unavailable', 'server_error',
  'network', 'changed', 'changed_rows_pending', 'too_many_rows', 'unreachable_before',
]);

const DONE = Object.freeze(['changed', 'changed_rows_pending']);

function addField(form, id, labelText, autocomplete) {
  const label = document.createElement('label');
  label.setAttribute('for', id);
  label.textContent = labelText;
  const input = document.createElement('input');
  input.setAttribute('id', id);
  input.setAttribute('type', 'password');
  input.setAttribute('autocomplete', autocomplete);
  form.appendChild(label);
  form.appendChild(input);
  return input;
}

function sentenceFor(outcome, messages) {
  const key = OUTCOMES.includes(outcome) ? outcome : 'server_error';
  return messages[key];
}

export function mountPasswordChange(root, { run, onDone, messages = WORDS }) {
  const form = document.createElement('form');
  form.className = 'settings-form';
  const current = addField(form, 'password-change-current', messages.label_current, 'current-password');
  const next = addField(form, 'password-change-new', messages.label_new, 'new-password');
  const repeat = addField(form, 'password-change-repeat', messages.label_confirm, 'new-password');
  const button = document.createElement('button');
  button.setAttribute('type', 'submit');
  button.textContent = messages.button;
  button.className = 'button-primary';
  // The submit sits in one action row, and the status line is a muted help line under it.
  const actions = document.createElement('div');
  actions.className = 'actions';
  actions.appendChild(button);
  const status = document.createElement('p');
  status.className = 'settings-help';
  status.setAttribute('role', 'status');
  status.setAttribute('aria-live', 'polite');
  form.appendChild(actions);
  form.appendChild(status);
  root.appendChild(form);

  let busy = false;

  function clearInputs() {
    current.value = '';
    next.value = '';
    repeat.value = '';
  }

  form.addEventListener('submit', async (event) => {
    event.preventDefault();
    if (busy) return;
    const oldText = current.value;
    const newText = next.value;
    if (newText !== repeat.value) {
      clearInputs();
      status.textContent = VIEW_TEXTS.mismatch;
      return;
    }
    busy = true;
    button.disabled = true;
    let outcome;
    try {
      outcome = await run({ oldText, newText });
    } catch {
      outcome = 'server_error';
    }
    clearInputs();
    busy = false;
    button.disabled = false;
    status.textContent = sentenceFor(outcome, messages);
    if (DONE.includes(outcome)) onDone();
  });
  return Object.freeze({ setStatus: (text) => { status.textContent = text; } });
}
