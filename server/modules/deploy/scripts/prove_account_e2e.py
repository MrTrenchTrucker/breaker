#!/usr/bin/env python3
"""Proof script for the account flow: prove_account_e2e.py <base-url> [--crypto-helper PATH]
[--node PATH] [--install-code VALUE] [--selftest] [--vectors PATH]. Prints one "PASS <name>"/"FAIL
<name>: <reason>" per check, "NOTE signature-not-verified", then "RESULT PASS"/"RESULT FAIL" or
"RESULT INCOMPLETE" exit 2 on a skip; exit 0 only on RESULT PASS. Stdlib only; the vectors gate runs
in both modes, the Node gate is live-only (following the selftest branch); --selftest runs the checks
against prove_account_fake.FakeAccountLogic in-process (zero sockets)."""
import os
import random
import string
import subprocess
import sys
from pathlib import Path

def _scripts_dir():
    here = Path(__file__).resolve().parent
    if (here / "prove_account_lib.py").is_file():
        return here
    for anc in [Path.cwd().resolve(), *Path.cwd().resolve().parents]:
        cand = anc / "server/modules/deploy/scripts"
        if (cand / "prove_account_lib.py").is_file():
            return cand
    return here

_SCRIPTS = _scripts_dir()
if str(_SCRIPTS) not in sys.path:
    sys.path.insert(0, str(_SCRIPTS))
import prove_account_lib as lib

DEFAULT_VECTORS = str(_SCRIPTS.parents[3] / "shared/modules/api-contracts/examples/crypto_vectors.json")

def _install_code(argv):
    for i, a in enumerate(argv):
        if a == "--install-code":
            return argv[i + 1]
    env = os.environ.get("PROVE_INSTALL_CODE")
    if env:
        return env
    return "".join(random.SystemRandom().choice(string.ascii_letters + string.digits) for _ in range(43))

def check_second_register_refused(http, raw, st):
    salt2 = lib.new_salt()
    try:
        ver2 = lib.kdf(st.helper, st.password, salt2)["verifier_hex"]
    except Exception:
        ver2 = st.current_verifier_hex
    code, _ = http("POST", "/v1/auth/register", {"username": "probe2", "salt": lib.to_b64(salt2),
        "kdf_params": lib.KDF_PARAMS, "kdf_version": lib.KDF_VERSION, "auth_verifier": lib.to_b64(ver2)})
    return (code == 403, "HTTP %s" % code)

def check_register_first_admin(http, raw, st):
    salt_hex = lib.new_salt()
    try:
        kdf1 = lib.kdf(st.helper, st.password, salt_hex)
        ver_hex = kdf1["verifier_hex"]
        st.kek_hex = kdf1["kek_hex"]
    except Exception as e:
        st.current_verifier_hex = None
        return (False, "kdf: %s" % e)
    code, _ = http("POST", "/v1/auth/register", {"username": "probe", "salt": lib.to_b64(salt_hex),
        "kdf_params": lib.KDF_PARAMS, "kdf_version": lib.KDF_VERSION,
        "auth_verifier": lib.to_b64(ver_hex), "install_code": st.install_code})
    st.current_verifier_hex = ver_hex
    return (code in (200, 201), "HTTP %s" % code)

def check_sign_in(http, raw, st):
    code, salt_body = http("POST", "/v1/auth/salt", {"username": "probe"})
    salt_b64 = salt_body.get("salt") if isinstance(salt_body, dict) else None
    st.login_params = salt_body.get("kdf_params") if isinstance(salt_body, dict) else None
    salt_hex_login = lib.from_b64(salt_b64) if salt_b64 else None
    ver_login = None
    try:
        login_kdf = lib.kdf(st.helper, st.password, salt_hex_login, st.login_params) if salt_hex_login else None
        ver_login = login_kdf["verifier_hex"] if login_kdf else None
        if login_kdf:
            st.kek_hex = login_kdf["kek_hex"]
    except Exception:
        ver_login = None
    body = {"username": "probe", "auth_verifier": lib.to_b64(ver_login)} if ver_login else None
    code, body = http("POST", "/v1/auth/login", body)
    token = body.get("token") if isinstance(body, dict) else None
    st.token = token
    return (code == 200 and token is not None, "HTTP %s" % code)

def check_key_bootstrap(http, raw, st):
    try:
        boot = lib.bootstrap(st.helper, st.kek_hex or "00" * 32)
        st.boot = boot
        code, _ = http("POST", "/v1/auth/keys", {"wrapped_dek": lib.to_b64(boot["wrapped_dek"]),
            "wrapped_box_privkey": lib.to_b64(boot["wrapped_box_privkey"]),
            "box_pubkey": lib.to_b64(boot["box_pubkey"])}, st.token)
        return (code == 200, "HTTP %s" % code)
    except Exception as e:
        return (False, "helper: %s" % e)

def check_change_password_old_refusal(http, raw, st):
    salt_new = lib.new_salt()
    try:
        new_kdf = lib.kdf(st.helper, st.password, salt_new, st.login_params)
        new_ver_hex = new_kdf["verifier_hex"]
        new_kek_hex = new_kdf["kek_hex"]
    except Exception:
        new_ver_hex, new_kek_hex = st.current_verifier_hex, st.kek_hex
    members = None
    try:
        new_boot = lib.bootstrap(st.helper, new_kek_hex or "00" * 32)
        prev_wrapped = lib.wrap_prev_dek(st.helper, new_boot["dek"].hex(),
                                         st.boot["dek"].hex()) if st.boot else ""
        members = {"new_salt": lib.to_b64(salt_new), "new_kdf_params": lib.KDF_PARAMS,
            "new_kdf_version": lib.KDF_VERSION, "new_auth_verifier": lib.to_b64(new_ver_hex),
            "new_wrapped_dek": lib.to_b64(new_boot["wrapped_dek"]),
            "new_wrapped_box_privkey": lib.to_b64(new_boot["wrapped_box_privkey"]),
            "new_box_pubkey": lib.to_b64(new_boot["box_pubkey"]), "new_key_version": 2,
            "prev_wrapped_dek": lib.to_b64(prev_wrapped)}
        code, _ = http("POST", "/v1/auth/change-password",
                       dict(members, old_auth_verifier=lib.to_b64(st.current_verifier_hex or "")), st.token)
        good_change = code == 200
    except Exception as e:
        good_change = False
        print("change-password helper error: %s" % e, file=sys.stderr)
    try:
        code_wrong, _ = http("POST", "/v1/auth/change-password",
                             dict(members, old_auth_verifier=lib.to_b64("ff" * 32)), st.token)
        wrong_refused = code_wrong == 401
    except Exception:
        wrong_refused = False
    code_old, _ = http("POST", "/v1/auth/login",
                       {"username": "probe", "auth_verifier": lib.to_b64(st.current_verifier_hex or "")})
    code_new, body_new = http("POST", "/v1/auth/login",
                              {"username": "probe", "auth_verifier": lib.to_b64(new_ver_hex)})
    old_refused = code_old == 401
    admin_token = body_new.get("token") if isinstance(body_new, dict) else None
    st.current_verifier_hex = new_ver_hex
    st.token = admin_token or st.token
    return (good_change and old_refused and wrong_refused,
            "good=%s old_refused=%s wrong_refused=%s" % (good_change, old_refused, wrong_refused))

def check_admin_reset_complete_reset(http, raw, st):
    code, body = http("POST", "/v1/admin/reset-account", {"username": "probe"}, st.token)
    reset_code = body.get("reset_code") if isinstance(body, dict) else None
    salt_r = lib.new_salt()
    try:
        ver_r_hex = lib.kdf(st.helper, st.password, salt_r, st.login_params)["verifier_hex"]
    except Exception:
        ver_r_hex = st.current_verifier_hex
    code2, body2 = http("POST", "/v1/auth/complete-reset", {"username": "probe", "reset_code": reset_code,
        "salt": lib.to_b64(salt_r), "kdf_params": lib.KDF_PARAMS, "kdf_version": lib.KDF_VERSION,
        "auth_verifier": lib.to_b64(ver_r_hex)})
    token2 = body2.get("token") if isinstance(body2, dict) else None
    st.token = token2 or st.token
    return (code == 200 and code2 == 200 and token2 is not None, "reset=%s complete=%s" % (code, code2))

def check_device_list(http, raw, st):
    code, _ = http("GET", "/v1/auth/devices", token=st.token)
    return (code == 200, "HTTP %s" % code)

def check_sign_out_401(http, raw, st):
    pre, _ = http("GET", "/v1/auth/devices", token=st.token)
    if pre != 200:
        return (False, "no live session to sign out")
    http("POST", "/v1/auth/logout", token=st.token)
    code, _ = http("GET", "/v1/auth/devices", token=st.token)
    return (code == 401, "HTTP %s" % code)

def check_update_manifest(http, raw, st):
    code, manifest = http("GET", "/v1/updates/latest.json")
    st.manifest = manifest if isinstance(manifest, dict) else {}
    st.manifest_ok = code == 200 and isinstance(manifest, dict) and all(
        k in manifest for k in ("version", "sha256", "apk_url", "signature"))
    return (st.manifest_ok, "HTTP %s" % code)

def check_signed_apk_download(http, raw, st):
    import base64
    import hashlib
    manifest, ok = st.manifest, st.manifest_ok
    sig_ok = False
    if ok:
        try:
            sig_ok = len(base64.b64decode(manifest.get("signature", ""), validate=True)) == 64
        except Exception:
            sig_ok = False
    apk_url = manifest.get("apk_url", "/v1/updates/app.apk") if ok else "/v1/updates/app.apk"
    apk_full = apk_url if apk_url.startswith("http://") or apk_url.startswith("https://") else st.base + apk_url
    apk_code, apk_bytes = raw(apk_full)
    sha_ok = apk_code == 200 and hashlib.sha256(apk_bytes).hexdigest() == manifest.get("sha256")
    return (sha_ok and sig_ok, "sha=%s signature64=%s" % (sha_ok, sig_ok))

CHECK_FUNCS = [
    ("register-first-admin", check_register_first_admin),
    ("second-register-refused", check_second_register_refused),
    ("sign-in", check_sign_in),
    ("key-bootstrap", check_key_bootstrap),
    ("change-password-old-refusal", check_change_password_old_refusal),
    ("admin-reset-complete-reset", check_admin_reset_complete_reset),
    ("device-list", check_device_list),
    ("sign-out-401", check_sign_out_401),
    ("update-manifest", check_update_manifest),
    ("signed-apk-download", check_signed_apk_download),
]

class _State:
    def __init__(self, base, helper, password, install_code):
        self.base, self.helper = base, helper
        self.password, self.install_code = password, install_code
        self.current_verifier_hex = self.kek_hex = self.token = None
        self.boot = self.login_params = None
        self.manifest, self.manifest_ok = {}, False

def run_flow(http, raw, st, selftest=False):
    results = {}
    for name, fn in CHECK_FUNCS:
        res = fn(http, raw, st)
        if res is None:
            results[name] = None
            print("SKIP %s" % name)
            continue
        ok, reason = (res, "") if isinstance(res, bool) else res
        if not isinstance(res, bool) and ok is None: ok = False  # a (None, reason) tuple fails, not skips
        results[name] = ok
        if ok:
            print("PASS %s" % name)
        else:
            print("FAIL %s" % name if selftest else "FAIL %s: %s" % (name, reason))
    print("NOTE signature-not-verified")
    failed = [k for k, v in results.items() if v is False]
    skipped = [k for k, v in results.items() if v is None]
    if failed:
        print("RESULT FAIL"); return 1
    if skipped:
        print("RESULT INCOMPLETE"); return 2
    print("RESULT PASS"); return 0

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
    # Gate 2: the helper reproduces the crypto vectors, prior to any request (both modes).
    pv = subprocess.run([helper, "--vectors", vectors], capture_output=True, text=True, timeout=120)
    if pv.returncode != 0 or "FAIL" in (pv.stdout + pv.stderr):
        print("FAIL crypto-vectors: the helper does not reproduce the vectors")
        print("RESULT FAIL")
        return 1
    if selftest:
        # In-process fake, zero sockets. PROVE_SELFTEST_BREAK is read ONLY here;
        # underscores normalize to hyphens (the fake's break names are hyphenated).
        import prove_account_fake
        logic = prove_account_fake.FakeAccountLogic()
        brk = os.environ.get("PROVE_SELFTEST_BREAK")
        logic.break_check = brk.replace("_", "-") if brk else None
        st = _State("", helper, password, install_code)
        def http(method, path, body=None, token=None):
            code, payload, _ = logic.handle_request(method, path, body, token=token)
            return code, payload
        def raw(url):
            code, payload, _ = logic.handle_request("GET", url)
            return code, payload
        return run_flow(http, raw, st, selftest=True)
    # Gate 1: Node >= 20.19, live only, following the selftest branch, prior to any request.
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
    # Live: real sockets via lib; PROVE_SELFTEST_BREAK is ignored (break_check stays None).
    st = _State(base, helper, password, install_code)
    def http(method, path, body=None, token=None):
        return lib.http(base, method, path, body, token=token)
    def raw(url):
        return lib.raw_http_url(url)
    return run_flow(http, raw, st, selftest=False)

if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
