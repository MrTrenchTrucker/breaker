// Reset view: the DOM part of the complete-reset module. Everything is built inside the root it
// is given: no document lookups by id, no window, no browser storage. Every piece of text goes in with
// textContent, so a hostile sentence from the server ends up as literal text and never as markup.
// The fields live in a real form, so Enter submits exactly like the button. The status line is a live
// region, so a screen reader announces a refusal. Clearing follows the rule: the new password and its
// confirm are cleared on every run; the username and the one-time code only on success - a failure may
// be a typo the person has to fix. The view never holds the password or the code after the post.
// The flow arrives ready-made through the `reset` option, so this file pulls in no flow module.
// Each box sits under a visible label, built the way the Log In card builds its own: a "field" block holding a
// <label> whose for names the box's id, then the box. The label is the box's accessible name, so the box carries
// no aria-label repeating it. The ids are fixed and start with "reset-": mount the view once per page.

export const VIEW_TEXTS = Object.freeze({
  username_label: 'Username',
  reset_code_label: 'Reset code',
  new_password_label: 'New password',
  confirm_password_label: 'Confirm new password',
  submit: 'Reset password',
  done: 'Your password is reset, and your keys are stored.',
  busy: 'Completing the reset. This takes a few seconds.',
});

const FIELD_IDS = Object.freeze({
  username: 'reset-username',
  reset_code: 'reset-code',
  new_password: 'reset-new-password',
  confirm_password: 'reset-confirm-password',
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

export function mountReset(root, { reset, onReset }) {
  const username = document.createElement('input');
  username.type = 'text';
  username.setAttribute('autocomplete', 'username');

  // The out-of-band one-time code the person types. Not a secret the browser stores: autocomplete off.
  const resetCode = document.createElement('input');
  resetCode.type = 'text';
  resetCode.setAttribute('autocomplete', 'off');

  const newPassword = document.createElement('input');
  newPassword.type = 'password';
  newPassword.setAttribute('autocomplete', 'new-password');

  const confirmPassword = document.createElement('input');
  confirmPassword.type = 'password';
  confirmPassword.setAttribute('autocomplete', 'new-password');

  const submit = document.createElement('button');
  submit.type = 'submit';
  submit.className = 'button button-primary';
  submit.textContent = VIEW_TEXTS.submit;

  const message = document.createElement('div');
  message.setAttribute('role', 'status');
  message.setAttribute('aria-live', 'polite');

  const form = document.createElement('form');
  form.appendChild(labelled(username, FIELD_IDS.username, VIEW_TEXTS.username_label));
  form.appendChild(labelled(resetCode, FIELD_IDS.reset_code, VIEW_TEXTS.reset_code_label));
  form.appendChild(labelled(newPassword, FIELD_IDS.new_password, VIEW_TEXTS.new_password_label));
  form.appendChild(labelled(confirmPassword, FIELD_IDS.confirm_password, VIEW_TEXTS.confirm_password_label));
  form.appendChild(submit);

  root.appendChild(form);
  root.appendChild(message);

  let busy = false;
  form.addEventListener('submit', async (event) => {
    if (event && typeof event.preventDefault === 'function') event.preventDefault();
    if (busy) return;
    busy = true;
    submit.disabled = true;
    message.textContent = VIEW_TEXTS.busy;
    try {
      const result = await reset({
        username: username.value,
        resetCode: resetCode.value,
        newPassword: newPassword.value,
        confirmPassword: confirmPassword.value,
      });
      if (result.ok === true) {
        message.textContent = VIEW_TEXTS.done;
        username.value = '';
        resetCode.value = '';
        if (typeof onReset === 'function') onReset(result);
        return;
      }
      message.textContent = result.message;
    } finally {
      newPassword.value = '';
      confirmPassword.value = '';
      busy = false;
      submit.disabled = false;
    }
  });

  return { form, username, resetCode, newPassword, confirmPassword, submit, message };
}
