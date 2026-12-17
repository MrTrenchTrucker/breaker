#!/usr/bin/env node
/*
 * prove_account_crypto.mjs -- the crypto half of the account-flow proof.
 *
 * Interface:
 *   <helper> --vectors <path>        self-check against a crypto_vectors.json; exit 0/1
 *   <helper> op kdf        (JSON on stdin) -> {argon2id_hex,kek_hex,verifier_hex}
 *   <helper> op wrap       (JSON on stdin) -> {wrapped_hex}
 *   <helper> op x25519_pub (JSON on stdin) -> {public_hex}
 *   <helper> op open       (JSON on stdin) -> {plain_hex}
 *   (the crypto test also calls `node <this file>` with the same JSON on stdin,
 *    the op name then sitting in the JSON's "op" field)
 *
 * Resolution: the checked-out tree has no populated js/vendor/, so the helper
 * assembles a temp tree exactly the way tools/assemble_weblibs_test_tree.py
 * does -- copy web/js, copy each noble sub-module into js/vendor/<lib>/ with
 * metadata skipped, apply the four noble-curves import rewrites -- and import
 * the repo's own web modules (signin-kdf.js, aesgcm.js) plus the vendored
 * noble libs from there. No crypto is copied; the algorithms come from the
 * repo's files. Node >= 20.19 is required by the ruling; the Python script
 * gates that and stops before any request when it is not met.
 */

import { mkdtempSync, cpSync, readFileSync, writeFileSync, rmSync, existsSync, mkdirSync, readdirSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));

function findRoot() {
  let d = HERE;
  for (;;) {
    if (existsSync(join(d, 'shared/modules/web-libs/noble-curves/ed25519.js'))) return d;
    const up = dirname(d);
    if (up === d) throw new Error('repo root not found from ' + HERE);
    d = up;
  }
}
const ROOT = findRoot();
const WEB_FE = join(ROOT, 'server/modules/web-fe/src/main/resources/web');
const WEBLIBS = join(ROOT, 'shared/modules/web-libs');

// Same mapping table as the assemble tool: sub-module folder -> vendor/<lib>.
const COPY_MAPPING = [
  ['noble-ciphers', 'noble-ciphers'],
  ['noble-hashes', 'noble-hashes'],
  ['noble-curves', 'noble-curves'],
];
const METADATA = new Set(['AGENTS.md', 'README.md', 'VERSION', 'build.gradle.kts']);
// The four noble-curves import rewrites, byte-exact, as in the assemble tool.
const REWRITES = [
  ['utils.js',
    "import { abytes as abytes_, anumber as anumber_, bytesToHex as bytesToHex_, concatBytes as concatBytes_, hexToBytes as hexToBytes_, isBytes as isBytes_, randomBytes as randomBytes_, } from '@noble/hashes/utils.js';",
    "import { abytes as abytes_, anumber as anumber_, bytesToHex as bytesToHex_, concatBytes as concatBytes_, hexToBytes as hexToBytes_, isBytes as isBytes_, randomBytes as randomBytes_, } from '../noble-hashes/utils.js';"],
  ['ed25519.js',
    "import { sha512 } from '@noble/hashes/sha2.js';",
    "import { sha512 } from '../noble-hashes/sha2.js';"],
  ['ed25519.js',
    "import { abytes, concatBytes, hexToBytes } from '@noble/hashes/utils.js';",
    "import { abytes, concatBytes, hexToBytes } from '../noble-hashes/utils.js';"],
  ['abstract/frost.js',
    "import { utf8ToBytes } from '@noble/hashes/utils.js';",
    "import { utf8ToBytes } from '../../noble-hashes/utils.js';"],
];

function applyRewrites(text, before, after) {
  const count = text.split(before).length - 1;
  if (count !== 1) throw new Error('rewrite line found ' + count + ' times, expected 1');
  return text.replace(before, after);
}

function walkFiles(src) {
  const out = [];
  for (const entry of readdirSync(src, { withFileTypes: true })) {
    const full = join(src, entry.name);
    if (entry.isDirectory()) out.push(...walkFiles(full));
    else if (!METADATA.has(entry.name)) out.push(full);
  }
  return out;
}

function assemble() {
  const tmp = mkdtempSync(join(tmpdir(), 'prove-crypto-'));
  const webJs = join(tmp, 'main/resources/web/js');
  cpSync(join(WEB_FE, 'js'), webJs, { recursive: true });
  for (const [sub, vendor] of COPY_MAPPING) {
    const vendorDst = join(webJs, 'vendor', vendor);
    mkdirSync(vendorDst, { recursive: true });
    const named = sub === 'noble-curves' ? new Set(REWRITES.map(([p]) => p)) : new Set();
    for (const full of walkFiles(join(WEBLIBS, sub))) {
      const rel = full.slice(join(WEBLIBS, sub).length + 1).split(/[\\/]/).join('/');
      const dst = join(vendorDst, ...rel.split('/'));
      mkdirSync(dirname(dst), { recursive: true });
      if (named.has(rel)) {
        let text = readFileSync(full, 'utf8');
        for (const [rp, before, after] of REWRITES) if (rp === rel) text = applyRewrites(text, before, after);
        writeFileSync(dst, text);
      } else {
        cpSync(full, dst);
      }
    }
  }
  return { tmp, webJs };
}

async function loadModules(webJs) {
  const kdf = await import(join(webJs, 'signin-kdf.js'));
  const aes = await import(join(webJs, 'aesgcm.js'));
  const curves = await import(join(webJs, 'vendor/noble-curves/ed25519.js'));
  const hashesUtils = await import(join(webJs, 'vendor/noble-hashes/utils.js'));
  const argon2 = await import(join(webJs, 'vendor/noble-hashes/argon2.js'));
  const sealed = await import(join(webJs, 'unseal.js'));
  return {
    stretch: kdf.stretch,
    createCipher: aes.createCipher,
    x25519: curves.x25519,
    hexToBytes: hashesUtils.hexToBytes,
    bytesToHex: hashesUtils.bytesToHex,
    argon2idAsync: argon2.argon2idAsync,
    unseal: sealed.unseal,
  };
}

async function kdf(mod, input) {
  // NFC before UTF-8, as signin-link.js:109-112 and Android KdfImpl.kt:65-66 do.
  const pw = new TextEncoder().encode(input.password_utf8.normalize('NFC'));
  const salt = mod.hexToBytes(input.salt_hex);
  const params = {
    memoryKib: input.memory_kib,
    iterations: input.iterations,
    parallelism: input.parallelism,
    outputLength: input.output_length,
  };
  // The Argon2id tag, then the two HKDF subkeys from the repo's signin-kdf.
  const tag = await mod.argon2idAsync(pw, salt, {
    t: params.iterations, m: params.memoryKib, p: params.parallelism,
    dkLen: params.outputLength, maxmem: params.memoryKib * 1024,
  });
  const { kek, verifier } = await mod.stretch(pw, salt, params);
  return { argon2id_hex: mod.bytesToHex(tag), kek_hex: mod.bytesToHex(kek), verifier_hex: mod.bytesToHex(verifier) };
}

async function wrap(mod, input) {
  // Vectors name the key wrapper_key_hex; the crypto test feeds key_hex.
  const key = mod.hexToBytes(input.key_hex || input.wrapper_key_hex);
  const nonce = mod.hexToBytes(input.nonce_hex);
  const aad = mod.hexToBytes(input.aad_hex || '');
  const plain = mod.hexToBytes(input.plain_hex);
  // Pin the nonce through aesgcm's injected-random hook so the 60-byte blob is
  // nonce(12) + ciphertext + tag with exactly the caller's nonce.
  const cipher = mod.createCipher(key, { random: () => nonce });
  const wrapped = cipher.wrapDek(plain, aad);
  return { wrapped_hex: mod.bytesToHex(wrapped) };
}

async function x25519Pub(mod, input) {
  const priv = mod.hexToBytes(input.private_hex);
  const pub = mod.x25519.getPublicKey(priv);
  return { public_hex: mod.bytesToHex(pub) };
}

// The sealed-box opener from the repo's unseal.js. A bad input type, a bad hex string, a wrong length and every
// refusal the opener makes (it answers null) all become the same error: exit 1, nothing on stdout.
async function open(mod, input) {
  if (typeof input.box_hex !== 'string' || typeof input.private_hex !== 'string') throw new Error('open refused');
  let box;
  let priv;
  try {
    box = mod.hexToBytes(input.box_hex);
    priv = mod.hexToBytes(input.private_hex);
  } catch {
    throw new Error('open refused');
  }
  const plain = mod.unseal(box, priv);
  if (plain === null) throw new Error('open refused');
  return { plain_hex: mod.bytesToHex(plain) };
}

const OPS = { kdf, wrap, x25519_pub: x25519Pub, open };

async function readStdin() {
  return await new Promise((res) => {
    let data = '';
    process.stdin.setEncoding('utf8');
    process.stdin.on('data', (c) => (data += c));
    process.stdin.on('end', () => res(data));
  });
}

async function vectorsSelfCheck(mod, vectorsPath) {
  const v = JSON.parse(readFileSync(vectorsPath, 'utf8'));
  let ok = true;
  const lines = [];
  for (const vec of v.kdf || []) {
    try {
      const got = await kdf(mod, vec);
      if (got.argon2id_hex !== vec.argon2id_hex || got.kek_hex !== vec.kek_hex || got.verifier_hex !== vec.verifier_hex) {
        ok = false; lines.push('FAIL kdf: ' + vec.name);
      }
    } catch (e) { ok = false; lines.push('FAIL kdf: ' + vec.name + ' (' + e.message + ')'); }
  }
  if (ok) lines.push('PASS kdf'); else ok = false;
  let wrapOk = true;
  for (const vec of v.wrap || []) {
    try {
      const got = await wrap(mod, vec);
      if (got.wrapped_hex !== vec.wrapped_hex) { wrapOk = false; lines.push('FAIL wrap: ' + vec.name); }
    } catch (e) { wrapOk = false; lines.push('FAIL wrap: ' + vec.name + ' (' + e.message + ')'); }
  }
  if (wrapOk) lines.push('PASS wrap'); else ok = false;
  let xOk = true;
  for (const vec of v.x25519 || []) {
    try {
      const got = await x25519Pub(mod, vec);
      if (got.public_hex !== vec.public_hex) { xOk = false; lines.push('FAIL x25519: ' + vec.name); }
    } catch (e) { xOk = false; lines.push('FAIL x25519: ' + vec.name + ' (' + e.message + ')'); }
  }
  if (xOk) lines.push('PASS x25519'); else ok = false;
  for (const line of lines) console.log(line);
  if (!ok) { console.log('FAIL crypto-vectors'); process.exitCode = 1; }
}

async function main() {
  const argv = process.argv.slice(2);
  const vectorsIdx = argv.indexOf('--vectors');
  const { tmp, webJs } = assemble();
  try {
    const mod = await loadModules(webJs);
    if (vectorsIdx !== -1) {
      await vectorsSelfCheck(mod, argv[vectorsIdx + 1]);
      return;
    }
    const raw = await readStdin();
    let input = {};
    try { input = raw ? JSON.parse(raw) : {}; } catch (e) { input = {}; }
    const opName = (argv[0] === 'op' && argv[1]) ? argv[1] : input.op;
    if (!opName) { console.error('no op'); process.exitCode = 2; return; }
    const fn = OPS[opName];
    if (!fn) { console.error('unknown op: ' + opName); process.exitCode = 2; return; }
    const out = await fn(mod, input);
    process.stdout.write(JSON.stringify(out) + '\n');
  } catch (e) {
    console.error('error: ' + e.message);
    process.exitCode = 1;
  } finally {
    rmSync(tmp, { recursive: true, force: true });
  }
}

main();
