// Toggle button: an on/off control built as a native button with role switch.
// The state is true, false or null. Null is unknown, the state before the first
// answer arrives: the text is empty, the button is disabled and has no
// aria-checked attribute. setState sets the state and getState reads it. The text
// is set with textContent only, and the button takes its clicks from the browser,
// so this module adds no event handlers of its own.

export const TOGGLE_TEXTS = Object.freeze({ on: 'On', off: 'Off' });

// label is the words a screen reader says for the control. When label is not a string the button has no aria-label attribute.
export function createToggle(label) {
  const element = document.createElement('button');
  element.type = 'button';
  element.className = 'toggle';
  element.setAttribute('role', 'switch');
  if (typeof label === 'string') element.setAttribute('aria-label', label);
  let state = null;

  function setState(value) {
    if (value === true) {
      state = true;
      element.textContent = TOGGLE_TEXTS.on;
      element.setAttribute('aria-checked', 'true');
      element.className = 'toggle toggle-on';
      element.disabled = false;
    } else if (value === false) {
      state = false;
      element.textContent = TOGGLE_TEXTS.off;
      element.setAttribute('aria-checked', 'false');
      element.className = 'toggle toggle-off';
      element.disabled = false;
    } else {
      state = null;
      element.textContent = '';
      element.removeAttribute('aria-checked');
      element.className = 'toggle toggle-unknown';
      element.disabled = true;
    }
  }

  function getState() {
    return state;
  }

  setState(null);
  return { element, setState, getState };
}
