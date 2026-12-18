"""sync_fake_handler.py - the fake's HTTP plumbing and route table.

One request in, one answer out. The body is parsed as JSON (None when it is not
one), each request is logged by method and path only, the route table picks a
method, and the answer is written as JSON. The user-session gate (401 for no or
an unknown token, 403 for the agent token) and the admin gate live here. The
route methods are mixed in from the route modules.
"""

import json
from http.server import BaseHTTPRequestHandler

from sync_fake_admin_routes import AdminRoutes
from sync_fake_auth_routes import AuthRoutes
from sync_fake_sync_routes import SyncRoutes


def _parse_json(raw):
    if not raw:
        return None
    try:
        return json.loads(raw.decode("utf-8"))
    except (UnicodeDecodeError, ValueError):
        return None


class FakeSyncHandler(AuthRoutes, AdminRoutes, SyncRoutes, BaseHTTPRequestHandler):
    """One request in, one answer out. `state` is the FakeSyncServer."""

    state = None
    server_version = "SyncFake/1.0"

    def log_message(self, fmt, *args):
        pass

    def do_GET(self):
        self._dispatch("GET")

    def do_POST(self):
        self._dispatch("POST")

    def do_PUT(self):
        self._dispatch("PUT")

    def do_DELETE(self):
        self._dispatch("DELETE")

    def _dispatch(self, method):
        path, _, query = self.path.partition("?")
        length = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(length) if length > 0 else b""
        body = _parse_json(raw)
        with self.state.lock:
            self.state.requests.append((method, path))
            self.state.request_log.append((method, path, self._ordinal()))
        route = self._route(method, path)
        if route is None:
            self._send(404, {"error": "not_found"})
            return
        route(path, query, body)

    def _route(self, method, path):
        table = {
            ("POST", "/v1/auth/salt"): self._salt,
            ("POST", "/v1/auth/login"): self._login,
            ("POST", "/v1/auth/keys"): self._keys,
            ("POST", "/v1/auth/register"): self._register,
            ("GET", "/v1/admin/registration-open"): self._get_switch,
            ("PUT", "/v1/admin/registration-open"): self._put_switch,
            ("POST", "/v1/sync"): self._push,
            ("GET", "/v1/transcriptions"): self._pull,
        }
        if (method, path) in table:
            return table[(method, path)]
        if method == "DELETE" and path.startswith("/v1/transcriptions/"):
            return self._delete
        return None

    def _send(self, status, obj=None, headers=None):
        out = b"" if obj is None else json.dumps(obj).encode("utf-8")
        self.send_response(status)
        for name, value in (headers or {}).items():
            self.send_header(name, value)
        if out:
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(out)))
        self.end_headers()
        if out:
            self.wfile.write(out)

    def _bearer(self):
        auth = self.headers.get("Authorization", "")
        return auth[7:].strip() if auth.startswith("Bearer ") else ""

    def _ordinal(self):
        """The login ordinal of the session that made this request; 0 for none."""
        found = self.state.session_for(self._bearer())
        if found is None or found["agent"]:
            return 0
        return found["ordinal"]

    def _session(self):
        """The account of a user session. Refuses with 401 or 403 and returns None."""
        found = self.state.session_for(self._bearer())
        if found is None:
            self._send(401, {"error": "unauthorized", "message": "Invalid or missing token"})
            return None
        if found["agent"]:
            self._send(403, {"error": "forbidden", "message": "Agent token refused"})
            return None
        return found["account"]

    def _admin(self):
        """True for an admin session or the admin-scoped agent token. Otherwise refuses."""
        found = self.state.session_for(self._bearer())
        if found is None:
            self._send(401, {"error": "unauthorized", "message": "Invalid or missing token"})
            return False
        if found["agent"] or found["account"]["role"] == "admin":
            return True
        self._send(403, {"error": "forbidden", "message": "Admin role required"})
        return False

    @staticmethod
    def _exact_keys(obj, required, tolerated=()):
        if not isinstance(obj, dict):
            return False
        keys = set(obj)
        return set(required) <= keys <= set(required) | set(tolerated)

    @staticmethod
    def _query(query):
        params = {}
        for part in query.split("&"):
            if part:
                key, _, value = part.partition("=")
                params[key] = value
        return params
