// Registration view: the DOM part of the registration module. Everything is built inside the root it
// is given: no document lookups by id, no window, no browser storage. Every piece of text goes in with
// textContent, so a hostile sentence from the server ends up as literal text and never as markup.
// The fields live in a real form, so Enter submits exactly like the button. The status line is a live
// region, so a screen reader announces a refusal. The password is cleared on every run, so nothing of it
// stays on the page; the username stays, so a typo can be fixed.
// The flow arrives ready-made through the `register` option, so this file imports no flow module.
// Each box sits under a visible label, built the way the Log In card builds its own: a "field" block holding a
// <label> whose for names the box's id, then the box. The label is the box's accessible name, so the box carries
// no aria-label repeating it. The ids are fixed and start with "register-": mount the view once per page.

export const VIEW_TEXTS = Object.freeze({
  username_label: 'Username',
  password_label: 'Password',
  submit: 'Create account',
  created: 'Your account is ready, and your keys are stored.',
  busy: 'Creating your account. This takes a few seconds.',
});

// The words around the form: first on a server without an account, as the page itself carries them, own on any other.
export const SIGN_UP_TEXTS = Object.freeze({
  first: Object.freeze({
    link: 'First time on this server? Set up the admin account',
    heading: 'Set up the admin account',
    note: 'The first account on a new server becomes its admin.',
  }),
  own: Object.freeze({
    link: 'New here? Sign up',
    heading: 'Sign up',
    note: 'Choose a username and a password for your own account.',
  }),
});

// Draws what the server says about sign-up: the line under the Log In form, and the heading and the note of the setup
// view. While nothing is known, the words on the page stand.
export function paintSignUp(line, view, signUp) {
  if (signUp === 'unknown') return;
  const words = signUp === 'first' ? SIGN_UP_TEXTS.first : SIGN_UP_TEXTS.own;
  line.hidden = signUp === 'closed';
  line.querySelector('a').textContent = words.link;
  view.querySelector('h1').textContent = words.heading;
  view.querySelector('.note').textContent = words.note;
}

const FIELD_IDS = Object.freeze({
  username: 'register-username',
  password: 'register-password',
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

export function mountRegister(root, { register, onRegistered }) {
  const username = document.createElement('input');
  username.type = 'text';
  username.setAttribute('autocomplete', 'username');

  const password = document.createElement('input');
  password.type = 'password';
  password.setAttribute('autocomplete', 'new-password');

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
      });
      if (result.ok === true) {
        message.textContent = VIEW_TEXTS.created;
        password.value = '';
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

  return { form, username, password, submit, message };
}
