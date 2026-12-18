"""Usage guards of the refusals proof script: --base-url and --login-wait-seconds.

A malformed --base-url (an unclosed IPv6 bracket, a non-numeric or out-of-range port, a bad
scheme, no host) gets one usage line, exit code 2, and no request; the URL text is never
echoed. A --login-wait-seconds that is negative, NaN or infinite gets one usage line, exit
code 2, and no request. The validators themselves are pinned in process.

Run: TMPDIR=<scratch> PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/deploy/test_refusals_usage_guards.py
"""
import os
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from refusals_fake_core import LOGIN_WAIT_TEST_S  # noqa: E402
from refusals_fake_server import FakeStack  # noqa: E402
from test_refusals_token_guard import run_script  # noqa: E402
from test_refusals_script_proof import SCRIPT  # noqa: E402

sys.path.insert(0, os.path.dirname(SCRIPT))

BASE_URL_LINE = 'error: --base-url is not a valid http or https URL'
LOGIN_WAIT_LINE = 'error: --login-wait-seconds is not a finite number of 0 or more'


class BaseUrlUsage(unittest.TestCase):

    def test_each_malformed_base_url_gets_one_usage_line_and_no_request(self):
        stack = FakeStack(login_window_s=LOGIN_WAIT_TEST_S).start()
        try:
            port = stack.base_url.rsplit(':', 1)[1]
            bad = ('http://[::1', 'http://host:notaport', 'ht!tp://x',
                   'http://127.0.0.1:%s:x' % port)
            for url in bad:
                with self.subTest(url=url):
                    proc = run_script(['--base-url', url], {})
                    self.assertEqual(proc.returncode, 2)
                    self.assertEqual(proc.stdout, '')
                    self.assertEqual(proc.stderr.strip().splitlines(), [BASE_URL_LINE])
                    self.assertNotIn(url, proc.stdout + proc.stderr)
                    self.assertEqual(stack.connection_count(), 0)
        finally:
            stack.stop()

    def test_the_base_url_validator_accepts_http_and_https_and_refuses_the_bad_ones(self):
        import prove_refusals_inputs as inputs
        for url in ('http://127.0.0.1:8080', 'https://proof.example:8443/'):
            self.assertTrue(inputs.base_url_ok(url), msg=url)
        for url in ('http://[::1', 'http://host:notaport', 'ht!tp://x', 'ftp://host:21',
                    'http://', 'http://host:99999'):
            self.assertFalse(inputs.base_url_ok(url), msg=url)


class LoginWaitUsage(unittest.TestCase):

    def test_a_negative_nan_or_infinite_wait_gets_one_usage_line_and_no_request(self):
        for value in ('-1', '-0.5', 'nan', 'inf', '-inf'):
            with self.subTest(value=value):
                stack = FakeStack(login_window_s=LOGIN_WAIT_TEST_S).start()
                try:
                    proc = run_script(['--base-url', stack.base_url,
                                       '--login-wait-seconds=%s' % value], {})
                    self.assertEqual(proc.returncode, 2)
                    self.assertEqual(proc.stdout, '')
                    self.assertEqual(proc.stderr.strip().splitlines(), [LOGIN_WAIT_LINE])
                    self.assertEqual(stack.connection_count(), 0)
                finally:
                    stack.stop()

    def test_the_wait_validator_accepts_zero_and_finite_positive_values_only(self):
        import prove_refusals_inputs as inputs
        for value in (0.0, 0.5, 3.0):
            self.assertTrue(inputs.login_wait_ok(value), msg=value)
        for value in (-1.0, -0.5, float('nan'), float('inf'), float('-inf')):
            self.assertFalse(inputs.login_wait_ok(value), msg=value)


if __name__ == '__main__':
    unittest.main()
