"""Positive control of check 2: the user token must answer 200 before its refusal is trusted.

The admin route refusal (403) proves something only when the same token is accepted on the
session route. A token the session route refuses, or an agent token, FAILs check 2 and names
the variable and the status. The token value is never printed.

Run: TMPDIR=<scratch> PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/deploy/test_refusals_check2_control.py
"""
import contextlib, io, os, secrets, sys, unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from refusals_fake_server import FakeStack  # noqa: E402
from test_refusals_script_proof import SCRIPT  # noqa: E402

sys.path.insert(0, os.path.dirname(SCRIPT))
import prove_refusals_e2e as e2e  # noqa: E402


class Check2Control(unittest.TestCase):
    """The control runs first; its failure names the variable and the status."""

    def setUp(self):
        self.stack = FakeStack().start()
        self.addCleanup(self.stack.stop)

    def check2_lines(self, token):
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            e2e.check_2(self.stack.base_url, token)
        return [line for line in buf.getvalue().splitlines() if 'check 2' in line]

    def test_a_token_the_session_route_refuses_fails_check_two_and_names_the_variable(self):
        token = 'refused-' + secrets.token_hex(12)
        lines = self.check2_lines(token)
        self.assertEqual(len(lines), 1, msg=lines)
        self.assertTrue(lines[0].startswith('FAIL check 2 '), msg=lines[0])
        self.assertIn('PROVE_USER_TOKEN', lines[0], msg=lines[0])
        self.assertIn('status 401', lines[0], msg=lines[0])
        self.assertNotIn(token, lines[0], msg='the token value is never printed')

    def test_an_agent_token_given_as_the_user_token_fails_check_two(self):
        token = self.stack.mint_agent_token('transcribe')
        lines = self.check2_lines(token)
        self.assertEqual(len(lines), 1, msg=lines)
        self.assertTrue(lines[0].startswith('FAIL check 2 '), msg=lines[0])
        self.assertIn('PROVE_USER_TOKEN', lines[0], msg=lines[0])
        self.assertIn('status 403', lines[0], msg=lines[0])
        self.assertNotIn(token, lines[0], msg='the token value is never printed')

    def test_a_user_token_the_session_route_accepts_passes_check_two(self):
        lines = self.check2_lines(self.stack.mint_user_token())
        self.assertTrue(lines and lines[0].startswith('PASS check 2 '), msg=lines)


if __name__ == '__main__':
    unittest.main()
