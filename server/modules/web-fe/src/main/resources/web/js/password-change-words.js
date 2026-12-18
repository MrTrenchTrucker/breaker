// The words of the password change on the settings view: one frozen table. It holds the outcome
// sentences a change can answer with and the labels of its fields and its button, and the sentence shown while a retry waits. Every sentence is
// plain printable ASCII and carries no digit. Where a sentence repeats the text of another view, it is
// the same text, copied. This file imports nothing, touches no page, the network or storage, and keeps
// no state.
export const MESSAGES = Object.freeze({
  label_current: 'Current password',
  label_new: 'New password',
  label_confirm: 'Type the new password again',
  button: 'Change password',
  signed_out: 'You are signed out, so the password was not changed. Sign in again.',
  unreachable_before: 'The server could not be reached or did not answer, so nothing was changed. Try again later.',
  too_short: 'The password must be at least twelve characters.',
  kdf_refused: 'The account key settings are outside the allowed range.',
  derive_refused: 'The password could not be checked.',
  keys_failed: 'The new account keys could not be prepared, so nothing was changed.',
  wrong_password: 'The current password was not accepted.',
  reset_pending: 'This account is waiting for a reset to be completed, so finish that first.',
  held: 'A password change on this account is not finished. Sign in on the app to finish it, then come back.',
  refused: 'The password could not be changed, so nothing was changed.',
  too_many_rows: 'This account is too large to change on the website, but the app can do it. Nothing was changed.',
  locked: 'The account is locked after too many wrong tries, so try again later.',
  rate_limited: 'Too many requests. Try again later.',
  unavailable: 'The service is unavailable, try again later.',
  server_error: 'The server could not complete the change. The password may or may not have gone through, so sign in again to check.',
  network: 'The connection failed. The password may or may not have gone through, so sign in again to check.',
  changed: 'Your password was changed. Sign in again with the new password. Your other devices will sign in again too. Agent results that were waiting to be read were lost.',
  changed_rows_pending: 'Your password has been changed, but some transcriptions are not yet re-encrypted. Sign in on your phone with the new password so the app can finish them, then come back.',
});

// The sentence shown in the status line while a retry waits. It sits outside the table above, which holds only
// outcome keys and label keys.
export const WAITING_SENTENCE = 'Waiting a moment before trying again.';
