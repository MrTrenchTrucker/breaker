// Registration view: the DOM part of the registration module. Everything is built inside the root it
// is given: no document lookups by id, no window, no browser storage. Every piece of text goes in with
// textContent, so a hostile sentence from the server ends up as literal text and never as markup.
// The install code is needed for the first account on a new server. The box may be left blank, and a blank box is not sent. The view can also leave the box out altogether.
// The fields live in a real form, so Enter submits exactly like the button. The status line is a live
// region, so a screen reader announces a refusal. Field clearing follows the rule: the password is
// cleared on every run, the install code only on success - a failure may be a typo the person has to
// fix, and making them retype forty three characters is the wrong trade.
// The flow arrives ready-made through the `register` option, so this file imports no flow module.
// Each box sits under a visible label, built the way the Log In card builds its own: a "field" block holding a
// <label> whose for names the box's id, then the box. The label is the box's accessible name, so the box carries
// no aria-label repeating it. The ids are fixed and start with "register-": mount the view once per page.

export const VIEW_TEXTS = Object.freeze({
  username_label: 'Username',
  password_label: 'Password',
  install_code_label: 'Install code (needed for the first account)',
  install_code_hint: 'Required for the first account on a new server. Ask the server owner if you do not have it.',
  submit: 'Create account',
  created: 'Your account is ready, and your keys are stored.',
  busy: 'Creating your account. This takes a few seconds.',
});

const FIELD_IDS = Object.freeze({
  username: 'register-username',
  password: 'register-password',
  install_code: 'register-install-code',
  install_code_hint: 'register-install-code-hint',
});

// One field block: the visible label, then the box it names.
function labelled(box, id, text) {
  box.id = id;
  const label = document.createElement('label');
  label.htmlFor = id;
  label.textContent = text;
  const block = document.createElement('div');
  block.className = 'field';
  block.appendChild(label);
  block.appendChild(box);
  return block;
}

export function mountRegister(root, { register, onRegistered, installCodeField = true }) {
  const username = document.createElement('input');
  username.type = 'text';
  username.setAttribute('autocomplete', 'username');

  const password = document.createElement('input');
  password.type = 'password';
  password.setAttribute('autocomplete', 'new-password');

  // Optional field: not required, and blank means "no code", which the flow sends as absent.
  let installCode = null;
  if (installCodeField) {
    installCode = document.createElement('input');
    installCode.type = 'text';
    installCode.required = false;
    installCode.setAttribute('autocomplete', 'off');
    installCode.setAttribute('aria-describedby', FIELD_IDS.install_code_hint);
  }

  const submit = document.createElement('button');
  submit.type = 'submit';
  submit.textContent = VIEW_TEXTS.submit;
  submit.className = 'button button-primary';

  const message = document.createElement('div');
  message.className = 'register-status';
  message.setAttribute('role', 'status');
  message.setAttribute('aria-live', 'polite');

  const form = document.createElement('form');
  form.className = 'register-form';
  form.appendChild(labelled(username, FIELD_IDS.username, VIEW_TEXTS.username_label));
  form.appendChild(labelled(password, FIELD_IDS.password, VIEW_TEXTS.password_label));
  if (installCode !== null) {
    const block = labelled(installCode, FIELD_IDS.install_code, VIEW_TEXTS.install_code_label);
    const hint = document.createElement('p');
    hint.className = 'note';
    hint.id = FIELD_IDS.install_code_hint;
    hint.textContent = VIEW_TEXTS.install_code_hint;
    block.appendChild(hint);
    form.appendChild(block);
  }
  form.appendChild(submit);

  root.appendChild(form);
  root.appendChild(message);

  let busy = false;
  form.addEventListener('submit', async (event) => {
    if (event && typeof event.preventDefault === 'function') event.preventDefault();
    if (busy) return;
    busy = true;
    submit.disabled = true;
    try {
      submit.setAttribute('aria-busy', 'true');
      message.textContent = VIEW_TEXTS.busy;
      const result = await register.run({
        username: username.value,
        typedText: password.value,
        installCode: installCode === null || installCode.value === '' ? undefined : installCode.value,
      });
      if (result.ok === true) {
        message.textContent = VIEW_TEXTS.created;
        password.value = '';
        if (installCode !== null) installCode.value = '';
        if (typeof onRegistered === 'function') onRegistered(result);
        return;
      }
      message.textContent = result.message;
    } finally {
      password.value = '';
      busy = false;
      submit.disabled = false;
      submit.setAttribute('aria-busy', 'false');
    }
  });

  return { form, username, password, installCode, submit, message };
}
