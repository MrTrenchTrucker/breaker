// Password change, previous-key wrap (ADR-006, ADR-018): the OLD data key, wrapped under the NEW one, so
// the account keeps the previous key until its rows are re-encrypted. The second part is the step a sign-in
// runs while the server holds that key. No page, no storage and no network of its own, and no state between
// runs. The optional fourth argument of wrapPrevious is the test hook of createCipher (its random option):
// page code must never pass it.
import { createCipher } from './aesgcm.js';
import { wipeBytes } from './signin-link.js';

// The purpose of a previous-key blob, built from parts (the same shape bootstrap-crypto.js uses).
const PREV_PURPOSE = ['breaker', 'prev', 'dek', 'v2'].join('-');

// One refusal for an old version that is not a whole number of at least 1. Key refusals come from aesgcm.js.
export class WrapRefused extends Error {
  constructor() {
    super('previous-key wrap refused');
    this.name = 'WrapRefused';
  }
}

// The old version is written into the associated data in decimal, so it must be a safe whole number of
// at least 1: a larger value would not print as plain decimal digits.
function requireVersion(oldVersion) {
  if (!Number.isSafeInteger(oldVersion) || oldVersion < 1) throw new WrapRefused();
}

// The associated data of a previous-key blob: the ASCII purpose, one LF byte, then the decimal old version.
export function prevAad(oldVersion) {
  requireVersion(oldVersion);
  return new TextEncoder().encode(PREV_PURPOSE + '\n' + String(oldVersion));
}

// Wraps the old data key under the new one, with the previous-key associated data. The answer is 60 bytes:
// nonce(12) | ciphertext(32) | tag(16). Both keys must be 32-byte Uint8Arrays; aesgcm.js refuses others.
export function wrapPrevious(newDek, oldDek, oldVersion, options = {}) {
  const aad = prevAad(oldVersion);
  return createCipher(newDek, options).wrapDek(oldDek, aad);
}

// Opens a previous-key blob. Answers the 32-byte previous data key, or null when it does not open.
export function unwrapPrevious(newDek, wrapped, oldVersion) {
  try {
    return createCipher(newDek).unwrapDek(wrapped, prevAad(oldVersion));
  } catch {
    return null;
  }
}

// The re-seal at sign-in. createRows({ token, stopped, onWait }) answers the row step of password-change-rows.js.
// run answers { outcome, unreadable, refused, keyLost } and never throws. outcome is 'ok', 'signed_out' or 'unfinished';
// unreadable is the number of rows that open with no key held here; refused lists { id, storedAt } of the good
// rows the server refused. Either kind leaves the outcome 'ok'. An unsent row makes it 'unfinished'. A list over the page
// cap does so too while the run moved a row: a moved row goes to the end of the list, so the next sign-in reads the rows
// that are left. When none could be moved, a further stop helps nobody, and the outcome is 'ok'.
// keyLost is true when the previous key itself does not open: the rows may be good, and another device may hold their
// key.
export function createRekeyAtSignin({ createRows }) {
  async function run({ token, dek, keyVersion, wrapped, stopped = () => false, onProgress = () => {}, onWait = () => {} }) {
    let newDek = null;
    let oldDek = null;
    let unreadable = 0;
    let unsent = false;
    const refused = [];
    const answer = (outcome) => ({ outcome, unreadable, refused, keyLost: newDek !== null && oldDek === null });
    const onRow = (row) => {
      if (row.outcome === 'unreadable') unreadable += 1;
      if (row.outcome === 'refused') refused.push({ id: row.clientId, storedAt: row.storedAt });
      if (row.outcome === 'unsent') unsent = true;
      if (row.outcome !== 'skipped') onProgress(row.done, row.total);
    };
    try {
      // Copies of its own, taken before the first wait, so a sign-out elsewhere never changes a key in use.
      newDek = new Uint8Array(dek);
      oldDek = unwrapPrevious(newDek, wrapped, keyVersion - 1);
      const rows = createRows({ token, stopped, onWait });
      if (oldDek === null) {
        // No row below the key version can be re-sealed here, so they are counted and none is sent.
        const listed = await rows.below({ token, version: keyVersion });
        if (listed.status === 'signed_out') return answer('signed_out');
        if ((listed.status !== 'ok' && listed.status !== 'too_many') || stopped()) return answer('unfinished');
        unreadable = listed.count;
        return answer('ok');
      }
      const result = await rows.run({
        // A row that cannot be sent ends the run: with no network each further row would wait for its own timeout.
        token, oldDek, newDek, oldVersion: keyVersion - 1, newVersion: keyVersion, partial: true,
        stopped: () => stopped() || unsent, onRow,
      });
      if (result.signedOut === true) return answer('signed_out');
      const more = result.tooMany === true && result.converted > 0;
      return answer(result.listFailed === true || more || unsent || stopped() ? 'unfinished' : 'ok');
    } catch {
      return answer('unfinished');
    } finally {
      wipeBytes(newDek);
      wipeBytes(oldDek);
    }
  }

  return { run };
}
