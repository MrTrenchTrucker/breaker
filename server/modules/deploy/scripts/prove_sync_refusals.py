"""Check nine: the refusal cases, then the second-account isolation sub-check.

Each case names the status the contract requires. The isolation sub-check needs
an admin session. It opens the registration switch only when it is shut, registers
one account, and restores the switch in a finally block when it changed it.
"""

import secrets

import prove_account_lib as lib
import prove_sync_lib as sl
from prove_sync_lib import Stop, delete, expect, frame, live_ids, pull, push, push_body, uid

SWITCH = "/v1/admin/registration-open"
ISOLATION_SKIP = "second-account isolation not run: "


def _extra_member_body(s):
    body = push_body(uid(), s.version, frame())
    body["extra"] = "x"
    return body


def _string_version_body(s):
    return push_body(uid(), str(s.version), frame())


def cases(s):
    """(label, call returning the status, wanted status)."""
    short_id = uid()
    return (
        ("delete 35-char id", lambda: delete(s, s.tokens["A"], short_id[:35]), 400),
        ("delete 37-char id", lambda: delete(s, s.tokens["A"], short_id + "a"), 400),
        ("push without Bearer", lambda: push(s, None, uid(), s.version), 401),
        ("push with a random token", lambda: push(s, secrets.token_urlsafe(32), uid(), s.version), 401),
        ("pull without Bearer", lambda: pull(s, None)[0], 401),
        ("since garbage", lambda: pull(s, s.tokens["A"], "garbage")[0], 400),
        ("since bare number", lambda: pull(s, s.tokens["A"], 0)[0], 400),
        ("since of another account", lambda: pull(s, s.tokens["A"], "%d-0" % (s.account_id + 1))[0], 400),
        ("push with empty encrypted", lambda: push(s, s.tokens["A"], uid(), s.version, ""), 400),
        ("push with A*== encrypted", lambda: push(s, s.tokens["A"], uid(), s.version, "A*=="), 400),
        ("push AA== at the account version", lambda: push(s, s.tokens["A"], uid(), s.version, "AA=="), 400),
        ("push with an extra member", lambda: s.call("POST", "/v1/sync", _extra_member_body(s),
                                                     s.tokens["A"])[0], 400),
        ("push with key_version as a string", lambda: s.call("POST", "/v1/sync", _string_version_body(s),
                                                             s.tokens["A"])[0], 400),
    )


def run_cases(s):
    for label, call, want in cases(s):
        expect(call(), want, label)


def restore_switch(s, was):
    status, body = s.call("PUT", SWITCH, {"enabled": was}, s.tokens["A"])
    if status != 200 or not isinstance(body, dict) or body.get("enabled") is not was:
        raise Stop("the registration switch could not be restored (HTTP %d); "
                   "the stack may be left open for registration" % status)


def isolate(s):
    """Register one account, sign it in, and prove it sees none of the probe account's records."""
    name = "sync-iso-" + secrets.token_hex(4)
    verifier = lib.to_b64(secrets.token_hex(32))
    status, _ = s.call("POST", "/v1/auth/register", {
        "username": name, "salt": lib.to_b64(lib.new_salt()),
        "kdf_params": dict(lib.KDF_PARAMS), "kdf_version": lib.KDF_VERSION,
        "auth_verifier": verifier})
    expect(status, 201, "register")
    status, answer = s.call("POST", "/v1/auth/login", {"username": name, "auth_verifier": verifier})
    if status != 200 or not isinstance(answer, dict) or not isinstance(answer.get("token"), str):
        raise Stop("the second account sign-in answered HTTP %d, want 200" % status)
    other = answer["token"]
    status, page = pull(s, other)
    expect(status, 200, "the second account pull")
    if not isinstance(page, dict) or page.get("items") != []:
        raise Stop("the second account sees records it must not see")
    expect(delete(s, other, s.id1), 204, "the second account delete")
    if s.id1 not in live_ids(sl.full_walk(s, s.tokens["A"])):
        raise Stop("the probe account lost a live record to the other account")


def check_9(s):
    run_cases(s)
    if s.role != "admin":
        return ("SKIP", ISOLATION_SKIP + "the account is not an admin; the refusal cases passed")
    status, body = s.call("GET", SWITCH, None, s.tokens["A"])
    if status != 200 or not isinstance(body, dict) or not isinstance(body.get("enabled"), bool):
        return ("SKIP", ISOLATION_SKIP + "the registration switch refused (HTTP %d); "
                "the refusal cases passed" % status)
    was = body["enabled"]
    changed = False
    try:
        if not was:
            status, body = s.call("PUT", SWITCH, {"enabled": True}, s.tokens["A"])
            if status != 200:
                return ("SKIP", ISOLATION_SKIP + "could not open registration (HTTP %d); "
                        "the refusal cases passed" % status)
            changed = True
            if not isinstance(body, dict) or body.get("enabled") is not True:
                raise Stop("the registration switch did not read back open")
        isolate(s)
    finally:
        if changed:
            restore_switch(s, was)
    return None
