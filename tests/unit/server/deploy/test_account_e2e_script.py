"""Tests for the account-flow proof script (prove_account_e2e.py).

Covers the ten checks, the red against empty stubs, the secrets rule, the offline
selftest, and the ruling gates: node-version (>= 20.19), the crypto-vectors mismatch
stop, and the signed-apk signature shape (canonical base64 of 64 bytes; Ed25519 is not
verified, so the script prints NOTE signature-not-verified before the last line). The fake
account server lives in account_fake.py; the strictness tests for the fake live in
test_account_e2e_fake.py so each file stays under the 300-line cap.

Each test that needs a break sets exactly one fake break. The targeted check must fail;
the breaks that cascade (register-first-admin, sign-in, device-list, update-manifest)
assert their exact extras; everywhere else the break is isolated, so a right script
passes and a wrong one fails.
"""

import base64
import json
import os
import stat
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from account_fake import FakeAccountServer, APK_BYTES, APK_SHA, SIG_64, SIG_63, SIG_NOT_B64

HERE = Path(__file__).resolve().parent
BASE = HERE.parents[3]
SCRIPT = Path(os.environ.get("PROVE_SCRIPT", str(BASE / "server/modules/deploy/scripts/prove_account_e2e.py")))

CHECK_NAMES = [
    "register-first-admin",
    "second-register-refused",
    "sign-in",
    "key-bootstrap",
    "change-password-old-refusal",
    "admin-reset-complete-reset",
    "device-list",
    "sign-out-401",
    "update-manifest",
    "signed-apk-download",
]

# A crypto helper stub that logs every stdin request line to $HELPER_LOG so a test can
# prove a secret reached the helper and stayed out of the script's stdout/stderr.
STUB_HELPER_SRC = """#!/usr/bin/env python3
import json, os, sys
raw = sys.stdin.read()
log = os.environ.get("HELPER_LOG")
if log:
    with open(log, "a") as fh:
        fh.write(raw)
        if raw and not raw.endswith(chr(10)):
            fh.write(chr(10))
cmd = sys.argv[1:]
if cmd[:1] == ["--vectors"]:
    print("PASS crypto-vectors")
    sys.exit(0)
if cmd[:1] == ["op"] and len(cmd) > 1:
    op = cmd[1]
    payload = json.loads(raw or "{}")
    salt = payload.get("salt_hex", "00")
    pw = payload.get("password_utf8", "")
    if op == "kdf":
        import hashlib
        print(json.dumps({"argon2id_hex": hashlib.sha256(b"argon" + pw.encode() + bytes.fromhex(salt)).hexdigest(),
                          "kek_hex": hashlib.sha256(b"kek" + bytes.fromhex(salt)).hexdigest(),
                          "verifier_hex": hashlib.sha256(b"verifier" + bytes.fromhex(salt)).hexdigest()}))
    elif op == "wrap":
        print(json.dumps({"wrapped_hex": "33" * 60}))
    elif op == "x25519_pub":
        print(json.dumps({"public_hex": "44" * 32}))
    else:
        print(json.dumps({}))
else:
    print("{}")
sys.exit(0)
"""

# A helper stub that answers --vectors with a mismatch (and delegates every other call
# to the normal helper), so the script must stop with FAIL crypto-vectors and make no request.
MISMATCH_HELPER_SRC = """#!/usr/bin/env python3
import os, subprocess, sys
cmd = sys.argv[1:]
if cmd[:1] == ["--vectors"]:
    print("FAIL crypto-vectors")
    sys.exit(1)
real = os.environ["HELPER_REAL"]
p = subprocess.run([real] + cmd, input=sys.stdin.read(), capture_output=True, text=True)
sys.stdout.write(p.stdout)
sys.stderr.write(p.stderr)
sys.exit(p.returncode)
"""


def _write_helper(directory, source, name):
    path = directory / name
    path.write_text(source)
    path.chmod(path.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)
    return str(path)


def _fake_node(directory, version):
    """An executable that prints a node version, standing in for the node binary."""
    path = directory / "fake-node"
    path.write_text("#!/bin/sh\necho '%s'\n" % version)
    path.chmod(path.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)
    return str(path)


def run_script(base_url, helper_path, *, node="node", password=None,
               env_extra=None, selftest=False, extra_args=None):
    cmd = [sys.executable, str(SCRIPT), base_url, "--crypto-helper", helper_path, "--node", node]
    if selftest:
        cmd = [sys.executable, str(SCRIPT), "--selftest", "--crypto-helper", helper_path, "--node", node]
    if extra_args:
        cmd.extend(extra_args)
    env = os.environ.copy()
    if password is not None:
        env["PROVE_ACCOUNT_PASSWORD"] = password
    if env_extra:
        env.update(env_extra)
    return subprocess.run(cmd, capture_output=True, text=True, timeout=120, env=env)


def parse_output(proc):
    results = {}
    result_line = None
    note_lines = []
    for raw in (proc.stdout or "").splitlines():
        line = raw.strip()
        if line.startswith("RESULT "):
            result_line = line
        elif line.startswith("PASS ") or line.startswith("FAIL "):
            head, _, reason = line.partition(":")
            name = head[5:]
            results[name] = line
        elif line.startswith("NOTE "):
            note_lines.append(line)
    return results, result_line, note_lines


class AccountE2EScriptTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.dir = Path(self.tmp.name)
        self.helper = _write_helper(self.dir, STUB_HELPER_SRC, "helper.py")
        self.mismatch_helper = _write_helper(self.dir, MISMATCH_HELPER_SRC, "helper_mismatch.py")

    def test_all_right_passes(self):
        server = FakeAccountServer()
        self.addCleanup(server.stop)
        proc = run_script(server.base, self.helper)
        self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        results, result_line, _ = parse_output(proc)
        self.assertEqual(result_line, "RESULT PASS")
        self.assertEqual(
            set(results),
            {"register-first-admin", "second-register-refused", "sign-in", "key-bootstrap",
             "change-password-old-refusal", "admin-reset-complete-reset", "device-list",
             "sign-out-401", "update-manifest", "signed-apk-download"},
        )

    def test_each_check_fails_when_server_breaks_it(self):
        for name in CHECK_NAMES:
            with self.subTest(check=name):
                server = FakeAccountServer()
                self.addCleanup(server.stop)
                server.break_check = name
                proc = run_script(server.base, self.helper)
                self.assertNotEqual(proc.returncode, 0, proc.stdout + proc.stderr)
                results, result_line, _ = parse_output(proc)
                self.assertEqual(result_line, "RESULT FAIL")
                failing = sorted(k for k, v in results.items() if v.startswith("FAIL"))
                # Cascades: register-first-admin leaves no account for
                # change-password-old-refusal; a broken sign-in leaves no token,
                # so the token-dependent checks and sign-out-401 cascade; a
                # device-list break leaves the list answering 401, so sign-out-401
                # cascades too; update-manifest leaves no manifest for signed-apk-download.
                cascades = {
                    "register-first-admin": {
                        "sign-in",
                        "key-bootstrap",
                        "change-password-old-refusal",
                        "admin-reset-complete-reset",
                        "device-list",
                        "sign-out-401",
                    },
                    "sign-in": {
                        "key-bootstrap",
                        "change-password-old-refusal",
                        "admin-reset-complete-reset",
                        "device-list",
                        "sign-out-401",
                    },
                    "device-list": {"sign-out-401"},
                    "update-manifest": {"signed-apk-download"},
                }
                expected = sorted([name] + sorted(cascades.get(name, set())))
                self.assertEqual(failing, expected, proc.stdout + proc.stderr)

    def test_secrets_not_in_output(self):
        planted = "planted-PASS-word-9f3c"
        log_path = self.dir / "helper_requests.log"
        server = FakeAccountServer()
        self.addCleanup(server.stop)
        proc = run_script(
            server.base,
            self.helper,
            password=planted,
            env_extra={"HELPER_LOG": str(log_path)},
        )
        self.assertNotIn(planted, proc.stdout, "the planted password leaked into stdout")
        self.assertNotIn(planted, proc.stderr, "the planted password leaked into stderr")
        log = log_path.read_text() if log_path.exists() else ""
        self.assertIn(planted, log, "the planted password never reached the helper (in play)")

    def test_selftest_no_network(self):
        proc = run_script(None, self.helper, selftest=True)
        self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        results, result_line, _ = parse_output(proc)
        self.assertEqual(result_line, "RESULT PASS")
        self.assertTrue(results)
        for name in CHECK_NAMES:
            self.assertIn(name, results)

    def test_node_version_gate(self):
        server = FakeAccountServer()
        self.addCleanup(server.stop)
        fake_node = _fake_node(self.dir, "v18.0.0")
        proc = run_script(server.base, self.helper, node=fake_node)
        self.assertNotEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        results, result_line, _ = parse_output(proc)
        self.assertIn("node-version", results)
        self.assertIn("v18.0.0", results["node-version"])
        self.assertEqual(result_line, "RESULT FAIL")
        self.assertEqual(server.request_count, 0, "the node gate must stop before any request")

    def test_crypto_vectors_mismatch(self):
        server = FakeAccountServer()
        self.addCleanup(server.stop)
        proc = run_script(server.base, self.mismatch_helper,
                          env_extra={"HELPER_REAL": self.helper})
        self.assertNotEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        results, result_line, _ = parse_output(proc)
        self.assertIn("crypto-vectors", results)
        self.assertEqual(result_line, "RESULT FAIL")
        self.assertEqual(server.request_count, 0, "the vectors gate must stop before any request")

    def test_signature_shape_not_base64(self):
        server = FakeAccountServer()
        self.addCleanup(server.stop)
        server.break_check = "signed-apk-b64"
        proc = run_script(server.base, self.helper)
        self.assertNotEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        results, result_line, _ = parse_output(proc)
        self.assertEqual(result_line, "RESULT FAIL")
        failing = sorted(k for k, v in results.items() if v.startswith("FAIL"))
        self.assertEqual(failing, ["signed-apk-download"], proc.stdout + proc.stderr)
        self.assertIn("signature", results["signed-apk-download"])

    def test_signature_shape_63_bytes(self):
        server = FakeAccountServer()
        self.addCleanup(server.stop)
        server.break_check = "signed-apk-download"
        proc = run_script(server.base, self.helper)
        self.assertNotEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        results, result_line, _ = parse_output(proc)
        self.assertEqual(result_line, "RESULT FAIL")
        failing = sorted(k for k, v in results.items() if v.startswith("FAIL"))
        self.assertEqual(failing, ["signed-apk-download"], proc.stdout + proc.stderr)

    # ---- (8) the install code is sent in the register body and never printed ----
    def test_install_code_reaches_body_and_not_output(self):
        planted = "X" * 43
        server = FakeAccountServer()
        self.addCleanup(server.stop)
        proc = run_script(server.base, self.helper, extra_args=["--install-code", planted])
        self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        results, result_line, _ = parse_output(proc)
        self.assertEqual(result_line, "RESULT PASS")
        self.assertIn("register-first-admin", results)
        self.assertNotIn(planted, proc.stdout, "the install code leaked into stdout")
        self.assertNotIn(planted, proc.stderr, "the install code leaked into stderr")

    def test_wrong_install_code_is_required(self):
        server = FakeAccountServer()
        self.addCleanup(server.stop)
        proc = run_script(server.base, self.helper, extra_args=["--install-code", "wrong-code-not-43"])
        self.assertNotEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        results, result_line, _ = parse_output(proc)
        self.assertEqual(result_line, "RESULT FAIL")
        self.assertIn("register-first-admin", results)
        self.assertTrue(results["register-first-admin"].startswith("FAIL"))


if __name__ == "__main__":
    unittest.main()
