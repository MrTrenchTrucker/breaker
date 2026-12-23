// The record codec for the stored website session: the bytes that session-store.js seals under its key. It holds
// no storage handle and no key; it only turns a record into bytes and back. Nothing in it throws.
import { wipeBytes } from './signin-link.js';

const FORMAT_VERSION = 1;
const DEK_BYTES = 32;
const KEY_VERSION_MAX = 4294967295;

function isBytes(value, length) { return value instanceof Uint8Array && value.length === length; }

function writeU16(bytes, at, value) { bytes[at] = Math.floor(value / 256) % 256; bytes[at + 1] = value % 256; }
function readU16(bytes, at) { return (bytes[at] << 8) | bytes[at + 1]; }

// The serialized record: one version byte, then the token and each text field as a length prefix and bytes, then
// the data key as its 32 bytes. The token and the data key are carried as bytes; the rest are carried as text.
// A malformed record answers null; nothing throws.
function serialize(record) {
  if (record === null || typeof record !== 'object') return null;
  const token = typeof record.token === 'string' ? new TextEncoder().encode(record.token) : null;
  const dek = isBytes(record.dek, DEK_BYTES) ? record.dek : null;
  const keyVersion = Number.isInteger(record.keyVersion) && record.keyVersion >= 1 && record.keyVersion <= KEY_VERSION_MAX
    ? new TextEncoder().encode(String(record.keyVersion)) : null;
  const role = typeof record.role === 'string' ? new TextEncoder().encode(record.role) : null;
  const username = typeof record.username === 'string' ? new TextEncoder().encode(record.username) : null;
  const resetAt = typeof record.resetAt === 'string' ? new TextEncoder().encode(record.resetAt) : null;
  const rekeyedAt = typeof record.rekeyedAt === 'string' ? new TextEncoder().encode(record.rekeyedAt) : null;
  if (token === null || token.length === 0 || token.length > 65535) return null;
  if (dek === null || keyVersion === null || role === null || username === null) return null;
  if (role.length > 65535 || username.length > 65535) return null;
  if (resetAt !== null && resetAt.length > 65535) return null;
  if (rekeyedAt !== null && rekeyedAt.length > 65535) return null;
  const pieces = [new Uint8Array([FORMAT_VERSION])];
  const pushText = (bytes) => {
    const head = new Uint8Array(2 + bytes.length);
    writeU16(head, 0, bytes.length);
    head.set(bytes, 2);
    pieces.push(head);
    return head;
  };
  const tokenHead = pushText(token);
  const dekPiece = new Uint8Array(dek);
  pieces.push(dekPiece);
  pushText(keyVersion);
  pushText(role);
  pushText(username);
  const pushFlagged = (bytes) => {
    if (bytes === null) { pieces.push(new Uint8Array([0])); return; }
    const piece = new Uint8Array(3 + bytes.length);
    piece[0] = 1;
    writeU16(piece, 1, bytes.length);
    piece.set(bytes, 3);
    pieces.push(piece);
  };
  pushFlagged(resetAt);
  pushFlagged(rekeyedAt);
  let total = 0;
  for (const piece of pieces) total += piece.length;
  const out = new Uint8Array(total);
  let at = 0;
  for (const piece of pieces) { out.set(piece, at); at += piece.length; }
  wipeBytes(dekPiece);
  wipeBytes(tokenHead);
  wipeBytes(token);
  return out;
}

// Reads the serialized record back, field by field. Any truncation, a wrong version or a trailing byte answers
// null; the data key comes back as its own Uint8Array.
function parse(bytes) {
  if (!(bytes instanceof Uint8Array) || bytes.length < 1 + 2 + DEK_BYTES) return null;
  if (bytes[0] !== FORMAT_VERSION) return null;
  let at = 1;
  const readText = () => {
    if (at + 2 > bytes.length) return undefined;
    const length = readU16(bytes, at);
    at += 2;
    if (at + length > bytes.length) return undefined;
    const text = new TextDecoder().decode(bytes.subarray(at, at + length));
    at += length;
    return text;
  };
  const tokenLength = readU16(bytes, at);
  at += 2;
  if (tokenLength === 0 || at + tokenLength > bytes.length) return null;
  const token = new TextDecoder().decode(bytes.subarray(at, at + tokenLength));
  at += tokenLength;
  const dek = new Uint8Array(bytes.subarray(at, at + DEK_BYTES));
  at += DEK_BYTES;
  const keyVersionText = readText();
  const role = readText();
  const username = readText();
  const resetFlag = at < bytes.length ? bytes[at] : undefined;
  at += 1;
  const resetAt = resetFlag === 1 ? readText() : null;
  const rekeyFlag = at < bytes.length ? bytes[at] : undefined;
  at += 1;
  const rekeyedAt = rekeyFlag === 1 ? readText() : null;
  if (keyVersionText === undefined || role === undefined || username === undefined
    || resetAt === undefined || rekeyedAt === undefined) return null;
  if (at !== bytes.length) return null;
  if (!/^[0-9]{1,10}$/.test(keyVersionText)) return null;
  const keyVersion = Number(keyVersionText);
  if (!Number.isInteger(keyVersion) || keyVersion < 1 || keyVersion > KEY_VERSION_MAX) return null;
  return { token, dek, keyVersion, role, username, resetAt, rekeyedAt };
}

export { isBytes, parse, serialize };
