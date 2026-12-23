// Password change, the row step. After the change call answers 200, every live transcription of the
// account that still sits at the old key version is opened with the old data key, sealed again with
// the new data key at the new version, and uploaded. Every page is read before the first upload, and
// one bad row never stops the rest. The sign-in runs the same step while the server holds a previous key.
// The list, the upload and the frame codec are injected. This module
// keeps no state and touches no page, no network and no storage.
import { createCipher } from './aesgcm.js';
import { recordAad } from './conversion-encrypt.js';
import { encodeBase64Padded, wipeBytes } from './signin-link.js';

// The most pages one run reads. A server that keeps answering more = true stops at this cap: run() counts it
// as a list failure and preflight() answers too_many, so neither can loop for ever.
const MAX_PAGES = 1000;
const NONCE_BYTES = 12;
const TAG_BYTES = 16;
// The smallest frame: a nonce and a tag around an empty ciphertext.
const FRAME_MIN_BYTES = NONCE_BYTES + TAG_BYTES;
// Standard padded base64: whole groups of four characters, and a last group that may carry padding.
const PADDED_BASE64 = /^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/;

function isObject(value) {
  return value !== null && typeof value === 'object';
}

function isString(value) {
  return typeof value === 'string';
}

function isVersion(value) {
  return Number.isInteger(value) && value >= 1;
}

function resultOf(counts) {
  return { converted: 0, skipped: 0, failed: 0, listFailed: false, signedOut: false, ...counts };
}

// Splits standard padded base64 into the nonce, ciphertext and tag of a record frame, or returns null.
// Only the canonical text is accepted: the decoded bytes must encode back to the same string.
export function decodeRowFrame(text) {
  if (!isString(text) || text === '' || !PADDED_BASE64.test(text)) return null;
  let binary;
  try {
    binary = atob(text);
  } catch {
    return null;
  }
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i += 1) bytes[i] = binary.charCodeAt(i);
  if (bytes.length < FRAME_MIN_BYTES || encodeBase64Padded(bytes) !== text) return null;
  return {
    nonce: bytes.slice(0, NONCE_BYTES),
    ciphertext: bytes.slice(NONCE_BYTES, bytes.length - TAG_BYTES),
    tag: bytes.slice(bytes.length - TAG_BYTES),
  };
}

// Joins a sealed record into frame text: the nonce, then the ciphertext, then the tag, as standard
// padded base64. Null for any shape that is not a sealed record.
export function encodeRowFrame(sealed) {
  if (!isObject(sealed)) return null;
  const { nonce, ciphertext, tag } = sealed;
  if (!(nonce instanceof Uint8Array) || nonce.length !== NONCE_BYTES) return null;
  if (!(ciphertext instanceof Uint8Array)) return null;
  if (!(tag instanceof Uint8Array) || tag.length !== TAG_BYTES) return null;
  const frame = new Uint8Array(NONCE_BYTES + ciphertext.length + TAG_BYTES);
  frame.set(nonce, 0);
  frame.set(ciphertext, NONCE_BYTES);
  frame.set(tag, NONCE_BYTES + ciphertext.length);
  return encodeBase64Padded(frame);
}

// A row that needs no work: a delete record, or a row sealed at the new version.
function isSettled(item, newVersion) {
  return isObject(item) && (item.deleted === true || item.key_version === newVersion);
}

// Returns { run, preflight, below }. run(...) answers { converted, skipped, failed, listFailed, signedOut } and
// never throws.
export function createRowRekey({ listPage, upload, decodeFrame, encodeFrame, strict }) {
  // Reads every page, in order, before any upload. Answers { status, items } where status is 'ok', 'signed_out',
  // 'list_failed' or 'too_many' (the page cap is reached; items holds the rows of the pages read). Any answer other than a 200 with an items array is a
  // list failure. A page that says more with no usable next cursor is a list failure too.
  async function readAllPages(token) {
    const items = [];
    let since = null;
    for (let pages = 0; ; pages += 1) {
      if (pages >= MAX_PAGES) return { status: 'too_many', items };
      let answer;
      try {
        answer = await listPage(token, since);
      } catch {
        return { status: 'list_failed', items: null };
      }
      const status = isObject(answer) ? answer.status : 0;
      if (status === 401 || status === 403) return { status: 'signed_out', items: null };
      const body = isObject(answer) ? answer.body : null;
      if (status !== 200 || !isObject(body) || !Array.isArray(body.items)) {
        return { status: 'list_failed', items: null };
      }
      if (body.more === true && (!isString(body.next) || body.next === '')) {
        return { status: 'list_failed', items: null };
      }
      for (const item of body.items) items.push(item);
      if (body.more !== true) return { status: 'ok', items };
      since = body.next;
    }
  }

  // The row ceiling, asked before the change request. Walks the list the way run() does, uploads nothing, and
  // answers { status }: 'ok', 'too_many' (the page cap was reached), 'signed_out' or 'list_failed'.
  async function preflight({ token } = {}) {
    if (!isString(token) || token === '') return { status: 'signed_out' };
    const pulled = await readAllPages(token);
    return { status: pulled.status };
  }

  // The injected R1 check. A throw counts as a refusal.
  function strictOk(plain) {
    try {
      return strict(plain) === true;
    } catch {
      return false;
    }
  }

  // Opens one row with the old key and the old-version AAD. Null when the row cannot be opened.
  function openRow(item, clientId, job) {
    try {
      const frame = decodeFrame(item.encrypted);
      if (!isObject(frame)) return null;
      const plain = job.oldCipher.open(frame, recordAad(clientId, job.oldVersion));
      return plain instanceof Uint8Array ? plain : null;
    } catch {
      return null;
    }
  }

  // Seals the plaintext under the new key at the new version, then wipes the plaintext. The wipe runs
  // on every path. Null when the seal or the frame text cannot be made.
  function sealRow(plain, clientId, job) {
    let sealed = null;
    try {
      sealed = job.newCipher.seal(plain, recordAad(clientId, job.newVersion));
    } catch {
      sealed = null;
    }
    job.wipe(plain);
    if (sealed === null) return null;
    try {
      const encrypted = encodeFrame(sealed);
      return isString(encrypted) ? encrypted : null;
    } catch {
      return null;
    }
  }

  // Sends one re-encrypted row. Only a confirmed upload counts as converted. 'refused' is an answer that refuses
  // this row, or a server error on the second try too; 'unsent' is everything that can pass; 'stopped' means no send.
  async function sendRow(clientId, encrypted, job) {
    for (let attempt = 0; attempt < 2; attempt += 1) {
      if (job.stopped()) return 'stopped';
      let answer;
      try {
        answer = await upload(clientId, job.newVersion, encrypted);
      } catch {
        return 'unsent';
      }
      if (answer === 'CONFIRMED') return 'converted';
      if (answer === 'REFUSED') return 'refused';
      if (answer !== 'SERVER_ERROR') return 'unsent';
    }
    return 'refused';
  }

  // Converts one listed row. Answers 'converted', 'skipped', 'unreadable', 'refused', 'unsent' or 'stopped'.
  async function convertRow(item, job) {
    if (!isObject(item)) return 'unreadable';
    if (isSettled(item, job.newVersion)) return 'skipped';
    if (item.key_version > job.newVersion) return 'unsent';
    if (item.key_version !== job.oldVersion) return 'unreadable';
    const clientId = item.client_id;
    if (!isString(clientId) || clientId === '') return 'unreadable';
    const plain = openRow(item, clientId, job);
    if (plain === null) return 'unreadable';
    if (!strictOk(plain)) {
      job.wipe(plain);
      return 'unreadable';
    }
    const encrypted = sealRow(plain, clientId, job);
    if (encrypted === null) return 'unsent';
    return sendRow(clientId, encrypted, job);
  }

  // Tells the caller about one row. A throw there never stops the rows.
  function tell(onRow, item, outcome, done, total) {
    if (typeof onRow !== 'function') return;
    const row = isObject(item) ? item : {};
    try {
      onRow({ done, total, outcome, clientId: row.client_id, storedAt: row.stored_at });
    } catch {
      // The count of the run does not depend on the caller.
    }
  }

  // The live rows below a version, counted with no upload. Answers { status, count }; with 'too_many' the count is the
  // one of the pages read.
  async function below({ token, version } = {}) {
    if (!isString(token) || token === '') return { status: 'signed_out', count: 0 };
    const pulled = await readAllPages(token);
    if (pulled.items === null) return { status: pulled.status, count: 0 };
    const older = pulled.items.filter((row) => isObject(row) && row.deleted !== true && row.key_version < version);
    return { status: pulled.status, count: older.length };
  }

  // onRow({ done, total, outcome, clientId, storedAt }) is called after each row; done and total count the rows
  // that need work. stopped() is asked before each row and before each upload: true ends the run. With partial, a list
  // over the page cap is no list failure: the rows of the pages read are sent, and the answer carries tooMany.
  async function run({ token, oldDek, newDek, oldVersion, newVersion, wipe, onRow, stopped, partial }) {
    // A backoff upload gives its retry budget back at the start of each run.
    if (typeof upload.reset === 'function') upload.reset();
    if (!isString(token) || token === '') return resultOf({ signedOut: true });
    if (!isVersion(oldVersion) || !isVersion(newVersion) || newVersion <= oldVersion) {
      return resultOf({ listFailed: true });
    }
    let oldCipher;
    let newCipher;
    try {
      oldCipher = createCipher(oldDek);
      newCipher = createCipher(newDek);
    } catch {
      return resultOf({ listFailed: true });
    }
    const pulled = await readAllPages(token);
    if (pulled.status === 'signed_out') return resultOf({ signedOut: true });
    const tooMany = pulled.status === 'too_many' && partial === true;
    if (pulled.status !== 'ok' && !tooMany) return resultOf({ listFailed: true });
    const job = {
      oldCipher,
      newCipher,
      oldVersion,
      newVersion,
      wipe: typeof wipe === 'function' ? wipe : wipeBytes,
      stopped: typeof stopped === 'function' ? stopped : () => false,
    };
    const result = resultOf(tooMany ? { tooMany } : {});
    const total = pulled.items.filter((row) => !isSettled(row, newVersion)).length;
    let done = 0;
    for (const item of pulled.items) {
      if (job.stopped()) break;
      const outcome = await convertRow(item, job);
      if (outcome === 'stopped') break;
      result[outcome === 'converted' || outcome === 'skipped' ? outcome : 'failed'] += 1;
      if (outcome !== 'skipped') done += 1;
      tell(onRow, item, outcome, done, total);
    }
    return result;
  }

  return { run, preflight, below };
}
