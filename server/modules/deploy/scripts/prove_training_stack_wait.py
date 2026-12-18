"""The job poll of the training stack proof: the ride-out of the answers a busy server gives.

The real server answers 503 when a store call fails (TrainingRoutes.kt) and 429 with Retry-After
in whole seconds when the account's read budget is spent (RateLimits.kt READ(120)). The poll waits
out 429, 503 and a dropped request until its deadline, honours Retry-After in whole seconds capped
by RETRY_AFTER_CAP_S, and keeps another non-200 as unreadable at once. Standard library only.
"""

import json
import time

RETRY_AFTER_CAP_S = 10  # the whole seconds of a Retry-After the poll sleeps, however large the header is
RETRY_AFTER_DEFAULT_S = 1  # the wait for an absent, negative, fractional or garbage Retry-After, in seconds
RIDE_OUT = (429, 503)  # the answers a busy server gives: the poll waits and reads again
DROPPED = 0  # the marker of a request the server never answered; no HTTP status is 0


def _parse(raw):
    try:
        return json.loads(raw)
    except ValueError:
        return None


def _retry_after(headers, interval):
    """The seconds to wait before the next read: the Retry-After header in whole seconds capped by
    RETRY_AFTER_CAP_S, and RETRY_AFTER_DEFAULT_S when the header is absent, negative, fractional or
    garbage, however large the poll interval is."""
    try:
        seconds = int(headers.get("retry-after", ""))
    except ValueError:
        return RETRY_AFTER_DEFAULT_S
    if seconds < 0:
        return RETRY_AFTER_DEFAULT_S
    return min(seconds, RETRY_AFTER_CAP_S)


def unreadable_reason(detail):
    """The FAIL reason of a poll that could not read the job: the last ride-out status when there is one."""
    if detail is None:
        return "the job status could not be read"
    return "the job status could not be read: %d" % detail


def wait_job(net, ctx, jid):
    """Poll the job until it is done or failed. Returns (state, failure): state is None when time is
    up, 'unreadable' when the answer cannot be read, 'unknown' for a state outside the contract, and
    failure names the job's failure or, when the poll ends unreadable on a deadline, the last
    ride-out status it saw. A 429, a 503 or a dropped request is ridden out until the deadline."""
    deadline = time.monotonic() + ctx["timeout"]
    last = None
    while True:
        try:
            code, headers, raw = net.request("GET", "/v1/training/jobs/" + jid, ctx["user"])
        except Exception:  # a dropped request: the poll waits and reads again
            code, headers, raw = DROPPED, {}, b""
        if code in RIDE_OUT or code == DROPPED:
            if code in RIDE_OUT:
                last = code
            time_left = deadline - time.monotonic()
            if time_left <= 0:
                return "unreadable", last
            time.sleep(min(_retry_after(headers, ctx["interval"]), time_left))  # the sleep never runs past the deadline
            continue
        body = _parse(raw)
        if code != 200 or not isinstance(body, dict):
            return "unreadable", None
        state = body.get("state")
        if state in ("done", "failed"):
            return state, body.get("failure")
        if state not in ("queued", "running"):
            return "unknown", None
        time_left = deadline - time.monotonic()
        if time_left <= 0:
            return None, None
        time.sleep(min(ctx["interval"], time_left))  # the sleep never runs past the deadline
