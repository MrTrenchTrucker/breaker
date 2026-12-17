"""Shared shapes and state of the strict refusals fake.

The fixed bodies, the login cap of the code constant, the pair lock, the job machinery
and the break-switch names the fake reads at construction live here. Tokens are never
fixed: the fake mints them dynamically at login and for agent scopes, so no token value
is a constant. Nothing prints a token.
Sources: SyncRoutes.kt:166-189, SyncResponses.kt:12-13, :31-37;
TranscriptionRoutes.kt:47-61, :91-106, :147-161, :283-284; JobFormat.kt:34;
JobStatus.kt:4-7; AdminResetAccountRoute.kt:40-56; AuthLoginRoute.kt:32;
SigninAttemptStore.kt:21; RateLimitEnforcement.kt:13-14, :38, :135-138.
"""
import json, secrets, threading, time

FAKE_USERNAME = 'e2e-user'
FAKE_VERIFIER = 'e2e-verifier-fixed-0001'
FORWARDER_TEXT = 'the forwarder stand-in returns this fixed transcript'
FORWARDER_CONTENT_TYPE = 'application/json'
POLLS_BEFORE_DONE = 2           # queued answers a job gives before it is done
LOGIN_PER_ADDRESS = 20          # mirrors AuthLoginRoute.kt:32; the constant pin proves it
PAIR_LIMIT = 5                  # mirrors SigninAttemptStore.kt:21 (the wrong count that locks)
LOGIN_WINDOW_S = 60             # the window the fake counts tries in; the script prints it
LOGIN_WAIT_TEST_S = 3.0         # tests shorten the window and the script's wait together
MAX_RETRY_AFTER_SECONDS = 3600  # RateLimitEnforcement.kt:38
SESSION_401_BODY = '{"error":"unauthorized","message":"Invalid or missing user session token"}'
AGENT_403_BODY = '{"error":"forbidden","message":"User session token required; an agent token is refused"}'
ADMIN_401_BODY = '{"error":"unauthorized","message":"Invalid or missing token"}'
ADMIN_403_BODY = '{"error":"forbidden","message":"Admin role required"}'
ADMIN_UNKNOWN_404_BODY = '{"error":"not_found","message":"No such account"}'
WHISPER_401_BODY = '{"error":"unauthorized"}'
RATE_LIMIT_429_BODY = '{"error":"rate_limited","message":"Too many requests."}'
PAIR_LOCK_423_BODY = '{"error":"too_many_attempts","message":"Too many attempts for this account."}'
LOGIN_401_BODY = '{"error":"unauthorized","message":"Invalid username or verifier"}'
NOT_FOUND_BODY = '{"error":"not_found","message":"No such device"}'
BAD_REQUEST_BODY = '{"error":"bad_request","message":"Invalid request body"}'
BREAK_NAMES = (
    'BREAK_SYNC_NO_TOKEN_200', 'BREAK_WHISPER_NO_TOKEN_200', 'BREAK_ADMIN_USER_200',
    'BREAK_ADMIN_USER_401', 'BREAK_AGENT_ON_USER_200', 'BREAK_NO_429',
    'BREAK_429_NO_RETRY_AFTER', 'BREAK_INTERNAL_FORWARD_200', 'BREAK_INTERNAL_PORT_OPEN',
    'BREAK_LOG_PHRASE', 'BREAK_JOB_FAILS', 'BREAK_JOB_STUCK', 'BREAK_POLL_429',
    'BREAK_NO_TRANSCRIPTION',
)
INTERNAL_PORT_KEYS = ('BREAKER_SYNC_API_PORT', 'BREAKER_SYNC_API_INTERNAL_PORT',
                      'BREAKER_WHISPER_PORT', 'BREAKER_WEB_FE_PORT', 'BREAKER_TRAINING_PORT')


def forwarder_answer():
    """The forwarder stand-in answer: the content type and the JSON body {"text": T}
    the whisper worker reads as the transcript. The real whisper-server is not replaced;
    this stands in for the forwarder URL.
    """
    return FORWARDER_CONTENT_TYPE, json.dumps({'text': FORWARDER_TEXT})


def is_admin(entry):
    # AdminRevokeAgentTokenRoute.kt:91-96: session by owner role, agent by scope.
    return entry['role'] == 'admin' if entry['kind'] == 'session' else entry['scope'] == 'admin'


def read_env_file(path):
    """KEY=value lines of an env file; blank lines and comments ignored."""
    values = {}
    with open(path, 'r', encoding='ascii') as handle:
        for line in handle:
            line = line.strip()
            if line and not line.startswith('#') and '=' in line:
                key, _, value = line.partition('=')
                values[key.strip()] = value.strip()
    return values


def internal_ports(env_file):
    """Numeric internal ports of an env file, in the fixed key order."""
    if not env_file:
        return []
    values = read_env_file(env_file)
    return [int(values[name]) for name in INTERNAL_PORT_KEYS if values.get(name, '').isdigit()]


def parse_audio_part(body, content_type):
    """The bytes of the multipart file part, or None. The whisper front reads only the
    file part (TranscriptionRoutes.kt:91-106); every other part is released and ignored.
    """
    boundary = None
    for field in (content_type or '').split(';'):
        field = field.strip()
        if field.startswith('boundary='):
            boundary = field[len('boundary='):].strip('"')
    if not boundary:
        return None
    separator = ('--' + boundary).encode('ascii')
    for segment in body.split(separator)[1:]:
        if segment.startswith(b'--'):
            break
        headers, _, content = segment.partition(b'\r\n\r\n')
        if b'name="file"' in headers:
            if content.endswith(b'\r\n'):
                content = content[:-2]
            return content
    return None


class FakeState:
    def __init__(self, window_s=LOGIN_WINDOW_S):
        # One login budget per address, shared by every refusal the address gets: login
        # tries and 401 answers on the other routes both count, until window_s has passed.
        self.window_s = window_s
        self.lock = threading.Lock()
        self.minted = {}
        self.jobs = {}
        self.job_seq = 0
        self.login_tries = {}
        self.login_pairs = {}
        self.requests = []
        self.connections = 0

    def resolve(self, token):
        with self.lock:
            return self.minted.get(token)

    def count_pair_try(self, address, username):
        # SigninAttemptStore.kt: the pair row locks when its wrong count reaches PAIR_LIMIT.
        with self.lock:
            moment = time.monotonic()
            key = (username, address)
            window = [t for t in self.login_pairs.get(key, []) if moment - t < self.window_s]
            if len(window) >= PAIR_LIMIT:
                retry = int(round(self.window_s - (moment - window[0])))
                return max(1, min(MAX_RETRY_AFTER_SECONDS, retry))
            window.append(moment)
            self.login_pairs[key] = window
            return None

    def count_login_try(self, address):
        # Every try counts, before the body is read (AuthLoginRoute.kt:44-45).
        with self.lock:
            moment = time.monotonic()
            window = [t for t in self.login_tries.get(address, []) if moment - t < self.window_s]
            if len(window) >= LOGIN_PER_ADDRESS:
                retry = int(round(self.window_s - (moment - window[0])))
                return max(1, min(MAX_RETRY_AFTER_SECONDS, retry))
            window.append(moment)
            self.login_tries[address] = window
            return None

    def note_refusal(self, address):
        # A 401 answered to this address on another route draws on the same login budget.
        with self.lock:
            moment = time.monotonic()
            window = [t for t in self.login_tries.get(address, []) if moment - t < self.window_s]
            window.append(moment)
            self.login_tries[address] = window

    def mint_session(self, role='user'):
        token = secrets.token_hex(16)
        with self.lock:
            self.minted[token] = {'kind': 'session', 'role': role, 'account': 4242}
        return token

    def mint_agent(self, scope):
        token = secrets.token_hex(16)
        with self.lock:
            self.minted[token] = {'kind': 'agent', 'scope': scope, 'account': 4244}
        return token

    def enqueue_job(self):
        with self.lock:
            self.job_seq += 1
            self.jobs[self.job_seq] = {'polls': 0, 'status': 'queued'}
            return self.job_seq

    def poll_job(self, job_id):
        """One poll of a job: the job record after this poll, or None when unknown."""
        with self.lock:
            job = self.jobs.get(job_id)
            if job is None:
                return None
            job['polls'] += 1
            return dict(job)

    def mark_done(self, job_id):
        """True only for the poll that turns the job from queued to done."""
        with self.lock:
            job = self.jobs.get(job_id)
            if job is None or job['status'] == 'done':
                return False
            job['status'] = 'done'
            return True

    def record(self, method, path, authorization, body):
        with self.lock:
            self.connections += 1
            self.requests.append({'method': method, 'path': path,
                                  'authorization': authorization, 'body': body})

    def snapshot(self):
        with self.lock:
            return list(self.requests), self.connections
