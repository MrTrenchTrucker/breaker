// The pure login steps shared by the app hand-off (signin.js) and the website session (web-session.js): the salt
// answer and its key settings check, the login answer check, the unwrap of the two stored keys and a plain byte
// comparison. No network, no DOM, no storage; every refusal is a result code, never a throw.
import { createCipher } from './aesgcm.js';
import { decodeBase64Padded, wipeBytes } from './signin-link.js';

// The purpose of the box private key blob, as ASCII bytes. It is built from parts, so the whole text is in no one literal.
const BOX_PURPOSE_PARTS = Object.freeze(['breaker', 'box', 'privkey', 'v1']);
const BOX_KEY_PURPOSE = new TextEncoder().encode(BOX_PURPOSE_PARTS.join('-'));

export const KDF_RANGES = Object.freeze({
  memory_kib: Object.freeze([65536, 262144]),
  iterations: Object.freeze([3, 10]),
  parallelism: Object.freeze([1, 4]),
});
export const OUTPUT_BYTES = 32;
export const WRAPPED_BYTES = 60;

function objectOrNull(value) { return value !== null && typeof value === 'object' ? value : null; }
// Reads a field of an answer, or undefined when the answer is not an object.
export function field(source, name) { return objectOrNull(source) ? source[name] : undefined; }
const missing = (value) => value === null || value === undefined;
export function isBytes(value, length) { return value instanceof Uint8Array && value.length === length; }
function inRange(value, [low, high]) { return Number.isInteger(value) && value >= low && value <= high; }

// A plain byte by byte comparison with no early exit.
export function sameBytes(a, b) {
  let diff = 0;
  for (let i = 0; i < a.length; i += 1) diff |= a[i] ^ b[i];
  return diff === 0;
}

// The salt answer: { salt, kdf } or { code }. A non-200 answer or one with no key settings is bad_credentials,
// so a missing account and a wrong password look the same.
export function readSaltAnswer(answer) {
  const body = field(answer, 'body');
  const kdf = objectOrNull(field(body, 'kdf_params'));
  if (field(answer, 'status') !== 200 || kdf === null) return { code: 'bad_credentials' };
  const salt = decodeBase64Padded(body.salt, 16);
  if (salt === null) return { code: 'bad_salt' };
  if (body.kdf_version !== 1) return { code: 'kdf_refused' };
  if (!inRange(kdf.memory_kib, KDF_RANGES.memory_kib) || !inRange(kdf.iterations, KDF_RANGES.iterations)
    || !inRange(kdf.parallelism, KDF_RANGES.parallelism)) return { code: 'kdf_refused' };
  const params = { memoryKib: kdf.memory_kib, iterations: kdf.iterations, parallelism: kdf.parallelism };
  return { salt, kdf: { ...params, outputLength: OUTPUT_BYTES } };
}

// The login answer. The token is handed back as soon as the answer carries one, even when the keys are then
// refused, so the caller can still log that session out. code is null when the answer is usable.
export function readLoginAnswer(answer) {
  const status = field(answer, 'status');
  if (status === 401) return { code: 'bad_credentials', token: null };
  if (status === 423) return { code: 'locked', token: null };
  const body = field(answer, 'body') || {};
  if (status !== 200 || typeof body.token !== 'string' || body.token === '') return { code: 'network', token: null };
  const token = body.token;
  // The account's key_version travels with the login answer; a keyless account answers 0 here.
  const keyVersion = body.key_version;
  if (!Number.isInteger(keyVersion) || keyVersion < 0) return { code: 'keys_refused', token };
  const extra = {
    role: body.role === 'admin' ? 'admin' : 'user',
    resetAt: typeof body.reset_at === 'string' ? body.reset_at : null,
    rekeyedAt: typeof body.rekeyed_at === 'string' ? body.rekeyed_at : null,
    rekeyPending: !missing(body.prev_wrapped_dek),
  };
  // The previous key travels only while it is held; null when its text does not decode.
  if (extra.rekeyPending) extra.prevWrappedDek = decodeBase64Padded(body.prev_wrapped_dek, WRAPPED_BYTES);
  // A keyless account carries both wrapped keys as null together, and the caller bootstraps it. Any
  // other answer is an account that HAS keys, so it is refused rather than re-bootstrapped over:
  // exactly one null is an inconsistent account, and a wrapped key that is present but does not
  // decode is refused by unwrapKeys.
  if (missing(body.wrapped_dek) && missing(body.wrapped_box_privkey)) {
    return { code: null, token, keyless: true, boxPubText: body.box_pubkey, keyVersion, ...extra };
  }
  // An account that HAS keys must be at version 1 or later; only a keyless account may answer 0.
  if (keyVersion < 1) return { code: 'keys_refused', token };
  if (missing(body.wrapped_dek) || missing(body.wrapped_box_privkey)) return { code: 'keys_refused', token };
  return {
    code: null,
    token,
    keyless: false,
    wrappedDek: decodeBase64Padded(body.wrapped_dek, WRAPPED_BYTES),
    wrappedBox: decodeBase64Padded(body.wrapped_box_privkey, WRAPPED_BYTES),
    boxPubText: body.box_pubkey,
    keyVersion,
    ...extra,
  };
}

// Opens the two stored keys: the data key under the KEK, then the box private key under the data key with its
// purpose bound. Answers { dek, boxKey } or null; on null nothing opened is left unwiped.
export function unwrapKeys(kek, wrappedDek, wrappedBox) {
  let dek = null;
  try {
    dek = createCipher(kek).unwrapDek(wrappedDek);
    const boxKey = createCipher(dek).unwrapDek(wrappedBox, BOX_KEY_PURPOSE);
    return { dek, boxKey };
  } catch {
    wipeBytes(dek);
    return null;
  }
}
