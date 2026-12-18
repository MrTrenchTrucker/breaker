"""The skip rule of the refusals proof script: a skipped check is never a PASS.

With a check skipped and no --allow-skip, the run prints RESULT INCOMPLETE, skipped: <numbers>
and exits 2. --allow-skip N turns that into RESULT PASS WITH SKIP N and exit 0. A FAIL always
wins (exit 1), and a flag that names a check which did not skip is refused (exit 2). A run with
every check green still prints RESULT PASS and exits 0.

The script runs as a subprocess against the strict fake. Tests a, b, c and e pass no --audio
file, so check 7 skips for want of a clip before any upload; the whisper break they set is not
reached there. Test d passes a generated WAV, so check 7 uploads it to the fake, with no break.

Run: TMPDIR=<scratch> PYTHONDONTWRITEBYTECODE=1 python3 -B -m unittest test_refusals_skip_rule
"""
import os, sys, tempfile, socket, unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from refusals_fake_core import LOGIN_WAIT_TEST_S  # noqa: E402
from refusals_fake_server import FakeStack  # noqa: E402
from test_refusals_script_proof import SCRIPT, run_script  # noqa: E402
from refusals_audio_helper import write_tone_wav  # noqa: E402

NO_TRANSCRIPTION = {'BREAK_NO_TRANSCRIPTION': '1'}


def free_port():
    probe = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    probe.bind(('127.0.0.1', 0))
    port = probe.getsockname()[1]
    probe.close()
    return port


def run_case(breaks, extra=()):
    """One run of the script against a fresh fake with the named breaks switched on."""
    with tempfile.TemporaryDirectory() as tmp:
        logs_file = os.path.join(tmp, 'compose.log')
        env_file = os.path.join(tmp, 'stack.env')
        with open(env_file, 'w', encoding='ascii') as handle:
            handle.write('BREAKER_SYNC_API_PORT=%d\n' % free_port())
        with open(logs_file, 'w', encoding='ascii'):
            pass
        child_env = {'LOGS_FILE': logs_file, 'ENV_FILE': env_file}
        child_env.update(breaks)
        stack = FakeStack(env=child_env, login_window_s=LOGIN_WAIT_TEST_S).start()
        try:
            child_env['PROVE_USER_TOKEN'] = stack.mint_user_token()
            child_env['PROVE_AGENT_TOKEN'] = stack.mint_agent_token('transcribe')
            return run_script([SCRIPT, '--base-url', stack.base_url, '--logs-file', logs_file,
                               '--env-file', env_file,
                               '--login-wait-seconds', str(LOGIN_WAIT_TEST_S)] + list(extra),
                              env=child_env)
        finally:
            stack.stop()


def result_line(proc):
    lines = [line for line in proc.stdout.splitlines() if line.startswith('RESULT ')]
    return lines[-1] if lines else None


class SkipIsNeverPass(unittest.TestCase):

    def test_a_skip_without_the_flag_is_incomplete_and_exits_two(self):
        proc = run_case(NO_TRANSCRIPTION)
        self.assertIn('SKIP check 7 ', proc.stdout, msg=proc.stdout)
        self.assertEqual(result_line(proc), 'RESULT INCOMPLETE, skipped: 7', msg=proc.stdout)
        self.assertEqual(proc.returncode, 2, msg=proc.stdout + proc.stderr)

    def test_b_allow_skip_seven_is_pass_with_skip_and_exits_zero(self):
        proc = run_case(NO_TRANSCRIPTION, extra=('--allow-skip', '7'))
        self.assertEqual(result_line(proc), 'RESULT PASS WITH SKIP 7', msg=proc.stdout)
        self.assertNotEqual(result_line(proc), 'RESULT PASS', msg='never the plain PASS')
        self.assertEqual(proc.returncode, 0, msg=proc.stdout + proc.stderr)

    def test_c_allow_skip_naming_a_check_that_did_not_skip_is_refused(self):
        proc = run_case(NO_TRANSCRIPTION, extra=('--allow-skip', '4'))
        self.assertEqual(result_line(proc),
                         'RESULT INCOMPLETE, --allow-skip names a check that did not skip: 4',
                         msg=proc.stdout)
        self.assertEqual(proc.returncode, 2, msg=proc.stdout + proc.stderr)

    def test_e_a_fail_wins_over_a_skip_with_or_without_the_flag(self):
        breaks = dict(NO_TRANSCRIPTION, BREAK_NO_429='1')
        for extra in ((), ('--allow-skip', '7')):
            proc = run_case(breaks, extra=extra)
            self.assertIn('FAIL check 4 ', proc.stdout, msg=proc.stdout)
            self.assertIn('SKIP check 7 ', proc.stdout, msg=proc.stdout)
            self.assertEqual(result_line(proc), 'RESULT FAIL 1 check(s) failed',
                             msg=' '.join(extra) + proc.stdout)
            self.assertEqual(proc.returncode, 1, msg=proc.stdout + proc.stderr)

    # check 7 runs only with an audio file, so this test supplies a generated WAV
    def test_d_all_green_with_no_skip_is_result_pass_and_exits_zero(self):
        with tempfile.TemporaryDirectory() as tmp:
            clip = write_tone_wav(tmp)
            proc = run_case({}, extra=('--audio', clip))
        self.assertEqual(result_line(proc), 'RESULT PASS', msg=proc.stdout)
        self.assertEqual(proc.returncode, 0, msg=proc.stdout + proc.stderr)


if __name__ == '__main__':
    unittest.main()
