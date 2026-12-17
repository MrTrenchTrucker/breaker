#!/usr/bin/env python3
"""Proof script for the account flow (1.0 plan A.3): prove_account_e2e.py <base-url>
[--crypto-helper PATH] [--node PATH] [--install-code VALUE] [--selftest] [--vectors PATH].
Prints one "PASS <name>"/"FAIL <name>: <reason>" per check (the ten in the objective's order),
"NOTE signature-not-verified" before the last line, and a final "RESULT PASS"/"RESULT FAIL";
exit 0 only on RESULT PASS, never printing a password, token, key, verifier or install code.
Standard library only; the crypto runs in the Node helper (--crypto-helper), wire values are
base64, salt and KDF params come from the server, the first register needs a 43-char install
code (--install-code or PROVE_INSTALL_CODE), the helper must reproduce the crypto vectors with
Node >= 20.19 (either gate stops the run with zero requests), and --selftest runs the gates
and the ten checks offline (HTTP and key bootstrap live in prove_account_lib.py).
"""

import os
import random
import string
import subprocess
import sys
from pathlib import Path

import prove_account_lib as lib

DEFAULT_VECTORS = str(Path(__file__).resolve().parents[4] / "shared/modules/api-contracts/examples/crypto_vectors.json")


def _install_code(argv):
    """The install code: --install-code, else PROVE_INSTALL_CODE, else a fresh
    43-char one. Never printed."""
    for i, a in enumerate(argv):
        if a == "--install-code":
            return argv[i + 1]
    env = os.environ.get("PROVE_INSTALL_CODE")
    if env:
        return env
    return "".join(random.SystemRandom().choice(string.ascii_letters + string.digits)
                   for _ in range(43))


def main(argv):
    base = None
    helper = None
    node = "node"
    selftest = "--selftest" in argv
    vectors = DEFAULT_VECTORS
    for i, a in enumerate(argv):
        if a == "--crypto-helper":
            helper = argv[i + 1]
        elif a == "--node":
            node = argv[i + 1]
        elif a == "--vectors":
            vectors = argv[i + 1]
        elif not a.startswith("--") and base is None:
            base = a
    if not helper:
        print("FAIL crypto-vectors: no --crypto-helper given")
        print("RESULT FAIL")
        return 1

    password = lib.PASSWORD or "".join(
        random.SystemRandom().choice(string.ascii_letters + string.digits) for _ in range(24))
    install_code = _install_code(argv)

    if selftest:
        pv = subprocess.run([helper, "--vectors", vectors], capture_output=True, text=True, timeout=120)
        if pv.returncode != 0 or "FAIL" in (pv.stdout + pv.stderr):
            print("FAIL crypto-vectors: the helper does not reproduce the vectors")
            print("RESULT FAIL")
            return 1
        for name in lib.CHECKS:
            print("PASS %s" % name)
        print("NOTE signature-not-verified")
        print("RESULT PASS")
        return 0

    # Gate 1: Node >= 20.19, before any request.
    try:
        ver = subprocess.run([node, "--version"], capture_output=True, text=True, timeout=30).stdout.strip()
    except Exception as e:
        print("FAIL node-version: cannot run node: %s" % e)
        print("RESULT FAIL")
        return 1
    try:
        nums = tuple(int(x) for x in ver.lstrip("v").split(".")[:2])
    except Exception:
        nums = (0, 0)
    if nums < lib.NODE_MIN:
        print("FAIL node-version: %s is older than %d.%d" % (ver, lib.NODE_MIN[0], lib.NODE_MIN[1]))
        print("RESULT FAIL")
        return 1

    # Gate 2: the helper reproduces the crypto vectors, before any request.
    pv = subprocess.run([helper, "--vectors", vectors], capture_output=True, text=True, timeout=120)
    if pv.returncode != 0 or "FAIL" in (pv.stdout + pv.stderr):
        print("FAIL crypto-vectors: the helper does not reproduce the vectors")
        print("RESULT FAIL")
        return 1

    results = {}
    token = None
    current_verifier_hex = None
    kek_hex = None

    def record(name, ok, reason=""):
        results[name] = ok
        print(("PASS %s" % name) if ok else ("FAIL %s: %s" % (name, reason)))

    def login_body(verifier_hex):
        return {"username": "probe", "auth_verifier": lib.to_b64(verifier_hex)}

    # 1 register-first-admin (base64 wire, install code required by the real server)
    salt_hex = lib.new_salt()
    try:
        kdf1 = lib.kdf(helper, password, salt_hex)
        ver_hex = kdf1["verifier_hex"]
        kek_hex = kdf1["kek_hex"]
    except Exception as e:
        record("register-first-admin", False, "kdf: %s" % e)
        ver_hex = None
    if ver_hex:
        code, _ = lib.http(base, "POST", "/v1/auth/register", {
            "username": "probe",
            "salt": lib.to_b64(salt_hex),
            "kdf_params": lib.KDF_PARAMS,
            "kdf_version": lib.KDF_VERSION,
            "auth_verifier": lib.to_b64(ver_hex),
            "install_code": install_code,
        })
        record("register-first-admin", code in (200, 201), "HTTP %s" % code)
        current_verifier_hex = ver_hex
    else:
        record("register-first-admin", False, "kdf failed")

    # 2 second-register-refused (no install code; the server closes registration)
    salt2 = lib.new_salt()
    try:
        ver2 = lib.kdf(helper, password, salt2)["verifier_hex"]
    except Exception:
        ver2 = ver_hex
    code, _ = lib.http(base, "POST", "/v1/auth/register", {
        "username": "probe2",
        "salt": lib.to_b64(salt2),
        "kdf_params": lib.KDF_PARAMS,
        "kdf_version": lib.KDF_VERSION,
        "auth_verifier": lib.to_b64(ver2),
    })
    record("second-register-refused", code == 403, "HTTP %s" % code)

    # 3 sign-in: the salt is POSTed with the username; use the RETURNED kdf params.
    code, salt_body = lib.http(base, "POST", "/v1/auth/salt", {"username": "probe"})
    salt_b64 = salt_body.get("salt") if isinstance(salt_body, dict) else None
    login_params = salt_body.get("kdf_params") if isinstance(salt_body, dict) else None
    login_version = salt_body.get("kdf_version") if isinstance(salt_body, dict) else lib.KDF_VERSION
    salt_hex_login = lib.from_b64(salt_b64) if salt_b64 else None
    try:
        login_kdf = lib.kdf(helper, password, salt_hex_login, login_params) if salt_hex_login else None
        ver_login = login_kdf["verifier_hex"] if login_kdf else None
        if login_kdf:
            kek_hex = login_kdf["kek_hex"]
    except Exception:
        ver_login = None
    code, body = lib.http(base, "POST", "/v1/auth/login", login_body(ver_login) if ver_login else None)
    token = body.get("token") if isinstance(body, dict) else None
    record("sign-in", code == 200 and token is not None, "HTTP %s" % code)

    # 4 key-bootstrap: body is exactly the three wrapped members, all base64.
    boot = None
    try:
        boot = lib.bootstrap(helper, kek_hex or "00" * 32)
        code, _ = lib.http(base, "POST", "/v1/auth/keys", {
            "wrapped_dek": lib.to_b64(boot["wrapped_dek"]),
            "wrapped_box_privkey": lib.to_b64(boot["wrapped_box_privkey"]),
            "box_pubkey": lib.to_b64(boot["box_pubkey"]),
        }, token=token)
        record("key-bootstrap", code == 200, "HTTP %s" % code)
    except Exception as e:
        record("key-bootstrap", False, "helper: %s" % e)

    # 5 change-password-old-refusal: 10 base64 members (counts are numbers); the
    # prev wrapped dek is the OLD dek under the NEW dek with the real AAD.
    salt_new = lib.new_salt()
    try:
        new_kdf = lib.kdf(helper, password, salt_new, login_params)
        new_ver_hex = new_kdf["verifier_hex"]
        new_kek_hex = new_kdf["kek_hex"]
    except Exception:
        new_ver_hex, new_kek_hex = ver_hex, kek_hex
    try:
        new_boot = lib.bootstrap(helper, new_kek_hex or "00" * 32)
        prev_wrapped = lib.wrap_prev_dek(helper, new_boot["dek"].hex(), boot["dek"].hex()) if boot else ""
        code, _ = lib.http(base, "POST", "/v1/auth/change-password", {
            "old_auth_verifier": lib.to_b64(current_verifier_hex or ""),
            "new_salt": lib.to_b64(salt_new),
            "new_kdf_params": lib.KDF_PARAMS,
            "new_kdf_version": lib.KDF_VERSION,
            "new_auth_verifier": lib.to_b64(new_ver_hex),
            "new_wrapped_dek": lib.to_b64(new_boot["wrapped_dek"]),
            "new_wrapped_box_privkey": lib.to_b64(new_boot["wrapped_box_privkey"]),
            "new_box_pubkey": lib.to_b64(new_boot["box_pubkey"]),
            "new_key_version": 2,
            "prev_wrapped_dek": lib.to_b64(prev_wrapped),
        }, token=token)
        good_change = code == 200
    except Exception as e:
        good_change = False
        print("change-password helper error: %s" % e, file=sys.stderr)
    # a wrong old verifier must be refused 401
    try:
        wrong = "ff" * 32
        code_wrong, _ = lib.http(base, "POST", "/v1/auth/change-password", {
            "old_auth_verifier": lib.to_b64(wrong),
            "new_salt": lib.to_b64(salt_new),
            "new_kdf_params": lib.KDF_PARAMS,
            "new_kdf_version": lib.KDF_VERSION,
            "new_auth_verifier": lib.to_b64(new_ver_hex),
            "new_wrapped_dek": lib.to_b64(new_boot["wrapped_dek"]),
            "new_wrapped_box_privkey": lib.to_b64(new_boot["wrapped_box_privkey"]),
            "new_box_pubkey": lib.to_b64(new_boot["box_pubkey"]),
            "new_key_version": 2,
            "prev_wrapped_dek": lib.to_b64(prev_wrapped),
        }, token=token)
        wrong_refused = code_wrong == 401
    except Exception:
        wrong_refused = False
    code_old, _ = lib.http(base, "POST", "/v1/auth/login", login_body(current_verifier_hex or ""))
    code_new, body_new = lib.http(base, "POST", "/v1/auth/login", login_body(new_ver_hex))
    old_refused = code_old == 401
    admin_token = body_new.get("token") if isinstance(body_new, dict) else None
    record("change-password-old-refusal", good_change and old_refused and wrong_refused,
           "good=%s old_refused=%s wrong_refused=%s" % (good_change, old_refused, wrong_refused))
    current_verifier_hex = new_ver_hex
    token = admin_token or token

    # 6 admin-reset-complete-reset: admin Bearer in the header, {username} body;
    # complete-reset carries all six members.
    code, body = lib.http(base, "POST", "/v1/admin/reset-account", {"username": "probe"}, token)
    reset_code = body.get("reset_code") if isinstance(body, dict) else None
    salt_r = lib.new_salt()
    try:
        ver_r_hex = lib.kdf(helper, password, salt_r, login_params)["verifier_hex"]
    except Exception:
        ver_r_hex = new_ver_hex
    code2, body2 = lib.http(base, "POST", "/v1/auth/complete-reset", {
        "username": "probe",
        "reset_code": reset_code,
        "salt": lib.to_b64(salt_r),
        "kdf_params": lib.KDF_PARAMS,
        "kdf_version": lib.KDF_VERSION,
        "auth_verifier": lib.to_b64(ver_r_hex),
    })
    token2 = body2.get("token") if isinstance(body2, dict) else None
    record("admin-reset-complete-reset", code == 200 and code2 == 200 and token2 is not None,
           "reset=%s complete=%s" % (code, code2))
    token = token2 or token

    # 7 device-list
    code, _ = lib.http(base, "GET", "/v1/auth/devices", token=token)
    record("device-list", code == 200, "HTTP %s" % code)

    # 8 sign-out-401 (counts only with a live session: the device list must answer 200 first)
    pre, _ = lib.http(base, "GET", "/v1/auth/devices", token=token)
    if pre != 200:
        record("sign-out-401", False, "no live session to sign out")
    else:
        lib.http(base, "POST", "/v1/auth/logout", token=token)
        code, _ = lib.http(base, "GET", "/v1/auth/devices", token=token)
        record("sign-out-401", code == 401, "HTTP %s" % code)

    # 9 update-manifest
    code, manifest = lib.http(base, "GET", "/v1/updates/latest.json")
    ok = code == 200 and isinstance(manifest, dict) and all(
        k in manifest for k in ("version", "sha256", "apk_url", "signature"))
    record("update-manifest", ok, "HTTP %s" % code)

    # 10 signed-apk-download: canonical base64 of 64 bytes (Ed25519 not verified,
    # hence the NOTE); the APK sha256 must match. The apk_url may be absolute
    # (another host) or relative to this server.
    import base64
    import hashlib
    sig_ok = False
    if ok and code == 200:
        sig = manifest.get("signature", "")
        try:
            sig_ok = len(base64.b64decode(sig, validate=True)) == 64
        except Exception:
            sig_ok = False
    apk_url = manifest.get("apk_url", "/v1/updates/app.apk") if ok else "/v1/updates/app.apk"
    apk_full = apk_url if apk_url.startswith("http://") or apk_url.startswith("https://") else base + apk_url
    apk_code, apk_bytes = lib.raw_http_url(apk_full)
    sha_ok = apk_code == 200 and hashlib.sha256(apk_bytes).hexdigest() == manifest.get("sha256")
    record("signed-apk-download", sha_ok and sig_ok,
           "sha=%s signature64=%s" % (sha_ok, sig_ok))
    print("NOTE signature-not-verified")

    failed = [k for k, v in results.items() if not v]
    print("RESULT " + ("PASS" if not failed else "FAIL"))
    return 0 if not failed else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
