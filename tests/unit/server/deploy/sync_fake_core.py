"""sync_fake_core.py - state, constants and shape helpers of the fake sync server.

FakeSyncServer holds one world per instance: the accounts (the pre-created
probe account and any registered ones), the sessions, the rows and the change
counter. The routes live in sync_fake_auth_routes.py, sync_fake_admin_routes.py
and sync_fake_sync_routes.py, and sync_fake_handler.py mixes them into one
handler. The server runs in this process on 127.0.0.1 with an ephemeral port
and a daemon thread. Tokens, ids, salts and wrapped blobs are random per import
or per call. The probe account's verifier is fixed at construction, and a login with
any other verifier is refused. Tombstones are kept for the life of the server; the fake
never answers 410 Gone and never purges tombstones as the real server does (not modelled).
"""

import base64
import os
import re
import secrets
import threading
from http.server import ThreadingHTTPServer

SYNC_CHECKS = (
    "sync-push-stored", "sync-push-repeat-noop", "sync-push-lower-refused",
    "sync-push-above-refused", "sync-pull-first-page",
    "sync-second-device-sees-push", "sync-delete-applied",
    "sync-delete-repeat-noop", "sync-refusals", "sync-pull-cursor-walk",
    "sync-full-resync",
)
PAGE_SIZE = 100
KDF_PARAMS = {"memory_kib": 65536, "iterations": 3, "parallelism": 1}
KDF_VERSION = 1
PROBE_SALT_B64 = base64.b64encode(os.urandom(16)).decode("ascii")
PROBE_VERIFIER_B64 = base64.b64encode(os.urandom(32)).decode("ascii")
AGENT_TOKEN = secrets.token_urlsafe(32)
RETRY_AFTER_SECONDS = "60"
KEPT_BREAK = "sync-push-refused-kept"
UUID_RE = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
LISTING_RE = re.compile(r"([0-9]{1,19})-([0-9]{1,19})-([0-9]{1,19})")
INCREMENTAL_RE = re.compile(r"([0-9]{1,19})-([0-9]{1,19})")
USERNAME_RE = re.compile(r"[a-zA-Z0-9._-]{1,64}")


def random_b64(size):
    return base64.b64encode(os.urandom(size)).decode("ascii")


def is_canonical_uuid(text):
    """Lowercase hexadecimal in the 8-4-4-4-12 layout, with hyphens."""
    return isinstance(text, str) and UUID_RE.fullmatch(text) is not None


def decoded_length(text):
    """Decoded size of a canonical standard base64 text, or None when it is not one."""
    if not isinstance(text, str) or not text:
        return None
    try:
        raw = base64.b64decode(text, validate=True)
    except ValueError:
        return None
    if base64.b64encode(raw).decode("ascii") != text:
        return None
    return len(raw)


def is_standard_base64(text):
    return decoded_length(text) is not None


class FakeSyncServer:
    """One fake sync server. start() returns the base URL; stop() ends it.

    break_check is None, one name from SYNC_CHECKS or KEPT_BREAK. Each named break moves
    only the answer of its own check; the route modules say which answer.
    probe_verifier is the standard base64 verifier of 32 bytes the probe account
    signs in with; None takes PROBE_VERIFIER_B64.
    """

    def __init__(self, break_check=None, key_version=0, admin=True,
                 registration_open=False, rate_limit=None, fail_restore=False,
                 probe_verifier=None):
        if break_check is not None and break_check not in SYNC_CHECKS + (KEPT_BREAK,):
            raise ValueError("break_check must be None, one of SYNC_CHECKS or KEPT_BREAK")
        if probe_verifier is None:
            probe_verifier = PROBE_VERIFIER_B64
        if decoded_length(probe_verifier) != 32:
            raise ValueError("probe_verifier must be standard base64 of 32 bytes")
        self.probe_verifier = probe_verifier
        self.break_check = break_check
        self.admin = admin
        self.registration_open = registration_open
        self.rate_limit = rate_limit
        self.fail_restore = fail_restore
        self.requests = []
        self.accounts = {}
        self.sessions = {AGENT_TOKEN: {"account": None, "agent": True, "ordinal": 0}}
        self.change = 0
        self.switch_writes = 0
        self.request_log = []
        self.logins = 0
        self.stored_once = False
        self.a_accepted = False
        self.first_page_fired = False
        self.second_fired = False
        self.next_account_id = secrets.randbelow(900000) + 100000
        self.lock = threading.RLock()
        self.server = None
        self.thread = None
        self.new_account("probe", "admin" if admin else "user", PROBE_SALT_B64,
                         dict(KDF_PARAMS), self.probe_verifier, key_version)

    def new_account(self, username, role, salt_b64, kdf_params, verifier_b64,
                    key_version=0):
        """Create an account. A key_version of 1 or more starts it already keyed."""
        with self.lock:
            account = {"username": username, "account_id": self.next_account_id,
                       "role": role, "salt": salt_b64, "kdf_params": kdf_params,
                       "verifier": verifier_b64, "key_version": 0, "keys": None,
                       "sessions": [], "rows": [], "pushes": 0}
            self.next_account_id += 1
            if key_version >= 1:
                account["keys"] = {"wrapped_dek": random_b64(60),
                                   "wrapped_box_privkey": random_b64(60),
                                   "box_pubkey": random_b64(32)}
                account["key_version"] = key_version
            self.accounts[username.lower()] = account
            return account

    def find_account(self, username):
        with self.lock:
            return self.accounts.get(username.lower())

    def session_for(self, token):
        with self.lock:
            return self.sessions.get(token)

    def issue_session(self, account):
        token = secrets.token_urlsafe(32)
        with self.lock:
            self.logins += 1
            self.sessions[token] = {"account": account, "agent": False,
                                    "ordinal": self.logins}
            account["sessions"].append(token)
        return token

    def next_change(self):
        with self.lock:
            self.change += 1
            return self.change

    def start(self):
        from sync_fake_handler import FakeSyncHandler
        handler = type("BoundFakeSyncHandler", (FakeSyncHandler,), {"state": self})
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), handler)
        self.server.daemon_threads = True
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        return "http://127.0.0.1:%d" % self.server.server_address[1]

    def stop(self):
        if self.server is not None:
            self.server.shutdown()
            self.server.server_close()
        if self.thread is not None:
            self.thread.join(timeout=10)
