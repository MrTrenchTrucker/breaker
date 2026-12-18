"""sync_fake_client.py - the wire helpers and the case base of the fake's tests.

call() is one loopback HTTP request. The other helpers sign in, bootstrap the
keys, push, pull and walk the pages. ServerCase starts one fake per test and
stops it at cleanup. Nothing here is a test; the rule and reach files import it.
"""

import base64
import json
import os
import random
import unittest
import urllib.error
import urllib.request
import uuid

from sync_fake import FakeSyncServer

CHECK_NAMES = (
    "sync-push-stored", "sync-push-repeat-noop", "sync-push-lower-refused",
    "sync-push-above-refused", "sync-pull-first-page",
    "sync-second-device-sees-push", "sync-delete-applied",
    "sync-delete-repeat-noop", "sync-refusals", "sync-pull-cursor-walk",
    "sync-full-resync",
)
LIVE_KEYS = {"client_id", "change", "deleted", "key_version", "encrypted", "stored_at"}
TOMB_KEYS = {"client_id", "change", "deleted", "stored_at"}
LOGIN_KEYS = {"token", "role", "wrapped_dek", "wrapped_box_privkey", "box_pubkey",
              "key_version", "prev_wrapped_dek", "reset_at", "rekeyed_at", "account_id"}
KDF = {"memory_kib": 65536, "iterations": 3, "parallelism": 1}


def _parse(raw):
    if not raw:
        return None
    try:
        return json.loads(raw.decode("utf-8"))
    except ValueError:
        return raw.decode("utf-8", "replace")


def call(base, method, path, body=None, token=None):
    """One HTTP call; returns (status, parsed body or None, response headers)."""
    data = None if body is None else json.dumps(body).encode("utf-8")
    req = urllib.request.Request(base + path, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            return resp.status, _parse(resp.read()), resp.headers
    except urllib.error.HTTPError as err:
        return err.code, _parse(err.read()), err.headers


def b64(size):
    return base64.b64encode(os.urandom(size)).decode("ascii")


def frame():
    """A canonical frame: standard base64 of random bytes, long enough for the frame check."""
    return b64(random.randint(28, 64))


def uid():
    return str(uuid.uuid4())


def signin(base, verifier, username="probe"):
    """Salt, then login. Returns the login answer; raises on a refusal."""
    call(base, "POST", "/v1/auth/salt", {"username": username})
    status, body, _ = call(base, "POST", "/v1/auth/login",
                           {"username": username, "auth_verifier": verifier})
    if status != 200:
        raise AssertionError("login answered %d" % status)
    return body


def keyed(base, verifier):
    """Sign in and bootstrap the keys. Returns the login answer."""
    body = signin(base, verifier)
    status, _, _ = call(base, "POST", "/v1/auth/keys", {
        "wrapped_dek": b64(60), "wrapped_box_privkey": b64(60),
        "box_pubkey": b64(32)}, token=body["token"])
    if status != 200:
        raise AssertionError("keys answered %d" % status)
    return body


def push(base, token, client_id, key_version=1, encrypted=None):
    body = {"client_id": client_id, "key_version": key_version,
            "encrypted": frame() if encrypted is None else encrypted}
    return call(base, "POST", "/v1/sync", body, token=token)[0]


def pull(base, token, since=None):
    path = "/v1/transcriptions"
    if since is not None:
        path += "?since=" + since
    return call(base, "GET", path, token=token)


def walk(base, token, since=None):
    """Follow next while more is true. Returns the page bodies in order."""
    pages = []
    for _ in range(400):
        status, body, _ = pull(base, token, since)
        if status != 200:
            raise AssertionError("pull answered %d" % status)
        pages.append(body)
        if not body["more"]:
            return pages
        since = body["next"]
    raise AssertionError("the walk did not end")


def ids_of(pages):
    return [item["client_id"] for page in pages for item in page["items"]]


def acct_of(login):
    if "account_id" not in login:
        raise AssertionError("the login answer has no account_id")
    return login["account_id"]


def items_by_id(page):
    return {item["client_id"]: item for item in page["items"]}


def register_body(username, verifier=None):
    verifier = verifier or b64(32)
    body = {"username": username, "salt": b64(16), "kdf_params": dict(KDF),
            "kdf_version": 1, "auth_verifier": verifier}
    return body, verifier


class ServerCase(unittest.TestCase):
    def make(self, break_check=None, **knobs):
        server = FakeSyncServer(break_check=break_check, **knobs)
        self.addCleanup(server.stop)
        return server, server.start()

    def agent(self):
        import sync_fake_core
        return getattr(sync_fake_core, "AGENT_TOKEN", "agent-token-not-exported")
