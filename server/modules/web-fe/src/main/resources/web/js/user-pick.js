// The pick of one user: a drop-down of the users the server names, and a typed field for the times when not every user
// can be shown. A typed name counts before a chosen one. The list call and the token come in as parameters, every text
// goes in with textContent, and the document is a parameter too. A list that can not be read never signs out; the users
// view reads the same list and does that.
import { SELECT_WORDS, createSelectField, fillUserOptions, readUserList } from './select-field.js';

export const PICK_WORDS = Object.freeze({
  choose: 'Choose a user',
  typed: 'Type the name',
  truncated: 'Not all users are shown. Type the name.',
  failed: 'The user list could not be read. Type the name.',
});

export function createUserPick({
  document, id, label, ariaLabel = label, fieldClass = '', listUsers = null, getToken, onChange = () => {},
}) {
  const field = createSelectField({ document, id, label, className: fieldClass });
  const select = field.select;
  select.ariaLabel = ariaLabel;

  const note = document.createElement('p');
  note.className = 'service-hint';
  note.ariaLive = 'polite';
  const typedLabel = document.createElement('label');
  typedLabel.htmlFor = id + '-typed';
  typedLabel.textContent = PICK_WORDS.typed;
  const typedInput = document.createElement('input');
  typedInput.type = 'text';
  typedInput.id = id + '-typed';
  typedInput.className = fieldClass;
  typedInput.ariaLabel = PICK_WORDS.typed;
  typedInput.autocomplete = 'off';
  typedInput.autocapitalize = 'none';
  typedInput.spellcheck = false;

  function showTyped(sentence) {
    const hidden = sentence === '';
    note.textContent = sentence;
    note.hidden = hidden;
    typedLabel.hidden = hidden;
    typedInput.hidden = hidden;
  }

  // The list with nothing to pick: one line that says why. A single line that stands already is written over, so a
  // mount with no list call never takes an option out.
  function emptyList(text) {
    if (select.children.length !== 1) {
      while (select.children.length > 0) select.removeChild(select.children[0]);
      select.appendChild(document.createElement('option'));
    }
    const option = select.children[0];
    option.value = '';
    option.disabled = true;
    option.selected = true;
    option.textContent = text;
    select.value = '';
    select.disabled = true;
  }

  emptyList(SELECT_WORDS.loading);
  showTyped('');

  let turn = 0;
  let listed = false;

  async function read() {
    try {
      const token = getToken();
      if (token === null || token === '') return null;
      const answer = await listUsers(token);
      if (answer.status !== 200) return null;
      const list = readUserList(answer.body);
      if (list === null) return null;
      const users = list.users.filter((user) => user !== null && typeof user === 'object' && String(user.username ?? '') !== '');
      return users.length === 0 ? null : { users, truncated: list.truncated };
    } catch {
      return null;
    }
  }

  function show(list) {
    if (list === null) {
      listed = false;
      emptyList(PICK_WORDS.choose);
      showTyped(PICK_WORDS.failed);
      return;
    }
    listed = true;
    const before = select.value;
    fillUserOptions({ document, select, users: list.users, placeholder: PICK_WORDS.choose });
    if (list.users.some((user) => String(user.username) === before)) select.value = before;
    if (list.truncated) {
      showTyped(PICK_WORDS.truncated);
    } else {
      showTyped('');
      typedInput.value = '';
    }
  }

  function kindOf(list) {
    if (list === null) return 'failed';
    return list.truncated ? 'truncated' : 'ready';
  }

  // Answers 'ready', 'truncated' or 'failed'. A later load makes this answer count for nothing. With no list call the
  // failed state is there at once, before anything is waited for.
  async function load() {
    turn += 1;
    const mine = turn;
    if (typeof listUsers !== 'function') {
      show(null);
      return 'failed';
    }
    const list = await read();
    if (mine === turn) show(list);
    return kindOf(list);
  }

  function value() {
    if (!typedInput.hidden && String(typedInput.value).trim() !== '') return typedInput.value;
    return typeof select.value === 'string' ? select.value : '';
  }

  select.addEventListener('change', () => {
    typedInput.value = '';
    onChange();
  });
  typedInput.addEventListener('input', () => onChange());

  return {
    label: field.label, select, note, typedLabel, typedInput, load, value, listed: () => listed,
  };
}
