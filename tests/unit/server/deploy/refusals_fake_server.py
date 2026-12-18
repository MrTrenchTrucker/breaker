"""The strict refusals fake server: bounded thread-per-request, break switches.

A stdlib http.server on 127.0.0.1 on an ephemeral port; every call bounded by a
timeout. Session routes answer 401 (fixed body) for a missing or unknown token and 403
(fixed body) for an agent token; whisper routes answer 401 with the error-only body and
refuse an upload without a file part with 400; the admin route answers 401 first, then
403, then 404 for a name that is not the fake account; login enforces the per-address
cap of the code constant and over the cap answers 429 with Retry-After, an unknown
username never locking; every /internal/ path answers 404. The job routes live in
refusals_fake_jobs.py. The fake mints a session token on a successful login and mints
agent tokens dynamically; no token is printed or logged. Break switches (env vars read at
construction, value "1") turn exactly one shape into its broken twin; the fake records
every received request, counts connections, appends one log line per request when
LOGS_FILE is set (a job poll also gets its proxy access line), reads internal ports from
ENV_FILE, and with BREAK_INTERNAL_PORT_OPEN
opens one listener on an internal port.
"""
import datetime, http.server, json, os, socket, threading, urllib.error, urllib.request

from refusals_fake_core import (
    ADMIN_401_BODY, ADMIN_403_BODY, ADMIN_UNKNOWN_404_BODY, AGENT_403_BODY, BAD_REQUEST_BODY,
    BREAK_NAMES, FAKE_USERNAME, FAKE_VERIFIER, FORWARDER_TEXT, FakeState, internal_ports,
    is_admin, LOGIN_401_BODY, MAX_RETRY_AFTER_SECONDS, NOT_FOUND_BODY, PAIR_LOCK_423_BODY,
    LOGIN_WINDOW_S, POLLS_BEFORE_DONE, RATE_LIMIT_429_BODY, SESSION_401_BODY, WHISPER_401_BODY,
)
from refusals_fake_jobs import JobRoutes


class Handler(JobRoutes, http.server.BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'
    request_body = None
    def log_request(self, code='-', size='-'):
        pass
    def log_line(self, method, path, status, size):
        # One line per request: method, path without the query, status, size. The body,
        # the headers and the query never enter the log line.
        logs_file = self.server.logs_file
        if not logs_file:
            return
        with self.server.state.lock:
            with open(logs_file, 'a', encoding='ascii') as handle:
                handle.write('%s %s %d %d\n' % (method, path.split('?', 1)[0], status, size))
                if path.startswith('/v1/jobs/'):
                    # A job poll also gets the proxy access line the check reads: remote
                    # address, time, the quoted request, status and size, in that order.
                    stamp = datetime.datetime.now(datetime.timezone.utc).isoformat(timespec='seconds')
                    handle.write('%s [%s] "%s %s" %d %d\n' % (self.client_address[0], stamp, method,
                                                              path.split('?', 1)[0], status, size))
    def reply(self, status, body, retry_after=None):
        data = body.encode('ascii')
        # Record and log before the response goes out: a reader that saw the response also
        # sees the log line, with no race.
        self.server.state.record(self.command, self.path,
                                 self.headers.get('Authorization'), self.request_body)
        self.log_line(self.command, self.path, status, len(data))
        self.send_response(status)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(data)))
        if retry_after is not None:
            self.send_header('Retry-After', str(retry_after))
        self.end_headers()
        self.wfile.write(data)
    def bearer(self):
        header = self.headers.get('Authorization')
        if header is None:
            return None
        sep = header.find(' ')
        if sep <= 0 or header[:sep].lower() != 'bearer':
            return None
        token = header[sep + 1:]
        return token if token and not any(ch.isspace() for ch in token) else None
    def resolve_or_none(self):
        return self.server.state.resolve(self.bearer())
    def do_GET(self):
        path = self.path.split('?', 1)[0]
        if path.startswith('/internal/'):
            if self.server.breaks['BREAK_INTERNAL_FORWARD_200']:
                return self.reply(200, '{"forwarded":"internal"}')
            return self.reply(404, '')
        if path in ('/v1/auth/devices', '/v1/transcriptions'):
            entry = self.resolve_or_none()
            if entry is None:
                if self.server.breaks['BREAK_SYNC_NO_TOKEN_200']:
                    return self.reply(200, '{"devices":[]}')
                return self.reply(401, SESSION_401_BODY)
            if entry['kind'] != 'session':
                if self.server.breaks['BREAK_AGENT_ON_USER_200']:
                    return self.reply(200, '{"devices":[]}')
                return self.reply(403, AGENT_403_BODY)
            return self.reply(200, '{"devices":[]}')
        if path.startswith('/v1/jobs/'):
            return self.do_job_poll(path)
        return self.reply(404, NOT_FOUND_BODY)
    def do_POST(self):
        path = self.path.split('?', 1)[0]
        length = int(self.headers.get('Content-Length') or 0)
        body = self.rfile.read(length) if length else b''
        self.request_body = body.decode('ascii', 'replace') if body else None
        if path.startswith('/internal/'):
            if self.server.breaks['BREAK_INTERNAL_FORWARD_200']:
                return self.reply(200, '{"forwarded":"internal"}')
            return self.reply(404, '')
        if path == '/v1/auth/login':
            return self.do_login(body)
        if path == '/v1/audio/transcriptions':
            return self.do_whisper_upload(body)
        if path == '/v1/admin/reset-account':
            return self.do_admin_reset()
        return self.reply(404, NOT_FOUND_BODY)
    def admin_username(self):
        try:
            return json.loads(self.request_body or '{}').get('username')
        except (ValueError, AttributeError):
            return None
    def do_admin_reset(self):
        entry = self.resolve_or_none()
        if entry is None:
            return self.reply(401, ADMIN_401_BODY)
        if not is_admin(entry):
            if entry['kind'] == 'session':
                if self.server.breaks['BREAK_ADMIN_USER_200']:
                    return self.reply(200, '{"reset_code":"reset-code-withheld"}')
                if self.server.breaks['BREAK_ADMIN_USER_401']:
                    return self.reply(401, ADMIN_401_BODY)
            return self.reply(403, ADMIN_403_BODY)
        # An admin token for a name that is not the fake account: the account is unknown.
        if self.admin_username() != FAKE_USERNAME:
            return self.reply(404, ADMIN_UNKNOWN_404_BODY)
        return self.reply(200, '{"reset_code":"reset-code-withheld"}')
    def do_login(self, body):
        try:
            request = json.loads(body.decode('ascii'))
        except (ValueError, UnicodeDecodeError):
            return self.reply(400, BAD_REQUEST_BODY)
        username = request.get('username')
        verifier = request.get('auth_verifier')
        if not isinstance(username, str) or not isinstance(verifier, str):
            return self.reply(400, BAD_REQUEST_BODY)
        address = self.client_address[0]
        pair_retry = self.server.state.count_pair_try(address, username)
        if pair_retry is not None:
            return self.reply(423, PAIR_LOCK_423_BODY, retry_after=pair_retry)
        refused = self.server.state.count_login_try(address)
        if refused is not None:
            if self.server.breaks['BREAK_NO_429']:
                return self.reply(401, LOGIN_401_BODY)
            if self.server.breaks['BREAK_429_NO_RETRY_AFTER']:
                return self.reply(429, RATE_LIMIT_429_BODY)
            return self.reply(429, RATE_LIMIT_429_BODY, retry_after=refused)
        if username != FAKE_USERNAME or verifier != FAKE_VERIFIER:
            return self.reply(401, LOGIN_401_BODY)
        token = self.server.state.mint_session('user')
        return self.reply(200, '{"token":"%s","role":"user","key_version":0,"account_id":4242}' % token)


def _accept_forever(listener):
    # The break listener: accept one connection at a time and close it, so the port answers
    # from the host while the break switch is on.
    while True:
        try:
            conn, _addr = listener.accept()
        except OSError:
            return
        try:
            conn.close()
        except OSError:
            pass


class FakeStack:
    """The fake server with its break switches, log file, port file and record."""
    def __init__(self, env=None, login_window_s=LOGIN_WINDOW_S):
        source = os.environ if env is None else env
        self.breaks = {name: source.get(name) == '1' for name in BREAK_NAMES}
        self.logs_file = source.get('LOGS_FILE')
        self.internal_ports = internal_ports(source.get('ENV_FILE'))
        self.transcript = source.get('FAKE_TRANSCRIPT_TEXT') or FORWARDER_TEXT
        self.state = FakeState(login_window_s)
        self.server = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        self.server.state = self.state
        self.server.breaks = self.breaks
        self.server.logs_file = self.logs_file
        self.server.transcript = self.transcript
        self.server.polls_before_done = POLLS_BEFORE_DONE
        self.base_url = 'http://%s:%d' % (self.server.server_address[0], self.server.server_address[1])
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.port_listener = None
        self.accept_thread = None
    def start(self):
        self.thread.start()
        if self.breaks['BREAK_INTERNAL_PORT_OPEN']:
            self._open_internal_listener()
        return self
    def _open_internal_listener(self):
        # Break switch: a listener answering on one internal port of the env file.
        for port in self.internal_ports:
            if not 1024 <= port <= 65535:
                continue
            try:
                listener = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
                listener.bind(('127.0.0.1', port))
                listener.listen(1)
            except OSError:
                continue
            self.port_listener = listener
            self.accept_thread = threading.Thread(target=_accept_forever, args=(listener,), daemon=True)
            self.accept_thread.start()
            return
        self.port_listener = None
    def stop(self):
        if self.port_listener is not None:
            # shutdown wakes an accept thread that is blocked on the listener; a close
            # alone can leave the listening socket open for as long as that accept waits.
            try:
                self.port_listener.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            try:
                self.port_listener.close()
            except OSError:
                pass
            self.port_listener = None
        if self.accept_thread is not None:
            self.accept_thread.join(timeout=5)
            self.accept_thread = None
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=5)
    def mint_user_token(self):
        # A dynamic user session token, minted without spending a login-cap slot.
        return self.state.mint_session('user')
    def mint_admin_token(self):
        return self.state.mint_session('admin')
    def mint_agent_token(self, scope='transcribe'):
        return self.state.mint_agent(scope)
    def request(self, method, path, token=None, body=None, content_type=None):
        # One call to the fake; returns (status, headers, body text). Never prints.
        req = urllib.request.Request(self.base_url + path,
                                     data=body.encode('ascii') if body is not None else None,
                                     method=method)
        if body is not None:
            req.add_header('Content-Type', content_type or 'application/json')
        if token is not None:
            req.add_header('Authorization', 'Bearer ' + token)
        try:
            with urllib.request.urlopen(req, timeout=10) as resp:
                return resp.status, dict(resp.headers), resp.read().decode('ascii')
        except urllib.error.HTTPError as err:
            with err:
                return err.code, dict(err.headers), err.read().decode('ascii')
    def received_requests(self):
        """Every received request: method, path, authorization header, body text."""
        rows, _count = self.state.snapshot()
        return rows
    def log_text(self):
        """The log text written when LOGS_FILE is set; empty string when not set."""
        if not self.logs_file:
            return ''
        try:
            with open(self.logs_file, 'r', encoding='ascii') as handle:
                return handle.read()
        except OSError:
            return ''
    def connection_count(self):
        """Requests received so far; zero while no request has been served."""
        _rows, count = self.state.snapshot()
        return count
