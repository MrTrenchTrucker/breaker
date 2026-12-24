// The one drop-down of the website: the drop-down with its label, the list of users put into it, and the reading of the
// answer of the users route. Every drop-down of the site is made here, so all of them take the look of
// css/select-look.css. Every text goes in with textContent. The document comes in as a parameter.

export const SELECT_WORDS = Object.freeze({ loading: 'Loading users\u2026', none: 'No users found' });

export function createSelectField({ document, id, label, className = '' }) {
  const labelElement = document.createElement('label');
  labelElement.htmlFor = id;
  labelElement.textContent = label;
  const select = document.createElement('select');
  select.id = id;
  select.ariaLabel = label;
  select.className = className === '' ? 'select-field' : 'select-field ' + className;
  return { label: labelElement, select };
}

// A line of the list that cannot be picked and stands chosen until another one is.
function deadOption(document, text) {
  const option = document.createElement('option');
  option.value = '';
  option.disabled = true;
  option.selected = true;
  option.textContent = text;
  return option;
}

// Takes every option out and puts the users in. Answers the number of names put in.
export function fillUserOptions({ document, select, users, placeholder = null }) {
  while (select.children.length > 0) {
    select.removeChild(select.children[0]);
  }
  // An entry that is not an object is skipped, so one bad entry does not stop the list.
  const listed = Array.isArray(users) ? users.filter((user) => user !== null && typeof user === 'object') : [];
  if (listed.length === 0) {
    select.appendChild(deadOption(document, SELECT_WORDS.none));
    select.disabled = true;
    return 0;
  }
  if (placeholder !== null) select.appendChild(deadOption(document, placeholder));
  for (const user of listed) {
    const option = document.createElement('option');
    option.value = String(user.username ?? '');
    option.textContent = String(user.username ?? '');
    select.appendChild(option);
  }
  select.disabled = false;
  if (placeholder !== null) select.value = '';
  return listed.length;
}

function isObject(value) {
  return value !== null && typeof value === 'object';
}

// The server answers {users: [...], truncated: boolean}. Anything else answers null.
export function readUserList(body) {
  if (!isObject(body) || !Array.isArray(body.users)) {
    return null;
  }
  return { users: body.users, truncated: body.truncated === true };
}
