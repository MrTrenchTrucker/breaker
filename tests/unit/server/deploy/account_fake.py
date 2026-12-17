"""Test fixture: the fake account server, strict like the real sync-api.

Base64 on the wire (salt 16, verifiers 32, wrapped blobs 60, box_pubkey 32; anything
else is 400). The first register needs an install_code of 43 chars (else 400); a later
register is 403. The salt is POST /v1/auth/salt {username} and returns the stored salt
plus the kdf params (GET is 404). /v1/auth/keys takes exactly the three wrapped members
(no key_version). change-password takes ten members with numeric counts. The admin reset
reads the Bearer header and a {username} body; complete-reset takes six members. Each
check still has exactly one break, so the script's break tests keep working.
"""

import base64
import hashlib
import json
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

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
    """value is base64; must decode to exactly n bytes."""
    try:
        return len(base64.b64decode(value, validate=True)) == n
    except Exception:
        return False


class FakeAccountServer:
    """Serves every account-flow route with the real shapes; can break one check only."""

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
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), self._make_handler())
        self.port = self.server.server_address[1]
        self.base = "http://127.0.0.1:%d" % self.port
        self._thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self._thread.start()

    def stop(self):
        try:
            self._thread.join(timeout=5)
        except Exception:
            pass

    def _make_handler(self):
        server = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def _send(self, code, body=None, extra_headers=None):
                data = b"" if body is None else json.dumps(body).encode()
                self.send_response(code)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(data)))
                for k, v in (extra_headers or {}).items():
                    self.send_header(k, v)
                self.end_headers()
                if data:
                    self.wfile.write(data)

            def _send_bytes(self, code, data, ctype="application/octet-stream"):
                self.send_response(code)
                self.send_header("Content-Type", ctype)
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                if data:
                    self.wfile.write(data)

            def _bearer(self):
                auth = self.headers.get("Authorization", "")
                return auth[7:] if auth.startswith("Bearer ") else ""

            def _authed(self):
                return self._bearer() in server.valid_tokens

            def _read_body(self):
                length = int(self.headers.get("Content-Length", 0))
                raw = self.rfile.read(length) if length else b"{}"
                try:
                    return json.loads(raw or b"{}")
                except Exception:
                    return {}

            def _route(self, method, path, body):
                server.request_count += 1
                bc = server.break_check
                # ---- register: b64 fields, install_code only for the first ----
                if method == "POST" and path == "/v1/auth/register":
                    salt = body.get("salt")
                    ver = body.get("auth_verifier")
                    if not _b64_len_ok(salt, 16) or not _b64_len_ok(ver, 32):
                        return self._send(400, {"error": "bad_base64"})
                    if bc == "register-first-admin" and not server.first_registered:
                        return self._send(403, {"error": "registration_closed"})
                    if not server.first_registered:
                        code = body.get("install_code") or ""
                        if len(code) != INSTALL_CODE_LEN:
                            return self._send(400, {"error": "install_code_required"})
                        server.last_install_code = code
                        server.first_registered = True
                        server.admin_username = body.get("username")
                        server.salt_b64 = salt
                        server.verifier_b64 = ver
                        return self._send(201, {"username": body.get("username"), "role": "admin"})
                    if bc == "second-register-refused":
                        return self._send(201, {"admin": False})
                    return self._send(403, {"error": "registration_closed"})

                # ---- salt: POST only, returns the stored salt + kdf params ----
                if method == "POST" and path == "/v1/auth/salt":
                    if not server.first_registered:
                        return self._send(404, {"error": "not_found"})
                    return self._send(200, {"salt": server.salt_b64,
                                           "kdf_params": KDF_PARAMS,
                                           "kdf_version": KDF_VERSION})
                if method == "GET" and path == "/v1/auth/salt":
                    return self._send(404, {"error": "not_found"})

                # ---- login ----
                if method == "POST" and path == "/v1/auth/login":
                    if bc == "sign-in":
                        return self._send(401, {"error": "unauthorized"})
                    if not server.first_registered:
                        return self._send(401, {"error": "unauthorized"})
                    if body.get("auth_verifier") != server.verifier_b64:
                        return self._send(401, {"error": "unauthorized"})
                    token = server.planted_token
                    server.valid_tokens.add(token)
                    return self._send(200, {"token": token, "key_version": 1,
                                           "auth_verifier": server.verifier_b64})

                # ---- keys: exactly three members, no key_version ----
                if method == "POST" and path == "/v1/auth/keys":
                    if not self._authed():
                        return self._send(401, {"error": "unauthorized"})
                    if set(body.keys()) != {"wrapped_dek", "wrapped_box_privkey", "box_pubkey"}:
                        return self._send(400, {"error": "bad_members"})
                    if not (_b64_len_ok(body.get("wrapped_dek"), 60)
                            and _b64_len_ok(body.get("wrapped_box_privkey"), 60)
                            and _b64_len_ok(body.get("box_pubkey"), 32)):
                        return self._send(400, {"error": "bad_base64"})
                    if bc == "key-bootstrap":
                        return self._send(409, {"error": "key_version_conflict"})
                    return self._send(200, {"key_version": 1})

                # ---- change-password: ten members, counts numeric ----
                if method == "POST" and path == "/v1/auth/change-password":
                    if not self._authed():
                        return self._send(401, {"error": "unauthorized"})
                    if set(body.keys()) != CP_MEMBERS:
                        return self._send(400, {"error": "bad_members"})
                    if not (_b64_len_ok(body.get("old_auth_verifier"), 32)
                            and _b64_len_ok(body.get("new_auth_verifier"), 32)
                            and _b64_len_ok(body.get("new_salt"), 16)
                            and _b64_len_ok(body.get("new_wrapped_dek"), 60)
                            and _b64_len_ok(body.get("new_wrapped_box_privkey"), 60)
                            and _b64_len_ok(body.get("new_box_pubkey"), 32)
                            and _b64_len_ok(body.get("prev_wrapped_dek"), 60)):
                        return self._send(400, {"error": "bad_base64"})
                    if body.get("old_auth_verifier") != server.verifier_b64:
                        return self._send(401, {"error": "Invalid old verifier"})
                    if bc == "change-password-old-refusal":
                        # does not rotate: the old verifier stays valid at login
                        return self._send(200, {"key_version": 2})
                    server.verifier_b64 = body.get("new_auth_verifier")
                    return self._send(200, {"key_version": 2})

                # ---- admin reset: Bearer header + {username} body ----
                if method == "POST" and path == "/v1/admin/reset-account":
                    if not self._authed():
                        return self._send(401, {"error": "unauthorized"})
                    if "username" not in body:
                        return self._send(400, {"error": "username_required"})
                    if body.get("username") != server.admin_username:
                        return self._send(403, {"error": "forbidden"})
                    server.reset_code_issued = "rst-1234"
                    server.reset_username = body.get("username")
                    return self._send(200, {"reset_code": server.reset_code_issued})

                # ---- complete-reset: six members ----
                if method == "POST" and path == "/v1/auth/complete-reset":
                    if set(body.keys()) != CR_MEMBERS:
                        return self._send(400, {"error": "bad_members"})
                    if not (_b64_len_ok(body.get("salt"), 16)
                            and _b64_len_ok(body.get("auth_verifier"), 32)):
                        return self._send(400, {"error": "bad_base64"})
                    if bc == "admin-reset-complete-reset":
                        return self._send(401, {"error": "unauthorized"})
                    if (body.get("reset_code") != server.reset_code_issued
                            or body.get("username") != server.reset_username):
                        return self._send(401, {"error": "invalid_reset_code"})
                    server.salt_b64 = body.get("salt")
                    server.verifier_b64 = body.get("auth_verifier")
                    token = server.planted_token
                    server.valid_tokens.add(token)
                    return self._send(200, {"token": token, "key_version": 1})

                # ---- logout ----
                if method == "POST" and path == "/v1/auth/logout":
                    if not self._authed():
                        return self._send(401, {"error": "unauthorized"})
                    if bc != "sign-out-401":
                        server.valid_tokens.discard(self._bearer())
                    return self._send(204)

                return self._send(405, {"error": "method_not_allowed"},
                                  {"Allow": "POST"})

            # ---- GET routes ----
            def _route_get(self, method, path, body):
                bc = server.break_check
                if path == "/v1/auth/devices":
                    if not self._authed():
                        return self._send(401, {"error": "unauthorized"})
                    if bc == "device-list":
                        return self._send(401, {"error": "unauthorized"})
                    return self._send(200, {"devices": [{"id": "dev-1"}]})
                if path == "/v1/auth/salt":
                    return self._send(404, {"error": "not_found"})
                if path == "/v1/updates/latest.json":
                    if bc == "update-manifest":
                        return self._send(404, {"error": "not_found"})
                    manifest = {"version": "1.0.0", "version_code": 1,
                                "apk_url": "/v1/updates/app.apk",
                                "sha256": APK_SHA, "signature": SIG_64, "notes": "test"}
                    if bc == "signed-apk-download":
                        manifest["signature"] = SIG_63
                    if bc == "signed-apk-b64":
                        manifest["signature"] = SIG_NOT_B64
                    return self._send(200, manifest)
                if path == "/v1/updates/app.apk":
                    data = APK_BYTES
                    if bc == "signed-apk-download-bad-sha":
                        data = APK_BYTES + b"x"
                    return self._send_bytes(200, data)
                return self._send(405, {"error": "method_not_allowed"},
                                  {"Allow": "GET"})

            def do_POST(self):
                self._route("POST", self.path.split("?")[0], self._read_body())

            def do_GET(self):
                self._route_get("GET", self.path.split("?")[0], None)

            def do_PUT(self):
                self._route("PUT", self.path.split("?")[0], None)

            def do_PATCH(self):
                self._route("PATCH", self.path.split("?")[0], None)

            def do_DELETE(self):
                self._route("DELETE", self.path.split("?")[0], None)

            def do_HEAD(self):
                self._route("HEAD", self.path.split("?")[0], None)

            def do_OPTIONS(self):
                self._route("OPTIONS", self.path.split("?")[0], None)

        return Handler
