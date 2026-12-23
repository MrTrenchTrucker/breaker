// Site text: the pure text helpers for the website page. No DOM, no window, no location.
// Every sentence is written with textContent by the page that mounts the views.
import { WAITING_SENTENCE } from './password-change-words.js';

export const PAGE_MESSAGES = Object.freeze({
  not_available: 'Signing in is not available in this browser.',
  signing_in: 'Signing in. This takes a few seconds.',
  signed_out: 'You are signed out.',
  session_ended: 'Your session ended, so sign in again.',
  changed: 'Your password was changed. Sign in with the new password.',
  not_changed: 'Your session ended, so the password was not changed. Sign in again.',
  rows_left: 'Some transcriptions are finished when you sign in.',
  registered: 'Your account is ready. Sign in with it below.',
  reset_done: 'Your password is reset. Sign in with your new password.',
  reset: 'This account was reset on ',
  rekeyed: 'The keys of this account last changed on ',
  reset_history: ' History starts empty after a reset.',
  not_saved: 'Some agent results may be missing from History. Sign in again later to try once more.',
  restoring: 'Signing you back in.',
  kept: 'Signed in on this browser',
  offline: 'You are offline. Your saved sign-in is kept, and some pages may not load.',
  keep_label: 'Keep me signed in',
});

// The line after a committed password change. It adds how many agent results could not be saved, when any, and that
// the next sign-in finishes the older rows, when some are left.
export function changedText(lost, rowsLeft) {
  const parts = [PAGE_MESSAGES.changed];
  if (Number.isInteger(lost) && lost > 0) {
    parts.push(lost === 1 ? '1 agent result could not be saved and was lost.'
      : String(lost) + ' agent results could not be saved and were lost.');
  }
  if (rowsLeft === true) parts.push(PAGE_MESSAGES.rows_left);
  return parts.join(' ');
}

// A stored_at or last_seen stamp as local text; a stamp that does not parse is shown as it came.
export function formatStamp(iso) {
  if (typeof iso !== 'string' || iso === '') return '';
  const ms = Date.parse(iso);
  return Number.isNaN(ms) ? iso : new Date(ms).toLocaleString();
}

// The sentence about rows that open with no key. With keyLost the previous key itself did not open, so the rows may be
// good ones that another device can bring back.
function unreadableText(count, keyLost) {
  if (keyLost === true) {
    return count === 1
      ? '1 older entry could not be opened here. Do not delete it if a phone is signed in to this account: it may bring it back.'
      : String(count) + ' older entries could not be opened here. Do not delete them if a phone is signed in to this '
        + 'account: it may bring them back.';
  }
  return count === 1
    ? '1 older transcription could not be opened. History shows it as "cannot be read", and you can delete it there.'
    : String(count) + ' older transcriptions could not be opened. History shows them as "cannot be read", and you can '
      + 'delete them there.';
}

// The sentence about good rows the server refused, named by the time History shows for them.
function refusedText(rows, format) {
  const named = rows.slice(0, 3).map((row) => format(row.storedAt)).join('; ');
  if (rows.length === 1) {
    return 'The transcription from ' + named + ' could not be moved to the new password. It is not damaged, so do not '
      + 'delete it. The next sign-in tries again.';
  }
  const more = rows.length > 3 ? ' and ' + String(rows.length - 3) + ' more' : '';
  return 'The transcriptions from ' + named + more + ' could not be moved to the new password. They are not damaged, '
    + 'so do not delete them. The next sign-in tries again.';
}

// What the sign-in status line shows while older rows are re-sealed. say(text) writes that line.
export function signInWatch(say) {
  let line = PAGE_MESSAGES.signing_in;
  return {
    onProgress(done, total) {
      line = 'Finishing an earlier password change: ' + done + ' of ' + total
        + (total === 1 ? ' transcription.' : ' transcriptions.');
      say(line);
    },
    onWait(waiting) { say(waiting ? WAITING_SENTENCE : line); },
  };
}

// The banner line after a sign-in that says what is wrong; it is empty when the person has nothing to know or to do. It
// names the rows a re-seal left behind and, of the pending agent results, only a failed one, because the next sign-in
// tries it again: a converted one is in History, and nobody can act on a skipped one. A reset is named whenever its date
// is new to this browser, however long ago it is, because it empties History and because nobody may be able to hide it
// from the person. Without seen dates it is always named.
export function bannerText(info, format = formatStamp, seen = null) {
  const parts = [];
  if (info.resetAt !== null && !(seen !== null && seen.has(info.resetAt))) {
    parts.push(PAGE_MESSAGES.reset + format(info.resetAt) + '.' + PAGE_MESSAGES.reset_history);
  }
  if (info.unreadable > 0) parts.push(unreadableText(info.unreadable, info.keyLost));
  if (info.refused?.length > 0) parts.push(refusedText(info.refused, format));
  if (info.conversion.failed > 0) parts.push(PAGE_MESSAGES.not_saved);
  return parts.join(' ');
}

// The sentence for a change of the keys that this browser has not named to the person. It shows a change somebody else
// made, so it is a safety sign and not a warning: the page shows it once, and a page change takes it away.
export function keyChangeText(info, seen, format = formatStamp) {
  return info.rekeyedAt === null || seen.has(info.rekeyedAt) ? '' : PAGE_MESSAGES.rekeyed + format(info.rekeyedAt) + '.';
}

// The banner line after a registration that signed the new account in. The name is plain text, never markup.
export function signedUpText(name) {
  return 'Account created. You are signed in as ' + String(name) + '.';
}
