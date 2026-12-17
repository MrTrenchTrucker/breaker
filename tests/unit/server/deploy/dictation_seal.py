"""Test-only sealed box: the libsodium crypto_box_seal layout in pure Python.

seal(recipient_public, plain, eph_private=None) returns epk(32) | tag(16) | ciphertext.
The real opener undoes this layout (server/modules/web-fe/src/main/resources/web/js/unseal.js):
  shared = X25519(eph_private, recipient_public)
  key    = HSalsa20(shared, 16 zero bytes)                 (unseal.js:58)
  nonce  = blake2b(epk || recipient_public, digest 24)     (unseal.js:60)
  XSalsa20-Poly1305 with that key and nonce; the first 32 keystream bytes key the Poly1305 MAC.
This module is an independent oracle for the rows of shared/modules/api-contracts/examples/
sealed_copy_vector.json. Standard library only (hashlib, os, struct).
"""

import hashlib
import os
import struct

_P = (1 << 255) - 19
_A24 = 121665
_M32 = 0xFFFFFFFF
_SIGMA = struct.unpack("<4I", b"expand 32-byte k")
_BASE = (9).to_bytes(32, "little")


def _x25519(scalar, u_bytes):
    """RFC 7748 Montgomery ladder over GF(2^255 - 19); returns 32 bytes."""
    k = bytearray(scalar)
    k[0] &= 248
    k[31] &= 127
    k[31] |= 64
    k = int.from_bytes(bytes(k), "little")
    x1 = int.from_bytes(u_bytes, "little") & ((1 << 255) - 1)
    x2, z2, x3, z3 = 1, 0, x1, 1
    swap = 0
    for t in range(254, -1, -1):
        kt = (k >> t) & 1
        swap ^= kt
        if swap:
            x2, x3 = x3, x2
            z2, z3 = z3, z2
        swap = kt
        a = (x2 + z2) % _P
        aa = a * a % _P
        b = (x2 - z2) % _P
        bb = b * b % _P
        e = (aa - bb) % _P
        c = (x3 + z3) % _P
        d = (x3 - z3) % _P
        da = d * a % _P
        cb = c * b % _P
        x3 = (da + cb) % _P
        x3 = x3 * x3 % _P
        z3 = (da - cb) % _P
        z3 = x1 * z3 * z3 % _P
        x2 = aa * bb % _P
        z2 = e * (aa + _A24 * e) % _P
    if swap:
        x2, x3 = x3, x2
        z2, z3 = z3, z2
    return (x2 * pow(z2, _P - 2, _P) % _P).to_bytes(32, "little")


def _rotl(v, c):
    return ((v << c) | (v >> (32 - c))) & _M32


def _rounds(x):
    """Salsa20 core: 20 rounds on sixteen little-endian words; no feed-forward."""
    x = list(x)
    for _ in range(10):
        for a, b, c, d in ((0, 4, 8, 12), (5, 9, 13, 1), (10, 14, 2, 6), (15, 3, 7, 11),
                           (0, 1, 2, 3), (5, 6, 7, 4), (10, 11, 8, 9), (15, 12, 13, 14)):
            x[b] ^= _rotl((x[a] + x[d]) & _M32, 7)
            x[c] ^= _rotl((x[b] + x[a]) & _M32, 9)
            x[d] ^= _rotl((x[c] + x[b]) & _M32, 13)
            x[a] ^= _rotl((x[d] + x[c]) & _M32, 18)
    return x


def _hsalsa(key, nonce16):
    """HSalsa20: 32-byte key from a 32-byte key and a 16-byte input."""
    k = struct.unpack("<8I", key)
    n = struct.unpack("<4I", nonce16)
    x = _rounds([_SIGMA[0], k[0], k[1], k[2], k[3], _SIGMA[1], n[0], n[1], n[2], n[3],
                 _SIGMA[2], k[4], k[5], k[6], k[7], _SIGMA[3]])
    return struct.pack("<8I", x[0], x[5], x[10], x[15], x[6], x[7], x[8], x[9])


def _salsa_stream(key, nonce8, length):
    """Salsa20 keystream of the given length: 64-byte blocks, counter from zero."""
    k = struct.unpack("<8I", key)
    n = struct.unpack("<2I", nonce8)
    out = bytearray()
    counter = 0
    while len(out) < length:
        st = [_SIGMA[0], k[0], k[1], k[2], k[3], _SIGMA[1], n[0], n[1],
              counter & _M32, counter >> 32, _SIGMA[2], k[4], k[5], k[6], k[7], _SIGMA[3]]
        x = _rounds(st)
        out += struct.pack("<16I", *[(x[i] + st[i]) & _M32 for i in range(16)])
        counter += 1
    return bytes(out[:length])


def _poly1305(key, msg):
    """Poly1305 one-time MAC of msg under a 32-byte key; returns 16 bytes."""
    r = int.from_bytes(key[:16], "little") & 0x0FFFFFFC0FFFFFFC0FFFFFFC0FFFFFFF
    s = int.from_bytes(key[16:32], "little")
    acc = 0
    for i in range(0, len(msg), 16):
        block = msg[i:i + 16] + b"\x01"
        acc = (acc + int.from_bytes(block, "little")) * r % ((1 << 130) - 5)
    return ((acc + s) & ((1 << 128) - 1)).to_bytes(16, "little")


def public_key(private):
    """X25519 public key of a 32-byte private key."""
    return _x25519(private, _BASE)


def seal(recipient_public, plain, eph_private=None):
    """Seal plain for recipient_public; returns epk(32) | tag(16) | ciphertext."""
    if len(recipient_public) != 32:
        raise ValueError("recipient public key must be 32 bytes")
    eph = os.urandom(32) if eph_private is None else bytes(eph_private)
    if len(eph) != 32:
        raise ValueError("ephemeral private key must be 32 bytes")
    epk = _x25519(eph, _BASE)
    key = _hsalsa(_x25519(eph, recipient_public), bytes(16))
    nonce = hashlib.blake2b(epk + bytes(recipient_public), digest_size=24).digest()
    stream = _salsa_stream(_hsalsa(key, nonce[:16]), nonce[16:24], 32 + len(plain))
    ct = bytes(a ^ b for a, b in zip(plain, stream[32:]))
    return epk + _poly1305(stream[:32], ct) + ct
