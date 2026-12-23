// Site text: the pure text helpers for the website page. No DOM, no window, no location.
// Every sentence is written with textContent by the page that mounts the views.
import { conversionSummaryText } from './signin.js';

export const PAGE_MESSAGES = Object.freeze({
  not_available: 'Signing in is not available in this browser.',
  signing_in: 'Signing in. This takes a few seconds.',
  signed_out: 'You are signed out.',
  session_ended: 'Your session ended, so sign in again.',
  registered: 'Your account is ready. Sign in with it below.',
  reset_done: 'Your password is reset. Sign in with your new password.',
  reset: 'This account was reset on ',
  rekeyed: 'The keys of this account last changed on ',
  restoring: 'Signing you back in.',
  kept: 'Signed in on this browser',
  offline: 'You are offline. Your saved sign-in is kept, and some pages may not load.',
  keep_label: 'Keep me signed in',
});

// A stored_at or last_seen stamp as local text; a stamp that does not parse is shown as it came.
export function formatStamp(iso) {
  if (typeof iso !== 'string' || iso === '') return '';
  const ms = Date.parse(iso);
  return Number.isNaN(ms) ? iso : new Date(ms).toLocaleString();
}

// The one banner line after a sign-in: the reset and re-key dates (each only when the login carried one) and the
// pending conversion counts (only when there was something to convert).
export function bannerText(info, format = formatStamp) {
  const parts = [];
  if (info.resetAt !== null) parts.push(PAGE_MESSAGES.reset + format(info.resetAt) + '.');
  if (info.rekeyedAt !== null) parts.push(PAGE_MESSAGES.rekeyed + format(info.rekeyedAt) + '.');
  const c = info.conversion;
  if (c.converted + c.skipped + c.failed > 0) parts.push(conversionSummaryText(c));
  return parts.join(' ');
}

// The banner line after a registration that signed the new account in. The name is plain text, never markup.
export function signedUpText(name) {
  return 'Account created. You are signed in as ' + String(name) + '.';
}
