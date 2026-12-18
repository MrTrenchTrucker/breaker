"""The no-audio run of the refusals proof script: check 7 is a SKIP and never a PASS.

Without --audio, check 7 prints SKIP with its reason, uploads nothing, and the run ends
RESULT INCOMPLETE with exit 2. --allow-skip 7 turns that into RESULT PASS WITH SKIP 7 and
exit 0, the same as for any other skipped check. The skip rule itself is pinned in
test_refusals_skip_rule.py; this file pins the path where no clip is given.

The script runs as a subprocess against the strict fake.

Run: TMPDIR=<scratch> PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/deploy/test_refusals_no_audio.py
"""
import os, socket, sys, tempfile, unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from refusals_fake_core import INTERNAL_PORT_KEYS, LOGIN_WAIT_TEST_S  # noqa: E402
from refusals_fake_server import FakeStack  # noqa: E402
from test_refusals_script_proof import SCRIPT, run_script  # noqa: E402

NO_CLIP_LINE = ('SKIP check 7 dictation transcript leaves no trace in the logs: '
                'no --audio file given')
AUDIO_PATH = '/v1/audio/transcriptions'


def free_port():
    probe = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    probe.bind(('127.0.0.1', 0))
    port = probe.getsockname()[1]
    probe.close()
    return port


def run_without_clip(extra=()):
    """One run of the script with no --audio; returns the process and the upload requests."""
    with tempfile.TemporaryDirectory() as tmp:
        logs_file = os.path.join(tmp, 'compose.log')
        env_file = os.path.join(tmp, 'stack.env')
        with open(logs_file, 'w', encoding='ascii'):
            pass
        with open(env_file, 'w', encoding='ascii') as handle:
            for name in INTERNAL_PORT_KEYS:
                handle.write('%s=%d\n' % (name, free_port()))
        stack = FakeStack(env={'LOGS_FILE': logs_file, 'ENV_FILE': env_file},
                          login_window_s=LOGIN_WAIT_TEST_S).start()
        try:
            child = {'PROVE_USER_TOKEN': stack.mint_user_token(),
                     'PROVE_AGENT_TOKEN': stack.mint_agent_token('transcribe')}
            proc = run_script([SCRIPT, '--base-url', stack.base_url,
                               '--logs-file', logs_file, '--env-file', env_file,
                               '--login-wait-seconds', str(LOGIN_WAIT_TEST_S)] + list(extra),
                              env=child)
        finally:
            stack.stop()
    uploads = [row for row in stack.received_requests() if row['method'] == 'POST'
               and row['path'] == AUDIO_PATH and row['authorization']]
    return proc, uploads


def result_line(proc):
    lines = [line for line in proc.stdout.splitlines() if line.startswith('RESULT ')]
    return lines[-1] if lines else None


class NoAudioRun(unittest.TestCase):

    def test_a1_no_clip_skips_check_seven_and_never_passes_it(self):
        proc, uploads = run_without_clip()
        lines = proc.stdout.splitlines()
        self.assertIn(NO_CLIP_LINE, lines, msg=proc.stdout)
        self.assertFalse([line for line in lines if line.startswith('PASS check 7')],
                         msg='check 7 must never pass without a clip: ' + proc.stdout)
        self.assertEqual(result_line(proc), 'RESULT INCOMPLETE, skipped: 7', msg=proc.stdout)
        self.assertEqual(proc.returncode, 2, msg=proc.stdout + proc.stderr)
        self.assertEqual(uploads, [], msg='no clip means no upload')

    def test_a2_no_clip_with_allow_skip_seven_is_pass_with_skip_and_exits_zero(self):
        proc, uploads = run_without_clip(extra=('--allow-skip', '7'))
        self.assertEqual(result_line(proc), 'RESULT PASS WITH SKIP 7', msg=proc.stdout)
        self.assertFalse([line for line in proc.stdout.splitlines()
                          if line.startswith('PASS check 7')], msg=proc.stdout)
        self.assertEqual(proc.returncode, 0, msg=proc.stdout + proc.stderr)
        self.assertEqual(uploads, [], msg='no clip means no upload')


if __name__ == '__main__':
    unittest.main()
