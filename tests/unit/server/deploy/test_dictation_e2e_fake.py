"""Tests of the dictation fake and of the seal fixture (loopback only).

The seal tests need no node. The refusal tests start FakeDictationServer, which runs the kdf
helper through node; they skip with a message when node is missing or older than 20.19.
Every literal body below is copied from the real route code named in its docstring.
"""

import base64
import json
import os
import shutil
import subprocess
import unittest
import urllib.error
import urllib.request
from datetime import datetime, timedelta, timezone
from pathlib import Path

from dictation_fake import FakeDictationServer
from dictation_seal import public_key, seal

ROOT = Path(__file__).resolve().parents[4]
HELPER = ROOT / "server" / "modules" / "deploy" / "scripts" / "prove_account_crypto.mjs"
VECTOR = ROOT / "shared" / "modules" / "api-contracts" / "examples" / "sealed_copy_vector.json"
PASSWORD = "pw-" + os.urandom(12).hex()
USER = "probe"


def _node():
    node = shutil.which("node")
    if node is None:
        return None
    try:
        out = subprocess.run([node, "--version"], capture_output=True, text=True, timeout=30)
        major, minor = (int(p) for p in out.stdout.strip().lstrip("v").split(".")[:2])
    except (OSError, ValueError, subprocess.SubprocessError):
        return None
    return node if (major, minor) >= (20, 19) else None


NODE = _node()
SKIP_NODE = "node is missing or older than 20.19; the kdf helper needs it"


def _row0():
    with open(VECTOR, encoding="utf-8") as handle:
        return json.load(handle)["rows"][0]


def _call(base, method, path, body=None, headers=None, raw=None):
    hdr = dict(headers or {})
    data = raw
    if body is not None:
        data = json.dumps(body).encode()
        hdr.setdefault("Content-Type", "application/json")
    req = urllib.request.Request(base + path, data=data, method=method, headers=hdr)
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            return resp.status, resp.read()
    except urllib.error.HTTPError as err:
        return err.code, err.read()


def _multipart(data):
    body = (b"--dictfake\r\nContent-Disposition: form-data; name=\"file\"; filename=\"silence.wav\"\r\n"
            b"Content-Type: audio/wav\r\n\r\n" + data + b"\r\n--dictfake--\r\n")
    return body, {"Content-Type": "multipart/form-data; boundary=dictfake"}


def _verifier(salt_b64):
    out = subprocess.run([NODE, str(HELPER), "op", "kdf"], capture_output=True, text=True, timeout=120,
                         input=json.dumps({"password_utf8": PASSWORD, "salt_hex": base64.b64decode(salt_b64).hex(),
                                           "memory_kib": 65536, "iterations": 3, "parallelism": 1,
                                           "output_length": 32}))
    return base64.b64encode(bytes.fromhex(json.loads(out.stdout)["verifier_hex"])).decode()


def _b64(n):
    return base64.b64encode(os.urandom(n)).decode()


class SealVectorTest(unittest.TestCase):
    def test_seal_reproduces_vector_box(self):
        """Catches a seal that does not reproduce sealed_copy_vector.json row 0 box_hex byte for byte.
        The opener it must satisfy is unseal.js:42-72 (nonce at line 60, key at line 58)."""
        row = _row0()
        box = seal(bytes.fromhex(row["recipient_public_hex"]), bytes.fromhex(row["plain_hex"]),
                   bytes.fromhex(row["ephemeral_private_hex"]))
        self.assertEqual(box.hex(), row["box_hex"], "dictation fake: the seal does not reproduce box_hex")

    def test_public_keys_match_vector(self):
        """Catches an X25519 ladder that gives other public keys than the vector's (recipient and ephemeral)."""
        row = _row0()
        self.assertEqual(public_key(bytes.fromhex(row["recipient_private_hex"])).hex(),
                         row["recipient_public_hex"], "dictation fake: recipient public key differs")
        self.assertEqual(public_key(bytes.fromhex(row["ephemeral_private_hex"])).hex(),
                         row["ephemeral_public_hex"], "dictation fake: ephemeral public key differs")


class FakeRefusalTest(unittest.TestCase):
    def fake(self):
        if NODE is None:
            self.skipTest(SKIP_NODE)
        fake = FakeDictationServer(PASSWORD, str(HELPER), NODE)
        fake.start()
        self.addCleanup(fake.stop)
        return fake

    def sign_in(self, base):
        _, body = _call(base, "POST", "/v1/auth/salt", {"username": USER})
        status, body = _call(base, "POST", "/v1/auth/login",
                             {"username": USER, "auth_verifier": _verifier(json.loads(body)["salt"])})
        self.assertEqual(status, 200, "dictation fake: sign-in refused")
        return json.loads(body)["token"]

    def mint(self, base, session, scope="transcribe"):
        future = (datetime.now(timezone.utc) + timedelta(hours=1)).strftime("%Y-%m-%dT%H:%M:%SZ")
        status, body = _call(base, "POST", "/v1/admin/agent-tokens",
                             {"name": "proof-0000abcd", "owner_username": USER, "scope": scope,
                              "expires_at": future}, headers={"Authorization": "Bearer " + session})
        self.assertEqual(status, 201, "dictation fake: agent token mint refused")
        return json.loads(body)["token"]

    def test_submit_without_token_is_401(self):
        """Catches a submit that accepts an upload with no Authorization header.
        Real: whisper-server/.../http/TranscriptionRoutes.kt:47-53 (one plain 401 with the error-only body)."""
        fake = self.fake()
        body, hdr = _multipart(b"RIFF")
        status, reply = _call(fake.base, "POST", "/v1/audio/transcriptions", raw=body, headers=hdr)
        self.assertEqual((status, json.loads(reply)), (401, {"error": "unauthorized"}),
                         "dictation fake: a submit with no token was not refused with 401")
        self.assertEqual(fake.requests, [("POST", "/v1/audio/transcriptions")],
                         "dictation fake: the request log is not one submit")

    def test_wrong_scheme_is_401(self):
        """Catches a submit that accepts a token under another scheme than Bearer.
        Real: TranscriptionRoutes.kt:268-275 (resolveAccount; the scheme check is line 273)."""
        fake = self.fake()
        secret = "live-" + _b64(24)
        fake.agents[1] = {"id": 1, "name": "scheme", "owner": USER, "scope": "transcribe", "exp": None,
                          "secret": secret, "revoked": False}
        body, hdr = _multipart(b"RIFF")
        hdr["Authorization"] = "Bearer " + secret
        status, _ = _call(fake.base, "POST", "/v1/audio/transcriptions", raw=body, headers=hdr)
        self.assertEqual(status, 202, "dictation fake: control, the live token under Bearer was not accepted")
        hdr["Authorization"] = "Basic " + secret
        status, reply = _call(fake.base, "POST", "/v1/audio/transcriptions", raw=body, headers=hdr)
        self.assertEqual((status, json.loads(reply)), (401, {"error": "unauthorized"}),
                         "dictation fake: a live token under the Basic scheme was not refused with 401")

    def test_session_token_may_poll(self):
        """Catches a poll that refuses a live user session token.
        Real: TranscriptionRoutes.kt:151 (the poll reads the token with peek) and :176 (only agent
        tokens skip the poll limit); the session may also submit (:127-143)."""
        fake = self.fake()
        session = self.sign_in(fake.base)
        body, hdr = _multipart(b"RIFF")
        hdr["Authorization"] = "Bearer " + session
        status, _ = _call(fake.base, "POST", "/v1/audio/transcriptions", raw=body, headers=hdr)
        self.assertEqual(status, 202, "dictation fake: a session token was not allowed to submit")
        status, reply = _call(fake.base, "GET", "/v1/jobs/1", headers={"Authorization": "Bearer " + session})
        self.assertEqual((status, json.loads(reply)["status"]), (200, "queued"),
                         "dictation fake: a session token was refused on the poll")

    def test_poll_unknown_job_is_404(self):
        """Catches a poll that answers a job id nobody submitted with anything but 404 unknown or expired.
        Real: TranscriptionRoutes.kt:197-200 (NotFound answers 404) and the text at :31."""
        fake = self.fake()
        agent = self.mint(fake.base, self.sign_in(fake.base))
        status, reply = _call(fake.base, "GET", "/v1/jobs/999", headers={"Authorization": "Bearer " + agent})
        self.assertEqual((status, json.loads(reply)), (404, {"error": "unknown or expired"}),
                         "dictation fake: an unknown job id was not refused with 404")

    def test_empty_file_is_400(self):
        """Catches a submit that accepts an empty file part.
        Real: TranscriptionRoutes.kt:124-126 (line 125 is the body)."""
        fake = self.fake()
        agent = self.mint(fake.base, self.sign_in(fake.base))
        body, hdr = _multipart(b"")
        hdr["Authorization"] = "Bearer " + agent
        status, reply = _call(fake.base, "POST", "/v1/audio/transcriptions", raw=body, headers=hdr)
        self.assertEqual((status, json.loads(reply)), (400, {"error": "the file part is required"}),
                         "dictation fake: an empty file was not refused with 400")

    def test_wrong_path_is_404(self):
        """Catches a fake that serves a path no real route serves. In the lines read (TranscriptionRoutes.kt:40-285)
        the routes are /v1/audio/transcriptions (:47), /v1/jobs/{job_id} (:147) and /health (:238); this path is none."""
        fake = self.fake()
        status, reply = _call(fake.base, "GET", "/v1/sync/pending-sealedx")
        self.assertEqual((status, json.loads(reply)), (404, {"error": "not found"}),
                         "dictation fake: an unknown path was not refused with 404")

    def test_keys_twice_is_409(self):
        """Catches a keys route that stores keys over a keyed account.
        Real: AuthKeysRoute.kt:37 (route) and :66-70 (409 body for an account that already has keys)."""
        fake = self.fake()
        session = self.sign_in(fake.base)
        keys = {"wrapped_dek": _b64(60), "wrapped_box_privkey": _b64(60), "box_pubkey": _b64(32)}
        headers = {"Authorization": "Bearer " + session}
        status, _ = _call(fake.base, "POST", "/v1/auth/keys", keys, headers=headers)
        self.assertEqual(status, 200, "dictation fake: the first keys write was refused")
        status, reply = _call(fake.base, "POST", "/v1/auth/keys", keys, headers=headers)
        self.assertEqual((status, json.loads(reply)),
                         (409, {"error": "conflict", "message": "The account already has keys"}),
                         "dictation fake: a second keys write was not refused with 409")

    def test_wrong_verifier_is_401(self):
        """Catches a login that accepts a wrong verifier, or a malformed one as anything but the 401.
        Real: AuthLoginRoute.kt:74-84 (a verifier that is not base64 of 32 bytes is the same 401)."""
        fake = self.fake()
        self.sign_in(fake.base)
        expected = (401, {"error": "unauthorized", "message": "Invalid username or verifier"})
        for verifier in (_b64(32), _b64(5)):
            status, reply = _call(fake.base, "POST", "/v1/auth/login",
                                  {"username": USER, "auth_verifier": verifier})
            self.assertEqual((status, json.loads(reply)), expected,
                             "dictation fake: a bad verifier was not refused with 401")

    def test_pending_sealed_agent_token_is_403(self):
        """Catches a pending-sealed list that answers an agent token instead of refusing it.
        Real: PendingSealedRoute.kt:20 (an agent token is 403), SyncResponses.kt:13 and :36."""
        fake = self.fake()
        agent = self.mint(fake.base, self.sign_in(fake.base))
        status, reply = _call(fake.base, "GET", "/v1/sync/pending-sealed", headers={"Authorization": "Bearer " + agent})
        self.assertEqual((status, json.loads(reply)["error"]), (403, "forbidden"),
                         "dictation fake: an agent token was not refused with 403 on pending-sealed")

    def test_keys_wrong_base64_length_is_400(self):
        """Catches a keys route that stores a wrapped key of 59 bytes.
        Real: AuthKeysRoute.kt:37-45 (decodeExact on each member, then respondBadRequest at line 45)."""
        fake = self.fake()
        session = self.sign_in(fake.base)
        keys = {"wrapped_dek": _b64(59), "wrapped_box_privkey": _b64(60), "box_pubkey": _b64(32)}
        status, reply = _call(fake.base, "POST", "/v1/auth/keys", keys,
                              headers={"Authorization": "Bearer " + session})
        self.assertEqual((status, json.loads(reply)),
                         (400, {"error": "bad_request", "message": "Invalid request body"}),
                         "dictation fake: a 59-byte wrapped key was not refused with 400")


if __name__ == "__main__":
    unittest.main()
