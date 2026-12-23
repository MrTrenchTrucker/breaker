"""Helper library for the dictation proof script (prove_dictation_e2e.py).

Standard library plus prove_account_lib (as lib). Crypto runs in the Node helper. Net is the real
seam, SelfNet the --selftest model; checks return (status, reason) and emit() prints. No secrets.
"""

import datetime
import http.client
import json
import secrets
import struct
import time
import urllib.error
import urllib.request
import uuid

import prove_account_lib as lib

CHECKS = ["agent-submit", "job-poll", "result-text", "sealed-copy-opened", "wrong-token-refused"]
UNREACHABLE = "whisper-server: the transcription service is unreachable"
POLL_PREFIX = b'{"status":"done","result":'
STAMP = "%Y-%m-%dT%H:%M:%SZ"
MULTIPART = "multipart/form-data; boundary=dictation-proof-boundary"
WRAP = lib.to_b64("00" * 60)
PUB = lib.to_b64("00" * 32)


class RequestFailed(Exception): pass  # a connection, read or protocol error: its check reads request failed


def emit(name, status, reason=""):
    """The one printer for check lines: PASS name, FAIL name: reason, SKIP name: reason."""
    print("%s %s: %s" % (status, name, reason) if reason else "%s %s" % (status, name))


def _j(obj):
    return json.dumps(obj).encode()


def _parse(raw):
    try:
        return json.loads(raw)
    except ValueError:
        return None


class Net:
    """The real network seam: urllib against the server. request returns (status, raw bytes)."""

    def __init__(self, base):
        self.base = base.rstrip("/")

    def request(self, method, path, token=None, body=None, content_type=None):
        headers = {"Authorization": "Bearer " + token} if token else {}
        if body is not None:
            headers["Content-Type"] = "application/json" if isinstance(body, dict) else content_type
        data = json.dumps(body).encode() if isinstance(body, dict) else body
        req = urllib.request.Request(self.base + path, data=data, method=method, headers=headers)
        try:
            with urllib.request.urlopen(req, timeout=10) as r:
                return r.status, r.read()
        except urllib.error.HTTPError as e:
            return e.code, e.read()
        except (OSError, http.client.HTTPException):
            raise RequestFailed() from None


class SelfNet:
    """The in-process model for --selftest: the same routes, no socket. Serves one vector row."""

    def __init__(self, helper, password, sealed_b64, plain_utf8):
        self.sealed_b64, self.plain = sealed_b64, plain_utf8.encode()
        self.salt = secrets.token_bytes(16)
        self.verifier = lib.to_b64(lib.kdf(helper, password, self.salt.hex())["verifier_hex"])
        self.user, self.agent = secrets.token_urlsafe(32), None
        self.rows, self.copies = [], []

    def request(self, method, path, token=None, body=None, content_type=None):
        body = body if isinstance(body, dict) else {}
        if method == "POST" and path == "/v1/auth/salt":
            return 200, _j({"salt": lib.to_b64(self.salt.hex()), "kdf_params": lib.KDF_PARAMS,
                            "kdf_version": lib.KDF_VERSION})
        if method == "POST" and path == "/v1/auth/login":
            if body.get("auth_verifier") != self.verifier:
                return 401, _j({"error": "unauthorized"})
            return 200, _j({"token": self.user, "role": "admin", "wrapped_dek": WRAP,
                            "wrapped_box_privkey": WRAP, "box_pubkey": PUB, "key_version": 1})
        if method == "POST" and path == "/v1/admin/agent-tokens" and token == self.user:
            self.agent = secrets.token_urlsafe(32)
            row = {"id": len(self.rows) + 1, **{k: body.get(k) for k in ("name", "owner_username", "scope", "expires_at")}}
            self.rows.append(row)
            return 201, _j(dict(row, token=self.agent))
        if method == "GET" and path == "/v1/admin/agent-tokens" and token == self.user:
            return 200, _j(self.rows)
        if method == "DELETE" and path.startswith("/v1/admin/agent-tokens/") and token == self.user:
            self.rows = [r for r in self.rows if path != "/v1/admin/agent-tokens/%s" % r["id"]]
            return 204, b""
        if method == "GET" and path == "/v1/sync/pending-sealed" and token == self.user:
            return 200, _j(self.copies)
        if method == "POST" and path == "/v1/audio/transcriptions":
            if self.agent is None or token != self.agent:
                return 401, _j({"error": "unauthorized"})
            return 202, _j({"job_id": "1", "status": "queued"})
        if method == "GET" and path == "/v1/jobs/1":
            if self.agent is None or token != self.agent:
                return 401, _j({"error": "unauthorized"})
            if not self.copies:
                self.copies.append({"id": str(uuid.uuid4()), "sealed_box": self.sealed_b64,
                                    "created_at": datetime.datetime.now(datetime.timezone.utc).strftime(STAMP)})
            return 200, POLL_PREFIX + self.plain + b"}"
        return 404, _j({"error": "not_found"})


def get_json(net, path, token):
    code, raw = net.request("GET", path, token=token)
    return code, _parse(raw)


def post_json(net, path, body, token=None):
    code, raw = net.request("POST", path, token=token, body=body)
    return code, _parse(raw)


def make_wav():
    """A 16 kHz mono 16-bit WAV of 1600 zero samples: 3244 bytes."""
    data = bytes(3200)
    fmt = struct.pack("<HHIIHH", 1, 1, 16000, 32000, 2, 16)
    return (b"RIFF" + struct.pack("<I", 36 + len(data)) + b"WAVE" + b"fmt " + struct.pack("<I", 16)
            + fmt + b"data" + struct.pack("<I", len(data)) + data)


def submit_body():
    head = ('--dictation-proof-boundary\r\nContent-Disposition: form-data; name="file"; '
            'filename="silence.wav"\r\nContent-Type: audio/wav\r\n\r\n').encode()
    return head + make_wav() + b"\r\n--dictation-proof-boundary--\r\n"


def _bootstrap_keys(net, ctx, kek_hex, token):
    """Make the owner box keys and send the three wrapped members. Returns (reason, box_priv)."""
    try:
        boot = lib.bootstrap(ctx["helper"], kek_hex)
    except Exception:
        return "key bootstrap failed", None
    body = {"wrapped_dek": lib.to_b64(boot["wrapped_dek"]),
            "wrapped_box_privkey": lib.to_b64(boot["wrapped_box_privkey"]),
            "box_pubkey": lib.to_b64(boot["box_pubkey"])}
    code, _ = post_json(net, "/v1/auth/keys", body, token)
    if code != 200:
        return "key bootstrap refused (HTTP %s)" % code, None
    return "", boot["box_priv"]


def check_agent_submit(net, ctx):
    """Sign in, make or reset the keys, mint an agent token, snapshot the sealed copies, submit the WAV."""
    if not ctx["password"]:
        return "FAIL", "no password in the environment"
    user, owner = ctx["username"], ctx["owner_priv"]
    code, salt = post_json(net, "/v1/auth/salt", {"username": user})
    if code != 200 or not isinstance(salt, dict):
        return "FAIL", "sign-in refused (HTTP %s)" % code
    try:
        kdf = lib.kdf(ctx["helper"], ctx["password"], lib.from_b64(salt["salt"]), salt["kdf_params"])
    except Exception:
        return "FAIL", "key derivation failed"
    code, login = post_json(net, "/v1/auth/login",
                            {"username": user, "auth_verifier": lib.to_b64(kdf["verifier_hex"])})
    if code != 200 or not isinstance(login, dict) or not login.get("token"):
        return "FAIL", "sign-in refused (HTTP %s)" % code
    if login.get("role") != "admin":
        return "FAIL", "the account is not an admin"
    token = ctx["user_token"] = login["token"]
    reason = ""
    if not login.get("key_version"):
        reason, owner = _bootstrap_keys(net, ctx, kdf["kek_hex"], token)
    elif owner is None:
        if not ctx["allow_reset"]:
            return "FAIL", "the account already has keys; run again with --allow-account-reset"
        code, reset = post_json(net, "/v1/admin/reset-account", {"username": user}, token)
        if code != 200 or not isinstance(reset, dict):
            return "FAIL", "the server refuses to reset its only admin; use an account that has a second admin beside it, or a fresh server" if code == 409 else "account reset refused (HTTP %s)" % code
        try:
            salt_new = lib.new_salt()
            kdf = lib.kdf(ctx["helper"], ctx["password"], salt_new)
        except Exception:
            return "FAIL", "key derivation failed"
        code, done = post_json(net, "/v1/auth/complete-reset", {
            "username": user, "reset_code": reset.get("reset_code"), "salt": lib.to_b64(salt_new),
            "kdf_params": lib.KDF_PARAMS, "kdf_version": lib.KDF_VERSION,
            "auth_verifier": lib.to_b64(kdf["verifier_hex"])})
        if code != 200 or not isinstance(done, dict) or not done.get("token"):
            return "FAIL", "reset completion refused (HTTP %s)" % code
        token = ctx["user_token"] = done["token"]
        reason, owner = _bootstrap_keys(net, ctx, kdf["kek_hex"], token)
    if reason:
        return "FAIL", reason
    ctx["owner_priv"] = owner
    name = "proof-" + secrets.token_hex(4)
    expires = (datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(hours=1)).strftime(STAMP)
    code, mint = post_json(net, "/v1/admin/agent-tokens", {
        "name": name, "owner_username": user, "scope": "transcribe", "expires_at": expires}, token)
    if code != 201 or not isinstance(mint, dict) or not mint.get("token"):
        return "FAIL", "agent token mint refused (HTTP %s)" % code
    ctx["minted_name"] = name
    agent = mint["token"]
    code, rows = get_json(net, "/v1/sync/pending-sealed", token)
    if code != 200 or not isinstance(rows, list):
        return "FAIL", "pending-sealed refused (HTTP %s)" % code
    ctx["before"] = {r.get("id") for r in rows if isinstance(r, dict)}
    code, raw = net.request("POST", "/v1/audio/transcriptions", token=agent, body=submit_body(),
                            content_type=MULTIPART)
    if code != 202:
        return "FAIL", "submit refused (HTTP %s)" % code
    answer = _parse(raw)
    job = answer.get("job_id") if isinstance(answer, dict) else None
    if not (isinstance(job, str) and job.isascii() and job.isdigit() and len(job) <= 18):
        return "FAIL", "submit answer has no numeric job_id"
    ctx["job_id"], ctx["agent_token"] = job, agent
    return "PASS", ""


def check_job_poll(net, ctx):
    """Poll the job with the agent token until done, failed (unreachable is a pass) or out of time."""
    deadline = time.monotonic() + ctx["timeout"]
    while True:
        code, raw = net.request("GET", "/v1/jobs/" + ctx["job_id"], token=ctx["agent_token"])
        if code != 200:
            return "FAIL", "poll refused (HTTP %s)" % code
        body = _parse(raw)
        status = body.get("status") if isinstance(body, dict) else None
        if status == "done":
            ctx["poll_raw"] = raw
            return "PASS", ""
        if status == "failed":
            error = body.get("error")
            if isinstance(error, str) and UNREACHABLE in error:
                ctx["unreachable"] = True
                return "PASS", ""
            return "FAIL", "job failed (not unreachable)"
        if status not in ("queued", "processing"):
            return "FAIL", "poll answer is not a status"
        if time.monotonic() >= deadline:
            return "FAIL", "timed out after %g s" % ctx["timeout"]
        time.sleep(ctx["interval"])


def check_result_text(net, ctx):
    """The done body's result member is an object whose text member is a string. Never prints it."""
    if ctx.get("unreachable"):
        return "SKIP", UNREACHABLE
    body = _parse(ctx["poll_raw"])
    result = body.get("result") if isinstance(body, dict) else None
    if not isinstance(result, dict) or "text" not in result:
        return "FAIL", "result has no text member"
    if not isinstance(result["text"], str):
        return "FAIL", "text is not a string"
    return "PASS", ""


def check_sealed_copy_opened(net, ctx):
    """One new sealed copy appears, the owner opens it, and the opened bytes equal the polled result."""
    if ctx.get("unreachable"):
        return "SKIP", UNREACHABLE
    deadline = time.monotonic() + ctx["timeout"]
    while True:
        code, rows = get_json(net, "/v1/sync/pending-sealed", ctx["user_token"])
        if code != 200 or not isinstance(rows, list):
            return "FAIL", "pending-sealed refused (HTTP %s)" % code
        new = [r for r in rows if isinstance(r, dict) and r.get("id") not in ctx["before"]]
        if len(new) > 1:
            return "FAIL", "more than one new sealed copy"
        if new:
            break
        if time.monotonic() >= deadline:
            return "FAIL", "no sealed copy arrived within %g s" % ctx["timeout"]
        time.sleep(ctx["interval"])
    try:
        box_hex = lib.from_b64(new[0]["sealed_box"])
        opened = lib.helper_json(ctx["helper"], "open",
                                 {"box_hex": box_hex, "private_hex": ctx["owner_priv"].hex()})
        plain = bytes.fromhex(opened["plain_hex"])
    except Exception:
        return "FAIL", "the owner could not open the sealed copy"
    raw = ctx["poll_raw"]
    start = raw.find(POLL_PREFIX)
    if start < 0 or not raw.endswith(b"}") or plain != raw[start + len(POLL_PREFIX):-1]:
        return "FAIL", "the opened text differs from the polled result"
    return "PASS", ""


def check_wrong_token_refused(net, ctx):
    """A random well-formed token is refused with 401 on the submit and on the poll. Needs no sign-in."""
    fake = secrets.token_urlsafe(32)
    code, _ = net.request("POST", "/v1/audio/transcriptions", token=fake, body=submit_body(),
                          content_type=MULTIPART)
    if code != 401:
        return "FAIL", "POST answered HTTP %s" % code
    code, _ = net.request("GET", "/v1/jobs/1", token=fake)
    if code != 401:
        return "FAIL", "GET answered HTTP %s" % code
    return "PASS", ""
