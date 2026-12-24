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

// The title for a view and what the server says about sign-up: only the first account is the admin account.
export function titleOf(route, signUp) {
  return route === 'setup' && (signUp === 'open' || signUp === 'closed') ? 'Sign up' : TITLES[route];
}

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
// the visitor may not open. signUp is what the server says about sign-up: with 'first' (no account yet) a signed-out
// visitor finds the setup in place of Home and of the reset, and with 'closed' nobody finds the setup.
export function resolve(hash, { signedIn, isAdmin, signUp }) {
  const view = named(hash, { signedIn, isAdmin });
  if (signUp === 'first' && signedIn !== true && (view === HOME || view === 'reset')) return 'setup';
  return signUp === 'closed' && view === 'setup' ? HOME : view;
}

// What a new answer about sign-up does to a signed-out page: 'draw' draws its view again, 'home' opens Home, 'stay' changes
// nothing. was is what the server said before; held says that the setup form runs or was just answered. Such a form stays,
// so that its answer can be read. A form that stood in place of Home makes way for it once the server has an account.
export function onAnswer(shown, { was, signUp, held }) {
  if (shown !== 'setup') return 'draw';
  if (held) return signUp === 'closed' ? 'stay' : 'draw';
  return was === 'first' ? 'home' : 'draw';
}

function named(hash, { signedIn, isAdmin }) {
  const fallback = signedIn === true ? SIGNED_IN_HOME : HOME;
  const name = parseHash(hash);
  if (name === null) return fallback;
  if (name === ADMIN_ALIAS) return signedIn === true && isAdmin === true ? 'settings' : fallback;
  if (ROUTES[name] === 'signed_in' && signedIn !== true) return fallback;
  return name;
}

// The fragment to write for a view.
export function hashFor(route) {
  return '#' + (Object.hasOwn(ROUTES, route) ? route : HOME);
}
