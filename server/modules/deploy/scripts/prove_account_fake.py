"""In-process fake of the account routes, callable with no listener and no sockets.

handle_request(method, path, body=None, token=None, headers=None) ->
    (code, payload, extra_headers) where payload is a JSON dict or the APK bytes.

The route logic and the one-break-per-check switches are copied from
tests/unit/server/deploy/account_fake.py so the selftest and the socket server
share one implementation. The script's --selftest imports this module inside its
selftest branch; the live run never does. account_fake.py imports it for its
socket handler.
"""

import base64
import hashlib

APK_BYTES = b"BREAKER-APK-" + b"0123456789abcdef" * 40
APK_SHA = hashlib.sha256(APK_BYTES).hexdigest()
# canonical base64 of 64 bytes (a valid signature field)
SIG_64 = base64.b64encode(b"\x00" * 64).decode()
# base64 of 63 bytes: right alphabet, wrong length
SIG_63 = base64.b64encode(b"\x00" * 63).decode()
# not base64 at all
SIG_NOT_B64 = "!!! not base64 !!!"

KDF_PARAMS = {"memory_kib": 65536, "iterations": 3, "parallelism": 1}
KDF_VERSION = 1
INSTALL_CODE_LEN = 43

CP_MEMBERS = {"old_auth_verifier", "new_salt", "new_kdf_params", "new_kdf_version",
              "new_auth_verifier", "new_wrapped_dek", "new_wrapped_box_privkey",
              "new_box_pubkey", "new_key_version", "prev_wrapped_dek"}
CR_MEMBERS = {"username", "reset_code", "salt", "kdf_params", "kdf_version", "auth_verifier"}


def _b64_len_ok(value, n):
    """value is base64; must decode to the expected n bytes."""
    try:
        return len(base64.b64decode(value, validate=True)) == n
    except Exception:
        return False


class FakeAccountLogic:
    """The route logic, callable in-process. Exactly one break per check."""

    def __init__(self):
        self.first_registered = False
        self.admin_username = None
        self.salt_b64 = None
        self.verifier_b64 = None
        self.valid_tokens = set()
        self.logged_out = False
        self.break_check = None
        self.planted_password = "planted-PASS-word-9f3c"
        self.planted_token = "planted-TOKEN-7a1e"
        self.last_install_code = None
        self.reset_code_issued = None
        self.reset_username = None
        self.request_count = 0

    def handle_request(self, method, path, body=None, token=None, headers=None):
        self.request_count += 1
        body = body or {}
        headers = headers or {}
        bc = self.break_check
        bearer = headers.get("Authorization", "")
        if bearer.startswith("Bearer "):
            token = bearer[7:]
        if method == "POST" and path == "/v1/auth/register":
            salt = body.get("salt")
            ver = body.get("auth_verifier")
            if not _b64_len_ok(salt, 16) or not _b64_len_ok(ver, 32):
                return 400, {"error": "bad_base64"}, {}
            if bc == "register-first-admin" and not self.first_registered:
                return 403, {"error": "registration_closed"}, {}
            if not self.first_registered:
                code = body.get("install_code") or ""
                if len(code) != INSTALL_CODE_LEN:
                    return 400, {"error": "install_code_required"}, {}
                self.last_install_code = code
                self.first_registered = True
                self.admin_username = body.get("username")
                self.salt_b64 = salt
                self.verifier_b64 = ver
                return 201, {"username": body.get("username"), "role": "admin"}, {}
            if bc == "second-register-refused":
                return 201, {"admin": False}, {}
            return 403, {"error": "registration_closed"}, {}

        if method == "POST" and path == "/v1/auth/salt":
            if not self.first_registered:
                return 404, {"error": "not_found"}, {}
            return 200, {"salt": self.salt_b64, "kdf_params": KDF_PARAMS,
                         "kdf_version": KDF_VERSION}, {}
        if method == "GET" and path == "/v1/auth/salt":
            return 404, {"error": "not_found"}, {}

        if method == "POST" and path == "/v1/auth/login":
            if bc == "sign-in":
                return 401, {"error": "unauthorized"}, {}
            if not self.first_registered:
                return 401, {"error": "unauthorized"}, {}
            if body.get("auth_verifier") != self.verifier_b64:
                return 401, {"error": "unauthorized"}, {}
            token = self.planted_token
            self.valid_tokens.add(token)
            return 200, {"token": token, "key_version": 1,
                         "auth_verifier": self.verifier_b64}, {}

        if method == "POST" and path == "/v1/auth/keys":
            if token not in self.valid_tokens:
                return 401, {"error": "unauthorized"}, {}
            if set(body.keys()) != {"wrapped_dek", "wrapped_box_privkey", "box_pubkey"}:
                return 400, {"error": "bad_members"}, {}
            if not (_b64_len_ok(body.get("wrapped_dek"), 60)
                    and _b64_len_ok(body.get("wrapped_box_privkey"), 60)
                    and _b64_len_ok(body.get("box_pubkey"), 32)):
                return 400, {"error": "bad_base64"}, {}
            if bc == "key-bootstrap":
                return 409, {"error": "key_version_conflict"}, {}
            return 200, {"key_version": 1}, {}

        if method == "POST" and path == "/v1/auth/change-password":
            if token not in self.valid_tokens:
                return 401, {"error": "unauthorized"}, {}
            if set(body.keys()) != CP_MEMBERS:
                return 400, {"error": "bad_members"}, {}
            if not (_b64_len_ok(body.get("old_auth_verifier"), 32)
                    and _b64_len_ok(body.get("new_auth_verifier"), 32)
                    and _b64_len_ok(body.get("new_salt"), 16)
                    and _b64_len_ok(body.get("new_wrapped_dek"), 60)
                    and _b64_len_ok(body.get("new_wrapped_box_privkey"), 60)
                    and _b64_len_ok(body.get("new_box_pubkey"), 32)
                    and _b64_len_ok(body.get("prev_wrapped_dek"), 60)):
                return 400, {"error": "bad_base64"}, {}
            if body.get("old_auth_verifier") != self.verifier_b64:
                return 401, {"error": "Invalid old verifier"}, {}
            if bc == "change-password-old-refusal":
                # does not rotate: the old verifier stays valid at login
                return 200, {"key_version": 2}, {}
            self.verifier_b64 = body.get("new_auth_verifier")
            return 200, {"key_version": 2}, {}

        if method == "POST" and path == "/v1/admin/reset-account":
            if token not in self.valid_tokens:
                return 401, {"error": "unauthorized"}, {}
            if "username" not in body:
                return 400, {"error": "username_required"}, {}
            if body.get("username") != self.admin_username:
                return 403, {"error": "forbidden"}, {}
            self.reset_code_issued = "rst-1234"
            self.reset_username = body.get("username")
            return 200, {"reset_code": self.reset_code_issued}, {}

        if method == "POST" and path == "/v1/auth/complete-reset":
            if set(body.keys()) != CR_MEMBERS:
                return 400, {"error": "bad_members"}, {}
            if not (_b64_len_ok(body.get("salt"), 16)
                    and _b64_len_ok(body.get("auth_verifier"), 32)):
                return 400, {"error": "bad_base64"}, {}
            if bc == "admin-reset-complete-reset":
                return 401, {"error": "unauthorized"}, {}
            if (body.get("reset_code") != self.reset_code_issued
                    or body.get("username") != self.reset_username):
                return 401, {"error": "invalid_reset_code"}, {}
            self.salt_b64 = body.get("salt")
            self.verifier_b64 = body.get("auth_verifier")
            token = self.planted_token
            self.valid_tokens.add(token)
            return 200, {"token": token, "key_version": 1}, {}

        if method == "POST" and path == "/v1/auth/logout":
            if token not in self.valid_tokens:
                return 401, {"error": "unauthorized"}, {}
            if bc != "sign-out-401":
                self.valid_tokens.discard(token)
            return 204, {}, {}

        if method == "GET" and path == "/v1/auth/devices":
            if token not in self.valid_tokens:
                return 401, {"error": "unauthorized"}, {}
            if bc == "device-list":
                return 401, {"error": "unauthorized"}, {}
            return 200, {"devices": [{"id": "dev-1"}]}, {}

        if method == "GET" and path == "/v1/updates/latest.json":
            if bc == "update-manifest":
                return 404, {"error": "not_found"}, {}
            manifest = {"version": "1.0.0", "version_code": 1,
                        "apk_url": "/v1/updates/app.apk",
                        "sha256": APK_SHA, "signature": SIG_64, "notes": "test"}
            if bc == "signed-apk-download":
                manifest["signature"] = SIG_63
            if bc == "signed-apk-b64":
                manifest["signature"] = SIG_NOT_B64
            return 200, manifest, {}

        if method == "GET" and path == "/v1/updates/app.apk":
            data = APK_BYTES
            if bc == "signed-apk-download-bad-sha":
                data = APK_BYTES + b"x"
            return 200, data, {"Content-Type": "application/octet-stream"}

        return 405, {"error": "method_not_allowed"}, {"Allow": "POST"}
