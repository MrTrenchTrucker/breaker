"""Helper library for the refusals end-to-end proof script.

Standard library only. The entry script implements the checks itself and imports this
file for the wire, token, port and output helpers. The Kotlin constant reader lives in
prove_refusals_source.py and is re-exported here; the check 7 dictation helpers live in
prove_refusals_job.py. No token, key, password or transcript text is ever printed here:
pass secret values to the request helpers and print nothing that carries them. Secret
material travels as standard padded base64; hex stays inside the library.
"""

import base64
import json
import os
import socket
import sys
import urllib.error
import urllib.parse
import urllib.request

from prove_refusals_source import (  # noqa: F401 (re-exported for the entry script and the tests)
    _read_int_constant, read_rate_limits,
)

DEFAULT_TIMEOUT_SECONDS = 30
INTERNAL_PORT_KEYS = ('BREAKER_SYNC_API_PORT', 'BREAKER_SYNC_API_INTERNAL_PORT',
                      'BREAKER_WHISPER_PORT', 'BREAKER_WEB_FE_PORT',
                      'BREAKER_TRAINING_PORT')
PORT_TIMEOUT_SECONDS = 3


class HttpResponse(object):
    """One HTTP exchange: status, headers and body, or a connection error."""

    def __init__(self, status, headers, body, error=None):
        self.status = status
        self.headers = headers
        self.body = body
        self.error = error


def http_request(method, url, body=None, headers=None, timeout=DEFAULT_TIMEOUT_SECONDS):
    """One request; returns an HttpResponse. Never prints anything. A dict body is sent
    as JSON; bytes are sent as-is (multipart). An HTTP error status is returned, not
    raised. A connection, URL or header failure yields status None and the exception
    class name in error, never the exception text: a bad header can carry a secret.
    """
    hdrs = dict(headers or {})
    data = None
    if body is not None:
        if isinstance(body, (bytes, bytearray)):
            data = bytes(body)
        else:
            data = json.dumps(body).encode("utf-8")
            hdrs.setdefault("content-type", "application/json")
    try:
        req = urllib.request.Request(url, method=method.upper(), data=data, headers=hdrs)
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return HttpResponse(resp.status, dict(resp.headers),
                                resp.read().decode("utf-8", "replace"))
    except urllib.error.HTTPError as err:
        raw = err.read()
        return HttpResponse(err.code, dict(err.headers or {}),
                            raw.decode("utf-8", "replace"))
    except (urllib.error.URLError, OSError, ValueError) as err:
        return HttpResponse(None, {}, "", type(err).__name__)


def bearer_headers(token):
    """Build the Authorization header dict carrying a Bearer token."""
    return {"Authorization": "Bearer " + token}


def hex_to_b64(hex_text):
    """Hex inside the library, base64 on the wire."""
    return base64.b64encode(bytes.fromhex(hex_text)).decode("ascii")


def build_multipart(boundary, filename, file_bytes):
    """Build a multipart/form-data body with one file part and its content-type value."""
    head = ("--" + boundary + "\r\n"
            + 'Content-Disposition: form-data; name="file"; filename="' + filename + '"\r\n'
            + "Content-Type: application/octet-stream\r\n\r\n").encode("utf-8")
    tail = ("\r\n--" + boundary + "--\r\n").encode("utf-8")
    return head + bytes(file_bytes) + tail, "multipart/form-data; boundary=" + boundary


def retry_after_seconds(headers):
    """Read the Retry-After header (whole seconds), or None when absent."""
    for name, value in (headers or {}).items():
        if name.lower() == "retry-after":
            try:
                return int(value)
            except (TypeError, ValueError):
                return None
    return None


def read_env_file(path):
    """KEY=value lines of the stack env file; comments and blanks ignored."""
    values = {}
    with open(path, "r", encoding="utf-8", errors="replace") as handle:
        for line in handle:
            line = line.strip()
            if line and not line.startswith("#") and "=" in line:
                key, _, value = line.partition("=")
                values[key.strip()] = value.strip()
    return values


def internal_ports(env_file):
    """Numeric internal ports of the env file, in the fixed key order."""
    if not env_file:
        return []
    values = read_env_file(env_file)
    return [int(values[name]) for name in INTERNAL_PORT_KEYS
            if values.get(name, "").isdigit()]


def published_endpoint(base_url):
    """(host, port) of the published port, or (None, None) when it cannot be reached.
    The positive control for check 6: the host must reach an open port before "all
    internal ports silent" means anything.
    """
    try:
        parsed = urllib.parse.urlsplit(base_url)
        host, port = parsed.hostname, parsed.port
    except ValueError:
        return None, None
    if not host or not port:
        return None, None
    try:
        socket.create_connection((host, port), timeout=PORT_TIMEOUT_SECONDS).close()
        return host, port
    except OSError:
        return None, None


class Tally(object):
    """Check counters matching the shell proof-script output convention."""

    def __init__(self):
        self.passes = 0
        self.fails = 0
        self.skipped = []

    def pass_(self, name):
        print("PASS " + name)
        self.passes += 1

    def fail(self, name):
        print("FAIL " + name)
        self.fails += 1

    def skip(self, name, reason):
        print("SKIP " + name + ": " + reason)
        self.skipped.append(name)

    def finish(self, allow_skip=()):
        """Print the RESULT line and return the exit code. FAIL wins over everything (exit 1).
        A skipped check is never a PASS: unless every skip is named in allow_skip the run is
        RESULT INCOMPLETE (exit 2). Naming a check that did not skip is refused (exit 2).
        """
        if self.fails > 0:
            print("RESULT FAIL %d check(s) failed" % self.fails)
            return 1
        if self.passes == 0:
            print("RESULT FAIL no check passed (%d skipped)" % len(self.skipped))
            return 1
        skipped = sorted(int(name.split()[1]) for name in self.skipped)
        unused = sorted(set(allow_skip) - set(skipped))
        if unused:
            print("RESULT INCOMPLETE, --allow-skip names a check that did not skip: "
                  + ", ".join(str(n) for n in unused))
            return 2
        if not skipped:
            print("RESULT PASS")
            return 0
        listed = ", ".join(str(n) for n in skipped)
        if set(skipped) <= set(allow_skip):
            print("RESULT PASS WITH SKIP " + listed)
            return 0
        print("RESULT INCOMPLETE, skipped: " + listed)
        return 2


TALLY = Tally()


def pass_(name):
    TALLY.pass_(name)


def fail(name):
    TALLY.fail(name)


def skip(name, reason):
    TALLY.skip(name, reason)


def finish(allow_skip=()):
    return TALLY.finish(allow_skip)


def prepare_tokens():
    """User and agent tokens for checks 2, 3 and 7, stripped; never printed, never hard-coded.
    A missing variable makes each check that needs it FAIL and name it.
    """
    return (_stripped_token('PROVE_USER_TOKEN'), _stripped_token('PROVE_AGENT_TOKEN'))


def _stripped_token(name):
    return (os.environ.get(name) or '').strip() or None


def is_json_object(text):
    """True when the text parses as a JSON object."""
    try:
        return isinstance(json.loads(text), dict)
    except (ValueError, TypeError):
        return False


def run_guarded(entry):
    """Run the entry point. An unexpected error prints one line with the exception class
    name and nothing else (no text, no traceback), then RESULT FAIL, and returns 1.
    """
    try:
        return entry()
    except Exception as err:
        print("FAIL run: unexpected error " + type(err).__name__)
        print("RESULT FAIL")
        return 1


if __name__ == "__main__":
    sys.exit(2)
