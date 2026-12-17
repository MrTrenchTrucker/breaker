#!/usr/bin/env python3
"""Helper library for the account-flow proof script.

Standard library only. Every crypto step runs in the Node helper given by
--crypto-helper (prove_account_crypto.mjs); this module only does the HTTP,
the helper plumbing and the key bootstrap. Never prints a password, token,
key or verifier.
"""

import base64
import json
import os
import subprocess

# The ten checks, in the order of the objective.
CHECKS = [
    "register-first-admin", "second-register-refused", "sign-in", "key-bootstrap",
    "change-password-old-refusal", "admin-reset-complete-reset", "device-list",
    "sign-out-401", "update-manifest", "signed-apk-download",
]
# The password comes from the environment so a caller can plant one without it
# appearing in the command line.
PASSWORD = os.environ.get("PROVE_ACCOUNT_PASSWORD") or ""
# The ruling's Node floor.
NODE_MIN = (20, 19)
# The box-private-key wrap purpose, ASCII (KeyWrap.kt:12 / bootstrap-crypto.js).
BOX_PURPOSE = "breaker-box-privkey-v1"
# The prev-dek wrap AAD, ASCII (the real server's change-password contract).
PREV_DEK_AAD = "breaker-prev-dek-v2\n1"
# The default KDF params the server returns / the script uses.
KDF_PARAMS = {"memory_kib": 65536, "iterations": 3, "parallelism": 1}
KDF_VERSION = 1


def fail(name, reason):
    print("FAIL %s: %s" % (name, reason))
    return False


def to_b64(hex_str):
    """hex string -> standard padded base64 (what goes on the wire)."""
    return base64.b64encode(bytes.fromhex(hex_str)).decode()


def from_b64(b64_str):
    """base64 string -> hex string (what the helper wants)."""
    return base64.b64decode(b64_str).hex()


def http(base, method, path, body=None, token=None):
    import urllib.error
    import urllib.request
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(base + path, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=10) as r:
            raw = r.read()
            return r.status, (json.loads(raw) if raw else {})
    except urllib.error.HTTPError as e:
        raw = e.read()
        try:
            return e.code, (json.loads(raw) if raw else {})
        except Exception:
            return e.code, {}


def raw_http(base, path, token=None):
    import urllib.error
    import urllib.request
    req = urllib.request.Request(base + path, method="GET")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=10) as r:
            return r.status, r.read()
    except urllib.error.HTTPError as e:
        return e.code, e.read()


def raw_http_url(url):
    """Fetch an absolute URL (the manifest apk_url may point at another host)."""
    import urllib.error
    import urllib.request
    req = urllib.request.Request(url, method="GET")
    try:
        with urllib.request.urlopen(req, timeout=10) as r:
            return r.status, r.read()
    except urllib.error.HTTPError as e:
        return e.code, e.read()


def helper_json(helper, op, payload):
    p = subprocess.run([helper, "op", op], input=json.dumps(payload),
                       capture_output=True, text=True, timeout=120)
    if p.returncode != 0:
        raise RuntimeError("%s failed: %s" % (op, p.stderr.strip() or p.stdout.strip()))
    return json.loads(p.stdout)


def kdf(helper, password, salt_hex, params=None):
    p = dict(params or KDF_PARAMS)
    return helper_json(helper, "kdf", {
        "password_utf8": password, "salt_hex": salt_hex,
        "memory_kib": p["memory_kib"], "iterations": p["iterations"],
        "parallelism": p["parallelism"], "output_length": 32,
    })


def wrap(helper, key_hex, nonce_hex, aad_hex, plain_hex):
    return helper_json(helper, "wrap", {
        "key_hex": key_hex, "nonce_hex": nonce_hex,
        "aad_hex": aad_hex, "plain_hex": plain_hex,
    })["wrapped_hex"]


def x25519_pub(helper, private_hex):
    return helper_json(helper, "x25519_pub", {"private_hex": private_hex})["public_hex"]


def new_salt():
    import os as _os
    return _os.urandom(16).hex()


def bootstrap(helper, kek_hex):
    """Generate a data key + X25519 box keypair and wrap them the way the app does.

    The helper takes hex, so the AAD is the hex of the ASCII purpose string
    (the real server sends the text and the helper expects hex).
    """
    dek = os.urandom(32)
    box_priv = os.urandom(32)
    box_pub = x25519_pub(helper, box_priv.hex())
    wrapped_dek = wrap(helper, kek_hex, os.urandom(12).hex(), "", dek.hex())
    wrapped_box = wrap(helper, dek.hex(), os.urandom(12).hex(),
                      BOX_PURPOSE.encode().hex(), box_priv.hex())
    return {
        "wrapped_dek": wrapped_dek,
        "wrapped_box_privkey": wrapped_box,
        "box_pubkey": box_pub,
        "dek": dek,
        "box_priv": box_priv,
    }


def wrap_prev_dek(helper, new_dek_hex, old_dek_hex):
    """Wrap the OLD data key under the NEW one with the real prev-dek AAD (hex)."""
    return wrap(helper, new_dek_hex, os.urandom(12).hex(),
              PREV_DEK_AAD.encode().hex(), old_dek_hex)
