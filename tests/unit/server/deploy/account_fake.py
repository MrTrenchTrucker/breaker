"""Test fixture: the fake account server over a socket.

The route logic and the one-break-per-check switches live once, in
server/modules/deploy/scripts/prove_account_fake.py, as a callable
FakeAccountLogic.handle_request. This file only wires that logic to a real
socket so the live tests can run the script against it. The selftest imports
the logic directly, in-process, with no listener.
"""

import json
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

_SCRIPTS = str(Path(__file__).resolve().parents[4] / "server/modules/deploy/scripts")
if _SCRIPTS not in sys.path:
    sys.path.insert(0, _SCRIPTS)

from prove_account_fake import (  # noqa: E402
    APK_BYTES, APK_SHA, SIG_64, SIG_63, SIG_NOT_B64, KDF_PARAMS, KDF_VERSION,
    INSTALL_CODE_LEN, CP_MEMBERS, CR_MEMBERS, FakeAccountLogic,
)


class FakeAccountServer:
    """Serves every account-flow route with the real shapes; can break one check only."""

    def __init__(self):
        self.logic = FakeAccountLogic()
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

    # ---- the live-test surface, delegated to the shared logic ----
    @property
    def first_registered(self):
        return self.logic.first_registered

    @first_registered.setter
    def first_registered(self, value):
        self.logic.first_registered = value

    @property
    def admin_username(self):
        return self.logic.admin_username

    @admin_username.setter
    def admin_username(self, value):
        self.logic.admin_username = value

    @property
    def salt_b64(self):
        return self.logic.salt_b64

    @salt_b64.setter
    def salt_b64(self, value):
        self.logic.salt_b64 = value

    @property
    def verifier_b64(self):
        return self.logic.verifier_b64

    @verifier_b64.setter
    def verifier_b64(self, value):
        self.logic.verifier_b64 = value

    @property
    def valid_tokens(self):
        return self.logic.valid_tokens

    @valid_tokens.setter
    def valid_tokens(self, value):
        self.logic.valid_tokens = value

    @property
    def logged_out(self):
        return self.logic.logged_out

    @logged_out.setter
    def logged_out(self, value):
        self.logic.logged_out = value

    @property
    def break_check(self):
        return self.logic.break_check

    @break_check.setter
    def break_check(self, value):
        self.logic.break_check = value

    @property
    def planted_password(self):
        return self.logic.planted_password

    @planted_password.setter
    def planted_password(self, value):
        self.logic.planted_password = value

    @property
    def planted_token(self):
        return self.logic.planted_token

    @planted_token.setter
    def planted_token(self, value):
        self.logic.planted_token = value

    @property
    def last_install_code(self):
        return self.logic.last_install_code

    @last_install_code.setter
    def last_install_code(self, value):
        self.logic.last_install_code = value

    @property
    def reset_code_issued(self):
        return self.logic.reset_code_issued

    @reset_code_issued.setter
    def reset_code_issued(self, value):
        self.logic.reset_code_issued = value

    @property
    def reset_username(self):
        return self.logic.reset_username

    @reset_username.setter
    def reset_username(self, value):
        self.logic.reset_username = value

    @property
    def request_count(self):
        return self.logic.request_count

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

            def _route(self, method, path, body):
                code, payload, extra = server.logic.handle_request(
                    method, path, body, token=self._bearer(), headers=dict(self.headers))
                if isinstance(payload, (bytes, bytearray)):
                    self._send_bytes(code, bytes(payload),
                                     (extra or {}).get("Content-Type",
                                                      "application/octet-stream"))
                else:
                    self._send(code, payload, extra)

            def do_POST(self):
                self._route("POST", self.path.split("?")[0], self._read_body())

            def do_GET(self):
                self._route("GET", self.path.split("?")[0], None)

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

            def _read_body(self):
                length = int(self.headers.get("Content-Length", 0))
                raw = self.rfile.read(length) if length else b"{}"
                try:
                    return json.loads(raw or b"{}")
                except Exception:
                    return {}

        return Handler
