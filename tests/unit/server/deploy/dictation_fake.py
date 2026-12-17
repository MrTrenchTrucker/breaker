"""Test fixture: a strict fake of the dictation routes, built from the real route code.

Citations are relative to server/modules/ of the work tree: sync-api = sync-api/src/main/kotlin/
dev/breaker/server/syncapi/ and whisper = whisper-server/src/main/kotlin/dev/breaker/server/whisper/.
The account checks are those of account_fake.py. Knobs are attributes set before start().
The submit, job-poll and pending-sealed routes live in dictation_fake_jobs.py (JobRoutes mixin).
"""

import base64
import json
import os
import re
import secrets
import subprocess
import threading
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from dictation_fake_jobs import JobRoutes, PS_401, PS_403, _b64, _json
from dictation_seal import public_key

USER = "probe"
STAMP = "%Y-%m-%dT%H:%M:%SZ"
KDF_PARAMS = {"memory_kib": 65536, "iterations": 3, "parallelism": 1}
KEY_MEMBERS = {"wrapped_dek", "wrapped_box_privkey", "box_pubkey"}
RESET_MEMBERS = {"username", "reset_code", "salt", "kdf_params", "kdf_version", "auth_verifier"}
AGENT_FIELDS = {"name", "owner_username", "scope", "expires_at"}
# Real refusal bodies and the line each comes from (sync-api/ paths).
UNAUTH = {"error": "unauthorized", "message": "Invalid or missing token"}  # admin/AdminRevokeAgentTokenRoute.kt:119
FORBIDDEN = {"error": "forbidden", "message": "Admin role required"}  # admin/AdminRevokeAgentTokenRoute.kt:121
NOT_FOUND = {"error": "not_found", "message": "Agent token not found"}  # admin/AdminRevokeAgentTokenRoute.kt:123
ACCOUNT_NF = {"error": "not_found", "message": "Account not found"}  # admin/AdminCreateAgentTokenRoute.kt:27
BAD_BODY = {"error": "bad_request", "message": "Invalid request body"}  # auth/AuthHandoffRoutes.kt:147
KEYED_409 = {"error": "conflict", "message": "The account already has keys"}  # auth/AuthKeysRoute.kt:67
LOGIN_401 = {"error": "unauthorized", "message": "Invalid username or verifier"}  # auth/AuthLoginRoute.kt:81


def _b64n(value, n):
    """True when value is base64 text that decodes to exactly n bytes."""
    try:
        return isinstance(value, str) and len(base64.b64decode(value, validate=True)) == n
    except ValueError:
        return False


def _bearer(headers):
    scheme, _, tok = (headers.get("Authorization") or "").partition(" ")
    return tok.strip() if scheme.lower() == "bearer" else ""


def _body(raw):
    try:
        data = json.loads(raw or b"{}")
    except ValueError:
        return None
    return data if isinstance(data, dict) else None


def _live(rec):
    return rec["exp"] is None or rec["exp"] > datetime.now(timezone.utc)


def _row(rec):
    exp = rec["exp"].strftime(STAMP) if rec["exp"] else None
    return {"id": rec["id"], "name": rec["name"], "owner_username": rec["owner"],
            "scope": rec["scope"], "expires_at": exp}


def _make_handler(fake):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def _serve(self, method):
            raw = self.rfile.read(int(self.headers.get("Content-Length") or 0))
            code, body, ctype = fake.handle(method, self.path, self.headers, raw)
            self.send_response(code)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def do_GET(self):
            self._serve("GET")

        def do_POST(self):
            self._serve("POST")

        def do_DELETE(self):
            self._serve("DELETE")

    return Handler


class FakeDictationServer(JobRoutes):
    """One admin account named probe; start() begins serving on 127.0.0.1."""

    def __init__(self, password, helper, node):
        self.salt = os.urandom(16)
        self.salt_b64 = _b64(self.salt)
        req = {"password_utf8": password, "salt_hex": self.salt.hex(), "output_length": 32, **KDF_PARAMS}
        out = subprocess.run([node, helper, "op", "kdf"], input=json.dumps(req), capture_output=True,
                             text=True, timeout=120)
        if out.returncode != 0:
            raise RuntimeError("dictation fake: the kdf helper failed")
        self.verifier_b64 = _b64(bytes.fromhex(json.loads(out.stdout)["verifier_hex"]))
        self.service, self.sealed_delay_polls, self.extra_sealed = "up", 0, False
        self.keyed, self.breaks, self.polls_before_done = False, set(), 2
        self.keys, self.reset_code = None, None
        self.user_tokens, self.agents, self.next_id = set(), {}, 1
        self._init_jobs()
        self.requests, self._thread = [], None
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), _make_handler(self))
        self.base = "http://127.0.0.1:%d" % self.server.server_address[1]

    def start(self):
        if self.keyed and self.keys is None:
            self.keys = {"wrapped_dek": _b64(os.urandom(60)), "wrapped_box_privkey": _b64(os.urandom(60)),
                         "box_pubkey": _b64(public_key(os.urandom(32)))}
        self._thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self._thread.start()

    def stop(self):
        if self._thread is not None:
            self.server.shutdown()
        self.server.server_close()

    def _login(self, token):
        k = self.keys or {}
        return {"token": token, "role": "admin", "wrapped_dek": k.get("wrapped_dek"),
                "wrapped_box_privkey": k.get("wrapped_box_privkey"), "box_pubkey": k.get("box_pubkey"),
                "key_version": 1 if self.keys else 0, "prev_wrapped_dek": None, "reset_at": None,
                "rekeyed_at": None, "account_id": 1}

    def _sign_in(self):
        token = secrets.token_urlsafe(32)  # AuthLoginResponse.kt:15-28 shape
        self.user_tokens.add(token)
        return _json(200, self._login(token))

    def _who(self, tok, submit=False, poll=False):
        if tok in self.user_tokens:
            return ("session", None)
        rec = next((r for r in self.agents.values() if r["secret"] == tok and not r["revoked"] and _live(r)), None)
        if rec is not None:
            return ("agent", rec)
        if ((submit and "wrong_token_accepted" in self.breaks) or (poll and "wrong_token_accepted_get" in self.breaks)) \
                and re.fullmatch(r"[A-Za-z0-9_-]{43}", tok):
            return ("agent", None)
        return None

    def handle(self, method, raw_path, headers, raw):
        path = raw_path.split("?")[0]
        self.requests.append((method, path))
        tok, data = _bearer(headers), _body(raw)
        if method == "POST" and path == "/v1/auth/salt":  # account_fake.py:141-146
            if data is None or data.get("username") != USER:
                return _json(404, {"error": "not_found"})
            return _json(200, {"salt": self.salt_b64, "kdf_params": KDF_PARAMS, "kdf_version": 1})
        if method == "POST" and path == "/v1/auth/login":  # AuthLoginRoute.kt:74-84
            if data is None or not _b64n(data.get("auth_verifier"), 32):
                return _json(401, LOGIN_401)
            if data.get("username") != USER or data["auth_verifier"] != self.verifier_b64:
                return _json(401, LOGIN_401)
            return self._sign_in()
        if method == "POST" and path == "/v1/auth/keys":  # AuthKeysRoute.kt:37-70
            who = self._who(tok)
            if who is None:
                return _json(401, PS_401)
            if who[0] != "session":
                return _json(403, PS_403)
            if data is None or set(data) != KEY_MEMBERS:
                return _json(400, BAD_BODY)
            if not (_b64n(data["wrapped_dek"], 60) and _b64n(data["wrapped_box_privkey"], 60)
                    and _b64n(data["box_pubkey"], 32)):
                return _json(400, BAD_BODY)
            if self.keys is not None:
                return _json(409, KEYED_409)
            self.keys = {k: data[k] for k in KEY_MEMBERS}
            return _json(200, {"key_version": 1})
        if method == "POST" and path == "/v1/admin/reset-account":  # account_fake.py:200-209
            if tok not in self.user_tokens:
                return _json(401, {"error": "unauthorized"})
            if data is None or "username" not in data:
                return _json(400, {"error": "username_required"})
            if data["username"] != USER:
                return _json(403, {"error": "forbidden"})
            self.reset_code = "rst-" + secrets.token_hex(4)
            return _json(200, {"reset_code": self.reset_code})
        if method == "POST" and path == "/v1/auth/complete-reset":  # account_fake.py:212-227
            if data is None or set(data) != RESET_MEMBERS:
                return _json(400, {"error": "bad_members"})
            if not (_b64n(data["salt"], 16) and _b64n(data["auth_verifier"], 32)):
                return _json(400, {"error": "bad_base64"})
            if self.reset_code is None or data["reset_code"] != self.reset_code or data["username"] != USER:
                return _json(401, {"error": "invalid_reset_code"})
            self.salt_b64, self.verifier_b64 = data["salt"], data["auth_verifier"]
            self.keys, self.reset_code = None, None
            return self._sign_in()
        if path.startswith("/v1/admin/agent-tokens"):
            return self._admin_tokens(method, path, tok, data)
        if method == "POST" and path == "/v1/audio/transcriptions":
            return self._submit(tok, headers, raw)
        if method == "GET" and path.startswith("/v1/jobs/"):
            return self._poll_job(tok, path[len("/v1/jobs/"):])
        if method == "GET" and path == "/v1/sync/pending-sealed":
            return self._pending(tok)
        return _json(404, {"error": "not found"})

    def _admin_tokens(self, method, path, tok, data):
        who = self._who(tok)
        if who is None:
            return _json(401, UNAUTH)
        if who[0] != "session" and who[1]["scope"] != "admin":  # AdminRevokeAgentTokenRoute.kt:91-96
            return _json(403, FORBIDDEN)
        if method == "GET" and path == "/v1/admin/agent-tokens":  # AdminListAgentTokensRoute.kt:33-72
            rows = sorted(self.agents.values(), key=lambda r: r["id"])
            return _json(200, [_row(r) for r in rows if not r["revoked"]])
        if method == "DELETE" and path.startswith("/v1/admin/agent-tokens/"):  # AdminRevokeAgentTokenRoute.kt:56-81
            ident = path.rsplit("/", 1)[1]
            rec = self.agents.get(int(ident)) if ident.isdigit() else None
            if rec is None:
                return _json(404, NOT_FOUND)
            rec["revoked"] = True
            return 204, b"", "application/json"
        if method == "POST" and path == "/v1/admin/agent-tokens":
            return self._mint(data)
        return _json(404, {"error": "not found"})

    def _mint(self, data):
        # AdminCreateAgentTokenRoute.kt:38-130: body (400), scope, expiry (400), owner (404), then 201
        if data is None or not {"name", "owner_username"} <= set(data) or set(data) - AGENT_FIELDS:
            return _json(400, BAD_BODY)
        name, owner, scope = data["name"], data["owner_username"], data.get("scope", "transcribe")
        if not (isinstance(name, str) and 1 <= len(name) <= 64) or not isinstance(scope, str):
            return _json(400, BAD_BODY)
        if scope.lower() not in ("transcribe", "admin"):  # AdminCreateAgentTokenRoute.kt:150-155
            return _json(400, BAD_BODY)
        exp = None
        if data.get("expires_at") is not None:
            try:
                exp = datetime.strptime(data["expires_at"], STAMP).replace(tzinfo=timezone.utc)
            except (TypeError, ValueError):
                return _json(400, BAD_BODY)
            if exp <= datetime.now(timezone.utc):  # a past expiry is refused: AdminCreateAgentTokenRoute.kt:136
                return _json(400, BAD_BODY)
        if owner != USER:
            return _json(404, ACCOUNT_NF)
        rec = {"id": self.next_id, "name": name, "owner": owner, "scope": scope.lower(), "exp": exp,
               "secret": secrets.token_urlsafe(32), "revoked": False}
        self.next_id += 1
        self.agents[rec["id"]] = rec
        out = _row(rec)
        del out["id"]
        return _json(201, {**out, "token": rec["secret"]})
