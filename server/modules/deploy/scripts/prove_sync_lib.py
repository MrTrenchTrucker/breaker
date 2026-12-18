"""Session, transport helpers and result tally for the sync flow proof.

The session keeps every id, token and cursor of one run in memory. Nothing it
holds is printed. Requests go through the shared account helper; a refusal
reason carries HTTP codes and constant words only.
"""

import base64
import os
import re
import secrets
import uuid

import prove_account_lib as lib

SYNC_CHECKS = (
    "sync-push-stored", "sync-push-repeat-noop", "sync-push-lower-refused",
    "sync-push-above-refused", "sync-pull-first-page",
    "sync-second-device-sees-push", "sync-delete-applied",
    "sync-delete-repeat-noop", "sync-refusals", "sync-pull-cursor-walk",
    "sync-full-resync",
)
NOTE_LINE = "NOTE record-text-is-random-test-data-nothing-secret-is-printed"
PAGE_SIZE = 100
WALK_PAGE_CAP = 400
FRAME_MIN = 28
FRAME_MAX = 64
BAD_TEXT = ("\r", "\n", "\x00", "\t")
LIVE_KEYS = {"client_id", "change", "deleted", "key_version", "encrypted", "stored_at"}
TOMB_KEYS = {"client_id", "change", "deleted", "stored_at"}
PAGE_KEYS = {"items", "next", "more"}
CURSOR_ANY = re.compile(r"[0-9]+-[0-9]+(-[0-9]+)?")
CURSOR_TWO = re.compile(r"[0-9]+-[0-9]+")
CURSOR_THREE = re.compile(r"[0-9]+-[0-9]+-[0-9]+")


class Stop(Exception):
    """A FAIL with its reason. Raised by the helpers, turned into a verdict by the runner."""

    def __init__(self, reason):
        super().__init__(reason)
        self.reason = reason


class Tally:
    """One verdict line per check, then the NOTE line and the RESULT line."""

    def __init__(self):
        self.status = {}

    def add(self, number, status, reason=""):
        name = SYNC_CHECKS[number - 1]
        self.status[number] = status
        if status == "PASS":
            print("PASS " + name)
        else:
            print("%s %s: %s" % (status, name, reason))

    def setup_failed(self, reason):
        for number in range(1, len(SYNC_CHECKS) + 1):
            self.add(number, "FAIL", "setup: " + reason)

    def finish(self, allow_skip=()):
        print(NOTE_LINE)
        fails = [n for n, s in self.status.items() if s == "FAIL"]
        passes = [n for n, s in self.status.items() if s == "PASS"]
        skips = sorted(n for n, s in self.status.items() if s == "SKIP")
        if fails or not passes:
            print("RESULT FAIL")
            return 1
        unused = sorted(set(allow_skip) - set(skips))
        if unused:
            print("RESULT INCOMPLETE, --allow-skip names a check that did not skip: "
                  + ", ".join(str(n) for n in unused))
            return 2
        if not skips:
            print("RESULT PASS")
            return 0
        listed = ", ".join(str(n) for n in skips)
        if set(skips) <= set(allow_skip):
            print("RESULT PASS WITH SKIP " + listed)
            return 0
        print("RESULT INCOMPLETE, skipped: " + listed)
        return 2


def clean_password(raw):
    """(value, reason): the password without its surrounding whitespace, or why it cannot be used."""
    value = (raw or "").strip()
    if not value:
        return None, "no password in the environment"
    if any(ch in value for ch in BAD_TEXT):
        return None, "the password holds characters it cannot have"
    return value, ""


def clean_username(raw):
    """A reason when the username cannot be used; empty when it can."""
    if not raw or any(ch in raw for ch in BAD_TEXT + (" ",)):
        return "--username holds characters it cannot have"
    return ""


def clean_base(raw):
    """A reason when the base URL cannot be used; the URL text is never echoed."""
    if not raw:
        return "no base URL given"
    if any(ch.isspace() or ord(ch) < 33 or ord(ch) == 127 for ch in raw):
        return "the base URL holds characters it cannot have"
    if not (raw.startswith("http://") or raw.startswith("https://")):
        return "the base URL is not an http or https URL"
    return ""


def is_int(value):
    return isinstance(value, int) and not isinstance(value, bool)


class Session:
    """Every id, token and cursor of one run. Held in memory only."""

    def __init__(self, base, helper, username, password):
        self.base = base.rstrip("/")
        self.helper = helper
        self.username = username
        self.password = password
        self.tokens = {}
        self.verifier = None
        self.kek_hex = None
        self.version = 0
        self.role = None
        self.account_id = None
        self.a_cursor = None
        self.b_cursor = None
        self.b_cursor2 = None
        self.b_cursor3 = None
        self.id1 = None
        self.id2 = None
        self.id_del = None
        self.unknown = None
        self.never_ids = []
        self.bulk_ids = []

    def call(self, method, path, body=None, token=None):
        """(status, parsed body). A rate-limit answer stops the run at once; it is never retried."""
        status, answer = lib.http(self.base, method, path, body, token)
        if status == 429:
            raise Stop("HTTP 429, not retried")
        return status, answer


def uid():
    return str(uuid.uuid4())


def frame():
    """Standard base64 of random bytes, long enough for the frame check on a keyed account."""
    size = FRAME_MIN + secrets.randbelow(FRAME_MAX - FRAME_MIN + 1)
    return base64.b64encode(os.urandom(size)).decode("ascii")


def expect(status, want, label):
    if status != want:
        raise Stop("%s answered HTTP %d, want %d" % (label, status, want))


def push_body(client_id, key_version, encrypted):
    return {"client_id": client_id, "key_version": key_version, "encrypted": encrypted}


def push(s, token, client_id, key_version, encrypted=None):
    body = push_body(client_id, key_version, frame() if encrypted is None else encrypted)
    return s.call("POST", "/v1/sync", body, token)[0]


def pull(s, token, since=None):
    path = "/v1/transcriptions"
    if since is not None:
        path += "?since=" + str(since)
    return s.call("GET", path, None, token)


def delete(s, token, client_id):
    return s.call("DELETE", "/v1/transcriptions/" + client_id, None, token)[0]


def full_walk(s, token, since=None):
    """Every page from the cursor to the end, following next while more. Raises Stop."""
    pages = []
    for _ in range(WALK_PAGE_CAP):
        status, body = pull(s, token, since)
        expect(status, 200, "pull")
        if not isinstance(body, dict) or not isinstance(body.get("items"), list) or "next" not in body:
            raise Stop("the page members are malformed")
        pages.append(body)
        if body.get("more") is not True:
            return pages
        since = body["next"]
    raise Stop("the walk did not end")


def items_of(pages):
    return [item for page in pages for item in page["items"] if isinstance(item, dict)]


def ids_of(pages):
    return [item.get("client_id") for item in items_of(pages)]


def live_ids(pages):
    return {item.get("client_id") for item in items_of(pages) if item.get("deleted") is False}


def final_next(pages):
    nxt = pages[-1].get("next")
    if not isinstance(nxt, str):
        raise Stop("the final page carried no next cursor")
    return nxt


def _login(s):
    status, answer = s.call("POST", "/v1/auth/login",
                            {"username": s.username, "auth_verifier": s.verifier})
    if status != 200 or not isinstance(answer, dict) or not isinstance(answer.get("token"), str):
        return None, status
    return answer, status


def _setup(s):
    status, body = s.call("POST", "/v1/auth/salt", {"username": s.username})
    if status != 200 or not isinstance(body, dict) or not isinstance(body.get("salt"), str):
        return "salt answered HTTP %d" % status
    kdf = lib.kdf(s.helper, s.password, lib.from_b64(body["salt"]), body.get("kdf_params"))
    s.kek_hex = kdf["kek_hex"]
    s.verifier = lib.to_b64(kdf["verifier_hex"])
    login, status = _login(s)
    if login is None:
        return "login A answered HTTP %d" % status
    s.tokens["A"] = login["token"]
    s.role = login.get("role")
    s.account_id = login.get("account_id")
    s.version = login.get("key_version")
    if not is_int(s.account_id):
        return "login answer carried no account id"
    if not is_int(s.version):
        return "login answer carried no key version"
    if s.version == 0:
        box = lib.bootstrap(s.helper, s.kek_hex)
        status, answer = s.call("POST", "/v1/auth/keys", {
            "wrapped_dek": lib.to_b64(box["wrapped_dek"]),
            "wrapped_box_privkey": lib.to_b64(box["wrapped_box_privkey"]),
            "box_pubkey": lib.to_b64(box["box_pubkey"]),
        }, s.tokens["A"])
        if status != 200:
            return "key bootstrap answered HTTP %d" % status
        version = answer.get("key_version") if isinstance(answer, dict) else None
        if not is_int(version) or version < 1:
            return "key bootstrap did not raise the version"
        s.version = version
    for who in ("B", "C"):
        login, status = _login(s)
        if login is None:
            return "login %s answered HTTP %d" % (who, status)
        s.tokens[who] = login["token"]
    s.a_cursor = final_next(full_walk(s, s.tokens["A"]))
    s.b_cursor = final_next(full_walk(s, s.tokens["B"]))
    return None


def setup(s):
    """Sign in the devices and take the baselines. Returns a reason, or None when all is ready."""
    try:
        return _setup(s)
    except Stop as stop:
        return stop.reason
    except Exception as exc:
        return "error: " + type(exc).__name__
