"""Strict fake of the real refusal shapes, for the refusals proof script unit tests.

A stdlib http.server on 127.0.0.1 on an ephemeral port: a bounded thread-per-request
server, every call bounded by a timeout. Session routes answer 401 (fixed body) for
a missing or unknown token and 403 (fixed body) for an agent token; whisper routes
answer 401 with the error-only body; the admin route answers 401 first, then 403,
then 404 for a name that is not the fake account; login enforces the per-address cap
of the code constant and over the cap answers 429 with Retry-After, an unknown
username never locking; every /internal/ path answers 404. Tokens are never fixed:
the fake mints a session token on a successful login and mints agent tokens
dynamically, and this file mints one for every request that needs a token. The
shapes live in refusals_fake_core.py, refusals_fake_server.py and refusals_fake_jobs.py;
this file pins them: every refusal shape, the job flow, the recording, the log file,
the connection count and the break listener. The constant pins are in
test_refusals_pins.py.

Run: TMPDIR=<scratch> PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/deploy/test_refusals_e2e_fake.py
"""
import json, os, socket, sys, tempfile, unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from refusals_fake_core import (  # noqa: E402
    ADMIN_401_BODY, ADMIN_403_BODY, AGENT_403_BODY, FAKE_USERNAME, FAKE_VERIFIER,
    FORWARDER_TEXT, LOGIN_PER_ADDRESS, RATE_LIMIT_429_BODY, SESSION_401_BODY,
    WHISPER_401_BODY, forwarder_answer,
)
from refusals_fake_server import FakeStack  # noqa: E402

UPLOAD_BOUNDARY = 'fake-proof-boundary'


def upload_type():
    return 'multipart/form-data; boundary=' + UPLOAD_BOUNDARY


def file_upload():
    return ('--' + UPLOAD_BOUNDARY + '\r\n'
            'Content-Disposition: form-data; name="file"; filename="a.wav"\r\n'
            'Content-Type: application/octet-stream\r\n\r\n'
            'fake-audio-bytes\r\n--' + UPLOAD_BOUNDARY + '--\r\n')


class RefusalShapes(unittest.TestCase):
    """Every refusal shape, and the green paths behind them."""

    def setUp(self):
        self.stack = FakeStack().start()
    def tearDown(self):
        self.stack.stop()
    def test_session_routes_refuse_no_token_unknown_token_and_agent_token(self):
        for path in ('/v1/auth/devices', '/v1/transcriptions'):
            status, _, body = self.stack.request('GET', path)
            self.assertEqual((status, body), (401, SESSION_401_BODY), msg=path)
            status, _, body = self.stack.request('GET', path, token='unknown-token')
            self.assertEqual((status, body), (401, SESSION_401_BODY), msg=path)
        for scope in ('transcribe', 'admin'):
            status, _, body = self.stack.request('GET', '/v1/auth/devices',
                                                 token=self.stack.mint_agent_token(scope))
            self.assertEqual((status, body), (403, AGENT_403_BODY))
    def test_whisper_routes_refuse_no_token_with_the_error_only_body(self):
        status, _, body = self.stack.request('POST', '/v1/audio/transcriptions', body='{}')
        self.assertEqual((status, body), (401, WHISPER_401_BODY))
        status, _, body = self.stack.request('GET', '/v1/jobs/1')
        self.assertEqual((status, body), (401, WHISPER_401_BODY))
    def test_admin_route_answers_401_first_then_403(self):
        payload = '{"username":"%s"}' % FAKE_USERNAME
        status, _, body = self.stack.request('POST', '/v1/admin/reset-account', body=payload)
        self.assertEqual((status, body), (401, ADMIN_401_BODY))
        for token in (self.stack.mint_user_token(), self.stack.mint_agent_token('transcribe')):
            status, _, body = self.stack.request('POST', '/v1/admin/reset-account',
                                                token=token, body=payload)
            self.assertEqual((status, body), (403, ADMIN_403_BODY))
    def test_an_admin_token_with_an_unknown_username_answers_404_and_the_known_one_200(self):
        admin = self.stack.mint_admin_token()
        status, _, body = self.stack.request('POST', '/v1/admin/reset-account', token=admin,
                                            body='{"username":"proof-unknown-0123456789abcdef"}')
        self.assertEqual((status, json.loads(body)['error']), (404, 'not_found'))
        status, _, _ = self.stack.request('POST', '/v1/admin/reset-account', token=admin,
                                          body='{"username":"%s"}' % FAKE_USERNAME)
        self.assertEqual(status, 200)
    def test_a_user_token_with_an_unknown_username_is_still_403(self):
        status, _, body = self.stack.request('POST', '/v1/admin/reset-account',
                                            token=self.stack.mint_user_token(),
                                            body='{"username":"proof-unknown-0123456789abcdef"}')
        self.assertEqual((status, body), (403, ADMIN_403_BODY))
    def test_internal_paths_answer_404(self):
        for path in ('/internal/v1/token/use', '/internal/', '/internal/anything'):
            self.assertEqual(self.stack.request('GET', path)[0], 404, msg=path)
        self.assertEqual(self.stack.request('POST', '/internal/v1/token/use', body='{}')[0], 404)
    def test_green_paths_reach_the_session_admin_and_whisper_routes(self):
        status, _, body = self.stack.request('GET', '/v1/auth/devices',
                                             token=self.stack.mint_user_token())
        self.assertEqual((status, json.loads(body)), (200, {'devices': []}))
        payload = '{"username":"%s"}' % FAKE_USERNAME
        for token in (self.stack.mint_admin_token(), self.stack.mint_agent_token('admin')):
            status, _, _ = self.stack.request('POST', '/v1/admin/reset-account',
                                              token=token, body=payload)
            self.assertEqual(status, 200)
        status, _, body = self.stack.request(
            'POST', '/v1/audio/transcriptions', self.stack.mint_user_token(),
            body=file_upload(), content_type=upload_type())
        self.assertEqual((status, json.loads(body)['status']), (202, 'queued'))
    def test_fake_forwarder_answers_known_text(self):
        # The forwarder stand-in answers with content type application/json and the body
        # {"text": T}; T is 12 or more characters.
        content_type, body = forwarder_answer()
        self.assertEqual(content_type, 'application/json')
        parsed = json.loads(body)
        self.assertEqual(parsed['text'], FORWARDER_TEXT)
        self.assertGreaterEqual(len(FORWARDER_TEXT), 12)
    def test_cap_plus_one_quick_tries_give_429_with_retry_after_and_no_lock(self):
        # A fresh stack: the cap counter is per address and per stack. Each cap try uses a
        # new unknown username so no username and address pair locks; the cap tries answer
        # the fixed 401 and the try over the cap answers 429 with Retry-After.
        stack = FakeStack().start()
        try:
            for i in range(LOGIN_PER_ADDRESS):
                payload = json.dumps({'username': 'unknown-%d' % i, 'auth_verifier': FAKE_VERIFIER})
                self.assertEqual(stack.request('POST', '/v1/auth/login', body=payload)[0], 401,
                                 msg='try %d' % (i + 1))
            payload = json.dumps({'username': 'unknown-%d' % LOGIN_PER_ADDRESS,
                                  'auth_verifier': FAKE_VERIFIER})
            status, headers, body = stack.request('POST', '/v1/auth/login', body=payload)
            self.assertEqual(status, 429)
            self.assertEqual(body, RATE_LIMIT_429_BODY)
            retry = headers.get('Retry-After')
            self.assertIsNotNone(retry, msg='the 429 must carry Retry-After')
            self.assertGreaterEqual(int(retry), 1)
        finally:
            stack.stop()
    def test_login_with_the_fake_credentials_mints_a_working_session(self):
        stack = FakeStack().start()
        try:
            status, _, body = stack.request(
                'POST', '/v1/auth/login',
                body=json.dumps({'username': FAKE_USERNAME, 'auth_verifier': FAKE_VERIFIER}))
            self.assertEqual(status, 200)
            token = json.loads(body)['token']
            self.assertEqual(len(token), 32)
            self.assertEqual(stack.request('GET', '/v1/auth/devices', token=token)[0], 200)
        finally:
            stack.stop()


class JobFlow(unittest.TestCase):
    """The upload needs a file part; a queued job turns done after its poll count, and its
    done body is shaped like the real one: the transcript is the text of an object."""

    def setUp(self):
        self.stack = FakeStack().start()
    def tearDown(self):
        self.stack.stop()
    def upload(self, stack, body):
        return stack.request('POST', '/v1/audio/transcriptions', token=stack.mint_user_token(),
                             body=body, content_type=upload_type())
    def test_an_upload_without_a_file_part_is_refused_with_400(self):
        text_only = ('--' + UPLOAD_BOUNDARY + '\r\nContent-Disposition: form-data; '
                     'name="text"\r\n\r\nhello there\r\n--' + UPLOAD_BOUNDARY + '--\r\n')
        status, _, _ = self.upload(self.stack, text_only)
        self.assertEqual(status, 400)
    def test_a_queued_job_turns_done_after_the_poll_count_with_the_transcript_text(self):
        status, _, body = self.upload(self.stack, file_upload())
        self.assertEqual(status, 202)
        path = '/v1/jobs/%s' % json.loads(body)['job_id']
        token = self.stack.mint_user_token()
        for _ in range(2):
            status, _, body = self.stack.request('GET', path, token=token)
            self.assertEqual((status, json.loads(body)['status']), (200, 'queued'))
        status, _, body = self.stack.request('GET', path, token=token)
        done = json.loads(body)
        self.assertEqual((status, done['status']), (200, 'done'))
        self.assertIsInstance(done['result'], dict, msg='the done body carries an object result')
        self.assertEqual(done['result']['text'], FORWARDER_TEXT)
    def test_the_transcript_text_can_be_set_for_a_short_transcript(self):
        stack = FakeStack(env={'FAKE_TRANSCRIPT_TEXT': 'short clip!!'}).start()
        try:
            _, _, body = self.upload(stack, file_upload())
            path = '/v1/jobs/%s' % json.loads(body)['job_id']
            for _ in range(3):
                _, _, body = stack.request('GET', path, token=stack.mint_user_token())
            self.assertEqual(json.loads(body)['result']['text'], 'short clip!!')
        finally:
            stack.stop()
    def test_the_log_switch_logs_the_transcript_only_once_the_job_is_done(self):
        with tempfile.TemporaryDirectory() as tmp:
            logs_file = os.path.join(tmp, 'fake.log')
            stack = FakeStack(env={'LOGS_FILE': logs_file, 'BREAK_LOG_PHRASE': '1'}).start()
            try:
                _, _, body = self.upload(stack, file_upload())
                path = '/v1/jobs/%s' % json.loads(body)['job_id']
                self.assertNotIn(FORWARDER_TEXT, stack.log_text(), msg='queued: no transcript yet')
                for _ in range(3):
                    stack.request('GET', path, token=stack.mint_user_token())
                self.assertIn(FORWARDER_TEXT, stack.log_text(), msg='done: the transcript is logged')
            finally:
                stack.stop()
    def test_the_job_switches_exist_and_the_old_result_switch_is_gone(self):
        from refusals_fake_core import BREAK_NAMES
        self.assertNotIn('BREAK_JOB_PHRASE_TEXT', BREAK_NAMES)
        for name in ('BREAK_JOB_FAILS', 'BREAK_JOB_STUCK', 'BREAK_POLL_429', 'BREAK_LOG_PHRASE'):
            self.assertIn(name, BREAK_NAMES)


class FakeContract(unittest.TestCase):
    """The recording, the log file, the connection count and dynamic minting."""

    def test_received_requests_and_connection_count_track_every_call(self):
        stack = FakeStack().start()
        try:
            self.assertEqual(stack.connection_count(), 0, msg='no request has been served yet')
            self.assertEqual(stack.received_requests(), [])
            token = stack.mint_user_token()
            stack.request('GET', '/v1/auth/devices')
            stack.request('GET', '/v1/auth/devices', token=token)
            stack.request('POST', '/v1/auth/login',
                          body='{"username":"%s"}' % FAKE_USERNAME)
            rows = stack.received_requests()
            self.assertEqual(len(rows), 3)
            self.assertEqual(stack.connection_count(), 3)
            self.assertEqual(rows[0], {'method': 'GET', 'path': '/v1/auth/devices',
                                       'authorization': None, 'body': None})
            self.assertEqual(rows[1]['authorization'], 'Bearer ' + token)
            self.assertEqual(rows[2]['method'], 'POST')
            self.assertEqual(rows[2]['path'], '/v1/auth/login')
        finally:
            stack.stop()
    def test_log_file_gets_one_line_per_request_without_body_or_query(self):
        with tempfile.TemporaryDirectory() as tmp:
            logs_file = os.path.join(tmp, 'fake.log')
            stack = FakeStack(env={'LOGS_FILE': logs_file}).start()
            try:
                stack.request('GET', '/v1/auth/devices?secret=query-value')
                text = stack.log_text()
                self.assertIn('GET /v1/auth/devices 401 ', text)
                self.assertNotIn('query-value', text)
                self.assertNotIn('?', text)
            finally:
                stack.stop()
    def test_log_text_is_empty_when_no_log_file_is_set(self):
        stack = FakeStack().start()
        try:
            stack.request('GET', '/v1/auth/devices')
            self.assertEqual(stack.log_text(), '')
        finally:
            stack.stop()
    def test_tokens_are_minted_dynamically_and_unknown_tokens_are_refused(self):
        # No token is a constant: two mints differ and an unminted token is refused.
        stack = FakeStack().start()
        try:
            first = stack.mint_user_token()
            second = stack.mint_user_token()
            self.assertNotEqual(first, second, msg='mints must differ; no fixed token')
            self.assertEqual(stack.request('GET', '/v1/auth/devices', first)[0], 200)
            self.assertEqual(stack.request('GET', '/v1/auth/devices', token='not-minted')[0], 401)
        finally:
            stack.stop()
    def test_break_internal_port_open_listens_on_one_env_file_port(self):
        probe = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        probe.bind(('127.0.0.1', 0))
        port = probe.getsockname()[1]
        probe.close()
        with tempfile.TemporaryDirectory() as tmp:
            env_file = os.path.join(tmp, 'stack.env')
            with open(env_file, 'w', encoding='ascii') as handle:
                handle.write('# internal ports of the stack\n')
                handle.write('BREAKER_SYNC_API_PORT=%d\n' % port)
            stack = FakeStack(env={'ENV_FILE': env_file,
                                   'BREAK_INTERNAL_PORT_OPEN': '1'}).start()
            try:
                self.assertEqual(stack.internal_ports, [port])
                conn = socket.create_connection(('127.0.0.1', port), timeout=5)
                conn.close()
            finally:
                stack.stop()
            with self.assertRaises(OSError):
                socket.create_connection(('127.0.0.1', port), timeout=5)


if __name__ == '__main__':
    unittest.main()
