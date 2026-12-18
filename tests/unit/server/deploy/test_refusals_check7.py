"""Pins for check 7 of the refusals proof script: the dictation transcript.

The script runs as a subprocess against the strict fake. Check 7 uploads one file
part, polls the job to done or failed, and reads the logs only after that. The
pins: the upload shape, the poll to done, the SKIP and FAIL paths, the poll limit
read from the code constant, the log order in the script source, the audio option,
the generated clip, and a missing user token.

Run: TMPDIR=<scratch> PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/deploy/test_refusals_check7.py
"""
import io, os, socket, subprocess, sys, tempfile, unittest, wave

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
REPO_ROOT = os.path.normpath(os.path.join(HERE, '..', '..', '..', '..'))
SCRIPTS_DIR = os.path.join(REPO_ROOT, 'server', 'modules', 'deploy', 'scripts')
sys.path.insert(0, SCRIPTS_DIR)
from refusals_fake_core import FORWARDER_TEXT, LOGIN_WAIT_TEST_S  # noqa: E402
from refusals_fake_server import FakeStack  # noqa: E402
from test_refusals_script_proof import SCRIPT, run_script  # noqa: E402
from refusals_audio_helper import riff_chunk, write_tone_wav  # noqa: E402


def verdict_lines(stdout, numbers):
    rows = []
    for line in stdout.splitlines():
        tokens = line.split(' ', 3)
        if len(tokens) >= 3 and tokens[0] in ('PASS', 'FAIL', 'SKIP') \
                and tokens[1] == 'check' and tokens[2].isdigit() \
                and int(tokens[2]) in numbers:
            rows.append(line)
    return rows


def free_port():
    probe = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    probe.bind(('127.0.0.1', 0))
    port = probe.getsockname()[1]
    probe.close()
    return port


def upload_bodies(stack):
    rows = stack.received_requests()
    return [row for row in rows if row['method'] == 'POST'
            and row['path'] == '/v1/audio/transcriptions' and row['authorization']]


def poll_rows(stack):
    return [row for row in stack.received_requests() if row['method'] == 'GET'
            and row['path'].startswith('/v1/jobs/')]


class Check7Dictation(unittest.TestCase):
    """Check 7: a real upload, the job polled to done, the logs read only after."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.logs_file = os.path.join(self.tmp.name, 'compose.log')
        self.env_file = os.path.join(self.tmp.name, 'stack.env')
        with open(self.env_file, 'w', encoding='ascii') as handle:
            handle.write('BREAKER_SYNC_API_PORT=%d\n' % free_port())
        with open(self.logs_file, 'w', encoding='ascii'):
            pass
        self.clip = write_tone_wav(self.tmp.name)
        self.audio_args = ('--audio', self.clip)

    def tearDown(self):
        self.tmp.cleanup()

    def run_stack(self, env=None, extra=()):
        child_env = {'LOGS_FILE': self.logs_file, 'ENV_FILE': self.env_file}
        child_env.update(env or {})
        stack = FakeStack(env=child_env, login_window_s=LOGIN_WAIT_TEST_S).start()
        try:
            child_env['PROVE_USER_TOKEN'] = stack.mint_user_token()
            child_env['PROVE_AGENT_TOKEN'] = stack.mint_agent_token('transcribe')
            proc = run_script([SCRIPT, '--base-url', stack.base_url,
                               '--logs-file', self.logs_file,
                               '--env-file', self.env_file,
                               '--login-wait-seconds', str(LOGIN_WAIT_TEST_S)] + list(extra),
                              env=child_env)
        finally:
            stack.stop()
        return stack, proc

    def run_without(self, names):
        """The script with the named variables removed from its environment."""
        stack = FakeStack(env={'LOGS_FILE': self.logs_file, 'ENV_FILE': self.env_file},
                          login_window_s=LOGIN_WAIT_TEST_S).start()
        try:
            env = {key: value for key, value in os.environ.items() if key not in names}
            env.update({'LOGS_FILE': self.logs_file, 'ENV_FILE': self.env_file})
            return subprocess.run([sys.executable, '-B', SCRIPT, '--base-url', stack.base_url,
                                   '--logs-file', self.logs_file, '--env-file', self.env_file,
                                   '--login-wait-seconds', str(LOGIN_WAIT_TEST_S)],
                                  capture_output=True, text=True, timeout=120, env=env)
        finally:
            stack.stop()

    # check 7 runs only with an audio file, so this test supplies a generated WAV
    def test_c1_the_upload_is_a_file_part_and_the_job_is_polled_to_done(self):
        stack, proc = self.run_stack(extra=self.audio_args)
        uploads = upload_bodies(stack)
        self.assertEqual(len(uploads), 1, msg=proc.stdout)
        self.assertNotIn('name="text"', uploads[0]['body'], msg='no text field is sent')
        self.assertIn('filename="proof.wav"', uploads[0]['body'], msg='no phrase in the filename')
        self.assertGreaterEqual(len(poll_rows(stack)), 2, msg='a queued job is polled to done')
        self.assertIn('PASS check 7 ', proc.stdout, msg=proc.stdout)
        self.assertNotIn('FAIL check 7', proc.stdout, msg=proc.stdout)

    # check 7 runs only with an audio file, so this test supplies a generated WAV
    def test_c2_a_failed_job_skips_check_seven_and_never_passes(self):
        stack, proc = self.run_stack({'BREAK_JOB_FAILS': '1'}, extra=self.audio_args)
        line = verdict_lines(proc.stdout, (7,))
        self.assertTrue(line and line[0].startswith('SKIP check 7 '), msg=proc.stdout)
        self.assertIn('failed', line[0], msg='the SKIP carries its reason')
        self.assertNotIn('FAIL check', proc.stdout, msg=proc.stdout)

    # check 7 runs only with an audio file, so this test supplies a generated WAV
    def test_c3_a_transcript_under_twelve_characters_skips_and_twelve_passes(self):
        stack, proc = self.run_stack({'FAKE_TRANSCRIPT_TEXT': 'short clip!'},
                                     extra=self.audio_args)
        line = verdict_lines(proc.stdout, (7,))
        self.assertTrue(line and line[0].startswith('SKIP check 7 '), msg=proc.stdout)
        self.assertIn('under 12 characters', line[0], msg=proc.stdout)
        stack, proc = self.run_stack({'FAKE_TRANSCRIPT_TEXT': 'short clip!!'},
                                     extra=self.audio_args)
        line = verdict_lines(proc.stdout, (7,))
        self.assertTrue(line and line[0].startswith('PASS check 7 '), msg=proc.stdout)

    # check 7 runs only with an audio file, so this test supplies a generated WAV
    def test_c4_a_transcript_in_the_logs_fails_check_seven_without_printing_it(self):
        stack, proc = self.run_stack({'BREAK_LOG_PHRASE': '1'}, extra=self.audio_args)
        self.assertIn('FAIL check 7 ', proc.stdout, msg=proc.stdout)
        self.assertNotEqual(proc.returncode, 0, msg=proc.stdout)
        self.assertNotIn(FORWARDER_TEXT, proc.stdout + proc.stderr,
                         msg='the transcript text is never printed')

    # check 7 runs only with an audio file, so this test supplies a generated WAV
    def test_c5_a_rate_limited_poll_skips_check_seven(self):
        stack, proc = self.run_stack({'BREAK_POLL_429': '1'}, extra=self.audio_args)
        line = verdict_lines(proc.stdout, (7,))
        self.assertTrue(line and line[0].startswith('SKIP check 7 '), msg=proc.stdout)
        self.assertIn('rate limited', line[0], msg=proc.stdout)

    # check 7 runs only with an audio file, so this test supplies a generated WAV
    def test_c6_a_job_that_never_finishes_skips_at_the_poll_limit(self):
        from prove_refusals_job import poll_limit
        limit = poll_limit(os.path.join(REPO_ROOT, 'server'))
        self.assertEqual(limit, 120, msg='the poll limit is the code constant')
        stack, proc = self.run_stack({'BREAK_JOB_STUCK': '1'}, extra=self.audio_args)
        self.assertEqual(len(poll_rows(stack)), limit, msg='polls stop at the code limit')
        line = verdict_lines(proc.stdout, (7,))
        self.assertTrue(line and line[0].startswith('SKIP check 7 '), msg=proc.stdout)
        self.assertIn('did not finish within %d polls' % limit, line[0], msg=proc.stdout)

    def test_c7_the_logs_are_read_only_after_the_poll_in_the_script_source(self):
        with open(SCRIPT, 'r', encoding='utf-8') as handle:
            source = handle.read()
        poll_at = source.index('job.poll_to_terminal(')
        logs_at = source.index('logs, reason = job.collect_logs(')
        self.assertLess(poll_at, logs_at, msg='the log read comes after the job is done')

    # check 7 runs only with an audio file, so this test supplies a generated WAV with a marker
    def test_c8_an_audio_file_is_uploaded_as_given(self):
        clip = write_tone_wav(self.tmp.name, name='marked.wav',
                              trailer=riff_chunk(b'LIST', b'RIFF-CLIP-BYTES-FOR-THE-PROOF'))
        stack, proc = self.run_stack(extra=('--audio', clip))
        uploads = upload_bodies(stack)
        self.assertEqual(len(uploads), 1, msg=proc.stdout)
        self.assertIn('RIFF-CLIP-BYTES-FOR-THE-PROOF', uploads[0]['body'])

    def test_c9_the_generated_clip_is_a_real_mono_wav(self):
        from prove_refusals_job import tiny_wav_bytes
        with wave.open(io.BytesIO(tiny_wav_bytes()), 'rb') as wav:
            self.assertEqual((wav.getnchannels(), wav.getsampwidth(), wav.getframerate()),
                             (1, 2, 8000))
            self.assertGreater(wav.getnframes(), 0)

    def test_c10_a_missing_user_token_fails_check_seven_and_names_the_variable(self):
        proc = self.run_without(('PROVE_USER_TOKEN',))
        line = verdict_lines(proc.stdout, (7,))
        self.assertTrue(line and line[0].startswith('FAIL check 7 '), msg=proc.stdout)
        self.assertIn('PROVE_USER_TOKEN', line[0], msg=proc.stdout)
        self.assertIn('RESULT FAIL', proc.stdout, msg=proc.stdout)
        self.assertNotIn('Traceback', proc.stderr, msg=proc.stderr)


class PollLimitSource(unittest.TestCase):
    """The poll limit is read from the code; an absent source is not guessed."""

    def test_c11_the_poll_limit_is_none_when_the_source_is_absent(self):
        from prove_refusals_job import poll_limit
        with tempfile.TemporaryDirectory() as tmp:
            self.assertIsNone(poll_limit(tmp))


if __name__ == '__main__':
    unittest.main()
