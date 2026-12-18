// Connection panel for the app download page: the steps that connect the Breaker app to this server. The panel is
// built with document.createElement and textContent only, and it shows the server address only when connectAddress
// accepts it.

export const CONNECT_TEXTS = Object.freeze({
  heading: 'Connect your phone',
  install: 'Install the app',
  server: 'In the app, open Settings, then Server address, and enter:',
  sign_in: 'Then tap Sign in with the website. The app opens this site to finish.',
});

const ADDRESS_RE = /^https?:\/\/[^\s@?#<>"'`\\\x00-\x1f\x7f\x80-\x9f]+$/;

// The origin when it is an http or https address with no whitespace, no control character (C0 or C1), and none of the
// characters @ ? # < > double quote, single quote, backtick or backslash, otherwise the empty string.
export function connectAddress(origin) {
  if (typeof origin !== 'string') return '';
  return ADDRESS_RE.test(origin) ? origin : '';
}

function element(tag, text = '', className = '') {
  const node = document.createElement(tag);
  node.textContent = text;
  if (className !== '') node.className = className;
  return node;
}

// The panel for an origin: the heading and the install line always, then the server line, the address and the
// sign-in line only when connectAddress accepts the origin.
export function buildConnectPanel(origin) {
  const address = connectAddress(origin);
  const panel = element('div', '', 'connect');
  panel.appendChild(element('h2', CONNECT_TEXTS.heading));
  panel.appendChild(element('h3', CONNECT_TEXTS.install));
  if (address !== '') {
    panel.appendChild(element('p', CONNECT_TEXTS.server));
    panel.appendChild(element('code', address, 'connect-address'));
    panel.appendChild(element('p', CONNECT_TEXTS.sign_in));
  }
  return panel;
}
