"""Positive control of check 7: the job's own poll line must be in the logs.

The check reads the logs only after the job is done. Before it looks for the transcript,
it looks for the job's proxy access line, "GET /v1/jobs/<job_id>" then a status. A log
without that line gives a SKIP, never a PASS. The fake writes that line for each poll of a
job into its own log file, in the proxy form.

Run: TMPDIR=<scratch> PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/deploy/test_refusals_check7_control.py
"""
import os, sys, tempfile, unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from refusals_fake_core import LOGIN_WAIT_TEST_S  # noqa: E402
from refusals_fake_server import FakeStack  # noqa: E402
from test_refusals_script_proof import SCRIPT, run_script  # noqa: E402

sys.path.insert(0, os.path.dirname(SCRIPT))
import prove_refusals_inputs as inputs  # noqa: E402

MISSING_LINE = 'is missing from the logs'
UPLOAD_BOUNDARY = 'control-boundary'


def check7_line(stdout):
    rows = [line for line in stdout.splitlines()
            if line.startswith(('PASS check 7 ', 'FAIL check 7 ', 'SKIP check 7 '))]
    return rows[0] if rows else ''


class Check7PollLine(unittest.TestCase):
    """The job's own poll line is the positive control of check 7."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.clip = os.path.join(self.tmp.name, 'tone.wav')
        inputs.write_tone_wav(self.clip)

    def run_with(self, log_args):
        """One script run against a fresh fake; log_args names the log source of check 7."""
        fake_log = os.path.join(self.tmp.name, 'fake.log')
        stack = FakeStack(env={'LOGS_FILE': fake_log}, login_window_s=LOGIN_WAIT_TEST_S).start()
        try:
            child = {'PROVE_USER_TOKEN': stack.mint_user_token(),
                     'PROVE_AGENT_TOKEN': stack.mint_agent_token('transcribe')}
            return run_script([SCRIPT, '--base-url', stack.base_url, '--audio', self.clip,
                               '--login-wait-seconds', str(LOGIN_WAIT_TEST_S)] + log_args,
                              env=child)
        finally:
            stack.stop()

    def crafted_log(self, text):
        path = os.path.join(self.tmp.name, 'crafted.log')
        with open(path, 'w', encoding='ascii') as handle:
            handle.write(text)
        return ['--logs-file', path]

    def test_a_log_without_the_job_poll_line_skips_check_seven(self):
        proc = self.run_with(['--logs-cmd', 'true'])
        line = check7_line(proc.stdout)
        self.assertTrue(line.startswith('SKIP check 7 '), msg=proc.stdout)
        self.assertIn(MISSING_LINE, line, msg=line)
        self.assertIn('"GET /v1/jobs/<job_id>"', line, msg=line)
        self.assertNotIn('RESULT PASS', proc.stdout, msg=proc.stdout)

    def test_a_poll_line_of_another_job_or_a_longer_id_is_not_the_jobs_own(self):
        # The first job of a fresh fake is job 1; job 12 and job 99 are other jobs.
        args = self.crafted_log('127.0.0.1 [t] "GET /v1/jobs/12" 200 5\n'
                                '127.0.0.1 [t] "GET /v1/jobs/99" 200 5\n')
        line = check7_line(self.run_with(args).stdout)
        self.assertTrue(line.startswith('SKIP check 7 '), msg=line)
        self.assertIn(MISSING_LINE, line, msg=line)

    def test_the_job_own_poll_line_lets_the_check_run_on(self):
        args = self.crafted_log('127.0.0.1 [t] "GET /v1/jobs/1" 200 5\n')
        line = check7_line(self.run_with(args).stdout)
        self.assertTrue(line.startswith('PASS check 7 '), msg=line)

    def test_the_fake_logs_the_proxy_line_for_each_job_poll(self):
        fake_log = os.path.join(self.tmp.name, 'fake-poll.log')
        stack = FakeStack(env={'LOGS_FILE': fake_log}, login_window_s=LOGIN_WAIT_TEST_S).start()
        try:
            token = stack.mint_user_token()
            body = ('--%s\r\nContent-Disposition: form-data; name="file"; filename="a.wav"\r\n'
                    '\r\nxx\r\n--%s--\r\n' % (UPLOAD_BOUNDARY, UPLOAD_BOUNDARY))
            status, _, answer = stack.request('POST', '/v1/audio/transcriptions', token=token,
                                              body=body, content_type='multipart/form-data; boundary='
                                              + UPLOAD_BOUNDARY)
            self.assertEqual(status, 202, msg=answer)
            stack.request('GET', '/v1/jobs/1', token=token)
            text = stack.log_text()
        finally:
            stack.stop()
        self.assertIn('"GET /v1/jobs/1" 200 ', text, msg='the proxy poll line is missing')


if __name__ == '__main__':
    unittest.main()
