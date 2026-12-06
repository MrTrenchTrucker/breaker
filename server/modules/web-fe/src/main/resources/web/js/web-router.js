// Website router: turns the URL fragment into one of the site's views, and refuses a view the visitor may not
// open. Pure: no DOM, no window, no history; the page reads the fragment and writes the answer back.

// Every view of the site, with who may open it. 'any' is open to everyone, 'signed_in' needs a session.
export const ROUTES = Object.freeze({
  home: 'any',
  download: 'any',
  history: 'signed_in',
  devices: 'signed_in',
});

export const HOME = 'home';
// Where a signed-in person lands when the fragment names no view.
export const SIGNED_IN_HOME = 'history';

// The view a fragment names: '#history' gives 'history'. Anything else (empty, unknown, odd characters, a
// query or a second part) gives null.
export function parseHash(hash) {
  if (typeof hash !== 'string') return null;
  const name = hash.startsWith('#') ? hash.substring(1) : hash;
  return Object.hasOwn(ROUTES, name) ? name : null;
}

// The view to show for a fragment and a visitor. A view the visitor may not open falls back to home; an empty
// or unknown fragment goes to home, or to the history view once signed in.
export function resolve(hash, { signedIn }) {
  const named = parseHash(hash);
  if (named === null) return signedIn === true ? SIGNED_IN_HOME : HOME;
  const need = ROUTES[named];
  if (need === 'signed_in' && signedIn !== true) return HOME;
  return named;
}

// The fragment to write for a view.
export function hashFor(route) {
  return '#' + (Object.hasOwn(ROUTES, route) ? route : HOME);
}
