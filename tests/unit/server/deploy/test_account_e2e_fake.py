"""Strictness tests for the fake account server behind the account-flow proof.

Each test sends one old wrong shape and requires 400/404/401, pinning the fake
so a permissive regression fails here. A valid control shows the same endpoint
accepts the right shape. The shared helpers come from test_account_e2e_script.
"""

import base64
import tempfile
import unittest
from pathlib import Path

from test_account_e2e_script import (
    STUB_HELPER_SRC, _write_helper, FakeAccountServer, run_script, parse_output,
)


class AccountFakeStrictnessTests(unittest.TestCase):
    """F1: the strict fake rejects the OLD wrong shapes the real server refuses.

    Each test sends one old wrong shape and requires 400/404/401, pinning the fake
    so a permissive regression fails here. A valid control shows the same endpoint
    accepts the right shape.
    """

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.dir = Path(self.tmp.name)
        self.helper = _write_helper(self.dir, STUB_HELPER_SRC, "helper.py")
        self.server = FakeAccountServer()
        self.addCleanup(self.server.stop)

    def _kdf(self, password, salt_hex):
        import json
        import subprocess
        payload = {"password_utf8": password, "salt_hex": salt_hex,
                   "memory_kib": 65536, "iterations": 3, "parallelism": 1,
                   "output_length": 32}
        p = subprocess.run([self.helper, "op", "kdf"], input=json.dumps(payload),
                           capture_output=True, text=True, timeout=30)
        return json.loads(p.stdout)["verifier_hex"]

    def _b64(self, hex_str):
        import base64
        return base64.b64encode(bytes.fromhex(hex_str)).decode()

    def _request(self, method, path, body=None, token=None):
        import json
        import urllib.error
        import urllib.request
        url = self.server.base + path
        data = json.dumps(body).encode() if body is not None else None
        req = urllib.request.Request(url, data=data, method=method)
        req.add_header("Content-Type", "application/json")
        if token:
            req.add_header("Authorization", "Bearer " + token)
        try:
            with urllib.request.urlopen(req, timeout=10) as r:
                raw = r.read()
                return r.status, (json.loads(raw) if raw else None)
        except urllib.error.HTTPError as e:
            raw = e.read()
            return e.code, (json.loads(raw) if raw else None)

    def _register_signin(self, username, password):
        salt_hex = "00" * 16
        ver_hex = self._kdf(password, salt_hex)
        params = {"memory_kib": 65536, "iterations": 3, "parallelism": 1}
        code, _ = self._request("POST", "/v1/auth/register", {
            "username": username, "salt": self._b64(salt_hex),
            "kdf_params": params, "kdf_version": 1,
            "auth_verifier": self._b64(ver_hex),
        })
        self.assertEqual(code, 201, "the control register failed")
        code, salt_body = self._request("POST", "/v1/auth/salt", {"username": username})
        self.assertEqual(code, 200, "the control salt failed")
        salt_hex2 = base64.b64decode(salt_body["salt"]).hex()
        ver2_hex = self._kdf(password, salt_hex2)
        code, login_body = self._request("POST", "/v1/auth/login", {
            "username": username, "auth_verifier": self._b64(ver2_hex),
        })
        self.assertEqual(code, 200, "the control sign-in failed")
        return login_body["token"]

    def test_get_salt_is_404(self):
        code, _ = self._request("GET", "/v1/auth/salt")
        self.assertEqual(code, 404, "GET salt must be 404; only POST /v1/auth/salt is served")

    def test_the_first_register_needs_no_code_and_makes_the_admin(self):
        salt_hex = "11" * 16
        ver_hex = self._kdf("pw-nocode", salt_hex)
        code, answer = self._request("POST", "/v1/auth/register", {
            "username": "nocode", "salt": self._b64(salt_hex),
            "kdf_params": {"memory_kib": 65536, "iterations": 3, "parallelism": 1},
            "kdf_version": 1, "auth_verifier": self._b64(ver_hex),
        })
        self.assertEqual((code, answer.get("role")), (201, "admin"), "the first register must make the admin")

    def test_a_code_of_any_json_value_changes_no_answer(self):
        from account_fake import FakeAccountLogic
        body = {"salt": self._b64("11" * 16), "auth_verifier": self._b64("22" * 32), "kdf_version": 1,
                "kdf_params": {"memory_kib": 65536, "iterations": 3, "parallelism": 1}}

        def answers(**extra):
            logic = FakeAccountLogic()
            return [logic.handle_request("POST", "/v1/auth/register", dict(body, username=name, **extra))
                    for name in ("first", "second")]

        plain = answers()
        self.assertEqual(plain, [(201, {"username": "first", "role": "admin"}, {}),
                                 (403, {"error": "registration_closed"}, {})])
        for value in ("", "x", "C" * 43, 7, True, None, [], {}):
            with self.subTest(value=value):
                self.assertEqual(answers(install_code=value), plain)

    def test_a_first_register_that_makes_no_admin_fails(self):
        real = self.server.logic.handle_request

        def plain_user(method, path, *args, **kwargs):
            code, payload, extra = real(method, path, *args, **kwargs)
            if path == "/v1/auth/register" and code == 201:
                payload = dict(payload, role="user")
            return code, payload, extra

        self.server.logic.handle_request = plain_user
        proc = run_script(self.server.base, self.helper)
        self.assertEqual(proc.returncode, 1, proc.stdout + proc.stderr)
        results, result_line, _ = parse_output(proc)
        self.assertEqual(result_line, "RESULT FAIL")
        self.assertEqual([v for v in results.values() if v.startswith("FAIL")],
                         ["FAIL register-first-admin: HTTP 201, role user"])

    def test_register_rejects_hex_salt(self):
        salt_hex = "22" * 16
        ver_hex = self._kdf("pw-hex", salt_hex)
        code, _ = self._request("POST", "/v1/auth/register", {
            "username": "hexsalt", "salt": salt_hex,  # hex, not base64
            "kdf_params": {"memory_kib": 65536, "iterations": 3, "parallelism": 1},
            "kdf_version": 1, "auth_verifier": self._b64(ver_hex),
        })
        self.assertEqual(code, 400, "a hex salt on the wire must be 400")

    def test_admin_reset_rejects_admin_token_in_body(self):
        code, _ = self._request("POST", "/v1/admin/reset-account", {
            "username": "ghost", "admin_token": "deadbeef",
        })
        self.assertEqual(code, 401, "admin_token in the body is not accepted; the Bearer header is required")

    def test_keys_rejects_key_version(self):
        token = self._register_signin("keysuser", "pw-keys")
        code_bad, _ = self._request("POST", "/v1/auth/keys", {
            "wrapped_dek": self._b64("33" * 60),
            "wrapped_box_privkey": self._b64("33" * 60),
            "box_pubkey": self._b64("44" * 32),
            "key_version": 1,
        }, token=token)
        self.assertEqual(code_bad, 400, "key_version in /v1/auth/keys must be 400")
        code_ok, _ = self._request("POST", "/v1/auth/keys", {
            "wrapped_dek": self._b64("33" * 60),
            "wrapped_box_privkey": self._b64("33" * 60),
            "box_pubkey": self._b64("44" * 32),
        }, token=token)
        self.assertEqual(code_ok, 200, "the three-member control must be 200")


if __name__ == "__main__":
    unittest.main()
