// The save of a take spoken on the website: the take goes into the person's History. It is written as the record
// the app writes, sealed with the person's data key in the browser and sent through POST /v1/sync, the way an
// agent result is stored. A take belongs to the session it was spoken in: the key, the key version and the token
// are read once, and nothing is sent or said once another session is there. A lost answer is repeated once with
// the same client id, so it cannot make a second entry. No DOM and no storage of its own, and no words of a take
// in any sentence or error.

import { createCipher } from './aesgcm.js';
import { createRecordEncrypt } from './conversion-encrypt.js';
import { createRecordUpload } from './conversion-upload.js';
import { randomBytes } from './vendor/noble-ciphers/utils.js';

export const SAVE_WORDS = Object.freeze({
  saved: 'Saved to History', failed: 'Not saved to History. Copy the text.',
  earlier: 'The dictation before this one was not saved to History.',
});

// The one wait before the one repeat, in milliseconds.
const REPEAT_AFTER_MS = 2000;
// The word the server writes as the model into its own copy of a result.
const MODEL = 'server';

// A version 4 UUID in lower case, from 16 bytes of the random source.
function clientIdFrom(random) {
  const bytes = new Uint8Array(random(16));
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

// The plain bytes of the record: its six members in the order History's strict reader takes.
function recordBytes(text, durationMs, takenAt) {
  return new TextEncoder().encode(JSON.stringify({
    v: 1, text, source: 'server', model: MODEL,
    duration_ms: Number.isFinite(durationMs) && durationMs >= 0 ? Math.round(durationMs) : 0,
    created_at: new Date(takenAt).toISOString(),
  }));
}

export function createMicSave({ session, encrypt, upload, now, random, wait }) {
  // Answers 'SAVED', 'NOT_SAVED' or 'DROPPED' and never rejects. The record is sealed before the first wait, so a
  // sign-out that wipes the key afterwards cannot change what is sent.
  return async function save({ text, durationMs, takenAt }) {
    if (typeof text !== 'string' || text.trim() === '') return 'DROPPED';
    try {
      const dek = session.dek();
      const keyVersion = session.keyVersion();
      const token = session.getToken();
      if (!dek || !keyVersion || !token) return 'NOT_SAVED';
      const clientId = clientIdFrom(random);
      const plain = recordBytes(text, durationMs, Number.isFinite(takenAt) ? takenAt : now());
      let sealed;
      try {
        sealed = encrypt(dek, plain, clientId, keyVersion);
      } finally {
        plain.fill(0);
      }
      if (sealed === null) return 'NOT_SAVED';
      for (let attempt = 1; attempt <= 2; attempt += 1) {
        if (attempt === 2) await wait(REPEAT_AFTER_MS);
        if (session.getToken() !== token) return 'DROPPED';
        let answer = 'FAILED';
        try {
          answer = await upload(token, clientId, keyVersion, sealed);
        } catch {
          // No answer is an answer that did not confirm.
        }
        if (session.getToken() !== token) return 'DROPPED';
        if (answer === 'CONFIRMED') return 'SAVED';
      }
      return 'NOT_SAVED';
    } catch {
      return 'NOT_SAVED';
    }
  };
}

// The two functions the page hands to the microphone card. One is made for the whole page, so a take that was
// spoken before Home was opened again still counts as the earlier one.
export function mountMicSave({ session, fetchFn, home, now = () => Date.now() }) {
  const save = createMicSave({
    session,
    encrypt: (dek, bytes, clientId, keyVersion) => createRecordEncrypt({ cipher: createCipher(dek) })(bytes, clientId, keyVersion),
    upload: (token, clientId, keyVersion, sealed) => createRecordUpload({ baseUrl: '', fetchFn, getToken: () => token })(clientId, keyVersion, sealed),
    now,
    random: randomBytes,
    wait: (ms) => new Promise((resolve) => { globalThis.setTimeout(resolve, ms); }),
  });
  // The number of the newest take with words, and whether the line has called a take not saved. No words of a take
  // are kept after its save.
  let takes = 0;
  let lost = false;

  // The words are shown first: nothing that happens to the save changes or clears them. A sentence about these words
  // is said only while they are on the page. A take that was not saved is named again when a newer one replaces it.
  async function onResult(text, detail) {
    takes += 1;
    const take = takes;
    const replaced = lost && home.hasWords();
    lost = false;
    home.showDictation(text);
    if (replaced) home.showSentence(SAVE_WORDS.earlier);
    const outcome = await save({ text, durationMs: detail?.durationMs, takenAt: detail?.takenAt });
    const onPage = take === takes && home.shows(text);
    if (outcome === 'NOT_SAVED') {
      if (onPage) lost = true;
      home.showSentence(onPage ? SAVE_WORDS.failed : SAVE_WORDS.earlier);
    } else if (outcome === 'SAVED' && onPage && home.lineIsFree()) {
      home.showSentence(SAVE_WORDS.saved);
    }
  }

  return { onResult, onSentence: home.showSentence };
}
