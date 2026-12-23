// Website router: turns the URL fragment into one of the site's views, and refuses a view the visitor may not
// open. Pure: no DOM, no window, no history; the page reads the fragment and writes the answer back.

// Every view of the site, with who may open it. 'any' is open to everyone, 'signed_in' needs a session.
export const ROUTES = Object.freeze({
  home: 'any',
  reset: 'any',
  setup: 'any',
  download: 'any',
  history: 'signed_in',
  devices: 'signed_in',
  settings: 'signed_in',
  how: 'any',
  about: 'any',
});

// The title of the window on each view.
export const TITLES = Object.freeze({
  home: 'Breaker', reset: 'Complete your reset', setup: 'Set up the admin account', history: 'History', devices: 'Devices', settings: 'Settings', download: 'Get the App',
  how: 'How it works', about: 'About',
});

export const HOME = 'home';
// Where a signed-in person lands when the fragment names no view.
export const SIGNED_IN_HOME = 'home';
// The admin sections live inside the settings view. The fragment '#admin' is an alias for it and opens only
// for a session whose login said the role is admin.
const ADMIN_ALIAS = 'admin';

// The view a fragment names: '#history' gives 'history'. Anything else (empty, unknown, odd characters, a
// query or a second part) gives null.
export function parseHash(hash) {
  if (typeof hash !== 'string') return null;
  const name = hash.startsWith('#') ? hash.substring(1) : hash;
  if (name === ADMIN_ALIAS) return ADMIN_ALIAS;
  return Object.hasOwn(ROUTES, name) ? name : null;
}

// The view to show for a fragment and a visitor. An empty or unknown fragment, or a view the visitor may not open,
// goes to home, signed in or not. For an admin, '#admin' shows settings; for anyone else it falls back like any view
// the visitor may not open.
export function resolve(hash, { signedIn, isAdmin }) {
  const fallback = signedIn === true ? SIGNED_IN_HOME : HOME;
  const named = parseHash(hash);
  if (named === null) return fallback;
  if (named === ADMIN_ALIAS) return signedIn === true && isAdmin === true ? 'settings' : fallback;
  if (ROUTES[named] === 'signed_in' && signedIn !== true) return fallback;
  return named;
}

// The fragment to write for a view.
export function hashFor(route) {
  return '#' + (Object.hasOwn(ROUTES, route) ? route : HOME);
}
