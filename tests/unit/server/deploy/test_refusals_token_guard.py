"""Token and HTTP-wrapper guards of the refusals proof script.

A token value that is empty, whitespace only, or holds an embedded space, tab, CR, LF or NUL
stops the run before any request: one FAIL line names the variable, never the value or any
slice of it, and the fake records zero requests. A token with surrounding whitespace is
stripped before it is sent. http_request returns the exception class name only, and the
catch-all prints one FAIL line with the class name, then RESULT FAIL.

Run: TMPDIR=<scratch> PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/deploy/test_refusals_token_guard.py
"""
import contextlib
import io
import os
import secrets
import socket
import subprocess
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from refusals_fake_core import LOGIN_WAIT_TEST_S  # noqa: E402
from refusals_fake_server import FakeStack  # noqa: E402
from test_refusals_script_proof import SCRIPT  # noqa: E402

sys.path.insert(0, os.path.dirname(SCRIPT))
import prove_refusals_lib as lib  # noqa: E402

USER = 'PROVE_USER_TOKEN'
AGENT = 'PROVE_AGENT_TOKEN'


def bad_values():
    head = secrets.token_hex(20)
    tail = secrets.token_hex(20)
    return {
        'carriage return': head + '\r' + tail,
        'line feed': head + '\n' + tail,
        'carriage return and line feed': head + '\r\n' + tail,
        'tab': head + '\t' + tail,
        'space': head + ' ' + tail,
        'empty': '',
        'whitespace only': ' \t \r\n ',
        'one hundred thousand characters with a line feed':
            secrets.token_hex(25000) + '\n' + secrets.token_hex(25000),
    }


def slices(value, size=8):
    return {value[i:i + size] for i in range(max(0, len(value) - size + 1))}


def run_script(args, values):
    env = {key: val for key, val in os.environ.items() if not key.startswith('PROVE_')}
    env.update(values)
    return subprocess.run([sys.executable, '-B', SCRIPT] + args, capture_output=True,
                          text=True, timeout=120, env=env)


class BadTokenShapes(unittest.TestCase):
    """Each bad shape stops the run before check 1 and names its variable."""

    def run_case(self, variable, value):
        stack = FakeStack(login_window_s=LOGIN_WAIT_TEST_S).start()
        try:
            values = {USER: stack.mint_user_token(), AGENT: stack.mint_agent_token('transcribe')}
            values[variable] = value
            proc = run_script(['--base-url', stack.base_url,
                               '--login-wait-seconds', str(LOGIN_WAIT_TEST_S)], values)
        finally:
            stack.stop()
        return stack, proc

    def assert_refused_before_any_request(self, stack, proc, variable, value):
        output = proc.stdout + proc.stderr
        self.assertEqual(stack.connection_count(), 0, msg='a request reached the fake')
        self.assertEqual(proc.returncode, 1)
        self.assertNotIn('Traceback', proc.stderr)
        fails = [line for line in proc.stdout.splitlines() if line.startswith('FAIL ')]
        self.assertTrue(any(variable in line for line in fails), msg=variable)
        for piece in slices(value):
            self.assertNotIn(piece, output, msg='a slice of the token was printed')

    def test_each_bad_shape_of_the_user_token_stops_before_any_request(self):
        for label, value in bad_values().items():
            with self.subTest(shape=label):
                stack, proc = self.run_case(USER, value)
                self.assert_refused_before_any_request(stack, proc, USER, value)

    def test_a_bad_agent_token_names_its_variable_and_makes_no_request(self):
        value = secrets.token_hex(20) + '\n' + secrets.token_hex(20)
        stack, proc = self.run_case(AGENT, value)
        self.assert_refused_before_any_request(stack, proc, AGENT, value)

    def test_surrounding_whitespace_is_stripped_and_the_token_is_sent_exactly(self):
        stack = FakeStack(login_window_s=LOGIN_WAIT_TEST_S).start()
        try:
            token = stack.mint_user_token()
            agent = stack.mint_agent_token('transcribe')
            proc = run_script(['--base-url', stack.base_url,
                               '--login-wait-seconds', str(LOGIN_WAIT_TEST_S)],
                              {USER: '  %s \r\n' % token, AGENT: agent})
            sent = [row['authorization'] for row in stack.received_requests()
                    if row['authorization']]
        finally:
            stack.stop()
        self.assertIn('Bearer ' + token, sent)
        self.assertIn('PASS check 2 ', proc.stdout)


class BadTokenChecker(unittest.TestCase):
    """The in-process checker: every bad shape, NUL included, which an environment
    variable cannot carry (the operating system refuses a NUL in a variable)."""

    def test_every_bad_shape_is_refused_and_a_clean_token_is_not(self):
        import prove_refusals_inputs as inputs
        shapes = dict(bad_values(), nul='a' * 20 + '\x00' + 'b' * 20)
        for label, value in shapes.items():
            with self.subTest(shape=label):
                self.assertEqual(inputs.bad_token_names({'PROVE_USER_TOKEN': value}),
                                 ['PROVE_USER_TOKEN'])
        self.assertEqual(inputs.bad_token_names({USER: '  clean-token  \n'}), [])
        self.assertEqual(inputs.bad_token_names({}), [])


class HttpWrapperGuards(unittest.TestCase):
    """http_request returns the exception class name, never the exception text."""

    def test_a_header_that_http_client_refuses_gives_the_class_name_only(self):
        planted = secrets.token_hex(16) + '\r\n' + secrets.token_hex(16)
        resp = lib.http_request('GET', 'http://127.0.0.1:9/',
                                headers=lib.bearer_headers(planted), timeout=5)
        self.assertIsNone(resp.status)
        self.assertEqual(resp.error, 'ValueError')
        for piece in slices(planted):
            self.assertNotIn(piece, str(resp.error))

    def test_a_refused_connection_gives_the_class_name_only(self):
        probe = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        probe.bind(('127.0.0.1', 0))
        port = probe.getsockname()[1]
        probe.close()
        resp = lib.http_request('GET', 'http://127.0.0.1:%d/' % port, timeout=5)
        self.assertEqual((resp.status, resp.error), (None, 'URLError'))


class CatchAll(unittest.TestCase):
    """An unexpected error prints one literal line with the class name, then RESULT FAIL."""

    def test_the_catch_all_never_prints_the_exception_text(self):
        detail = 'planted-detail-' + secrets.token_hex(8)

        def boom():
            raise RuntimeError(detail)

        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            code = lib.run_guarded(boom)
        self.assertEqual(code, 1)
        self.assertEqual(buf.getvalue().splitlines(),
                         ['FAIL run: unexpected error RuntimeError', 'RESULT FAIL'])
        self.assertNotIn(detail, buf.getvalue())

    def test_the_script_entry_point_runs_main_through_the_catch_all(self):
        with open(SCRIPT, 'r', encoding='utf-8') as handle:
            source = handle.read()
        self.assertIn('sys.exit(lib.run_guarded(main))', source)


if __name__ == '__main__':
    unittest.main()
