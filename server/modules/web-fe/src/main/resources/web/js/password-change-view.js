// The password change form: the current password, the new password, the new password typed again, one submit
// button and one status line (role status, aria-live polite). The run is injected and the words come from the
// words table, unless a caller passes its own. Everything is built with document.createElement and textContent,
// so no markup is ever written. Both typed strings are cleared after every run, success or not, because a typed
// string cannot be zeroed; a second submit while a run is going is ignored. A run answer that is not one of the
// outcome keys, or a run that throws, shows the server_error sentence. The inputs are locked while a run goes, so its
// answer never stands beside a password it is not about. The answer still_running shows its own sentence: another form
// of this page has a run going. The answer ask_lost is a question: the typed
// strings stay in the locked inputs, the status line carries the question with the number from lost(), and two
// buttons under it take the place of the submit button. One runs again with that number as accepted; the other
// clears the inputs and ends. The returned handle writes the status line, so a caller can show a sentence in it
// while a run waits.
import { MESSAGES as WORDS, LOSS_WORDS, RUNNING_SENTENCE, lossQuestion } from './password-change-words.js';

// The one sentence this view needs that the words table does not carry.
export const VIEW_TEXTS = Object.freeze({
  mismatch: 'The two new passwords do not match, so the password was not changed.',
});

const OUTCOMES = Object.freeze([
  'signed_out', 'too_short', 'kdf_refused', 'derive_refused', 'keys_failed', 'wrong_password',
  'reset_pending', 'held', 'refused', 'locked', 'rate_limited', 'unavailable', 'server_error',
  'network', 'changed', 'changed_rows_pending', 'too_many_rows', 'unreachable_before', 'waiting_unsaved',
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
  if (outcome === 'still_running') return RUNNING_SENTENCE;
  const key = OUTCOMES.includes(outcome) ? outcome : 'server_error';
  return messages[key];
}

export function mountPasswordChange(root, { run, onDone, lost = () => 0, messages = WORDS }) {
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
  // The row with the two buttons of the question, while the question stands.
  let question = null;
  // The number the standing question names.
  let asked = 0;

  function clearInputs() {
    current.value = '';
    next.value = '';
    repeat.value = '';
  }

  function lockInputs(locked) {
    current.disabled = locked;
    next.disabled = locked;
    repeat.disabled = locked;
  }

  // Takes the question away and brings the submit button back.
  function closeQuestion() {
    if (question === null) return;
    form.removeChild(question);
    question = null;
    status.removeAttribute('tabindex');
    actions.hidden = false;
  }

  function addChoice(row, text, className, choose) {
    const choice = document.createElement('button');
    choice.setAttribute('type', 'button');
    choice.textContent = text;
    choice.className = className;
    choice.addEventListener('click', choose);
    row.appendChild(choice);
  }

  function ask() {
    asked = lost();
    lockInputs(true);
    actions.hidden = true;
    question = document.createElement('div');
    question.className = 'actions';
    const standing = question;
    // A click on a button of a question that is gone does nothing.
    addChoice(question, LOSS_WORDS.anyway, 'button-danger', async () => {
      if (question !== standing) return;
      closeQuestion();
      await start(current.value, next.value, asked);
    });
    addChoice(question, LOSS_WORDS.leave, 'button-outline', () => {
      if (question !== standing) return;
      closeQuestion();
      clearInputs();
      lockInputs(false);
      status.textContent = LOSS_WORDS.left;
      current.focus();
    });
    form.appendChild(question);
    status.textContent = lossQuestion(asked);
    status.setAttribute('tabindex', '-1');
    status.focus();
  }

  // One run. accepted is the number of lost results the person has agreed to, and zero on a submit.
  async function start(oldText, newText, accepted) {
    busy = true;
    button.disabled = true;
    lockInputs(true);
    // The answered question leaves the status line.
    if (accepted > 0) status.textContent = '';
    let outcome;
    try {
      outcome = await run(accepted > 0 ? { oldText, newText, accepted } : { oldText, newText });
    } catch {
      outcome = 'server_error';
    }
    busy = false;
    button.disabled = false;
    if (outcome === 'ask_lost') {
      ask();
      return;
    }
    clearInputs();
    lockInputs(false);
    status.textContent = sentenceFor(outcome, messages);
    if (DONE.includes(outcome)) onDone();
  }

  form.addEventListener('submit', async (event) => {
    event.preventDefault();
    if (busy || question !== null) return;
    const oldText = current.value;
    const newText = next.value;
    if (newText !== repeat.value) {
      clearInputs();
      status.textContent = VIEW_TEXTS.mismatch;
      return;
    }
    await start(oldText, newText, 0);
  });
  return Object.freeze({ setStatus: (text) => { status.textContent = text; } });
}
