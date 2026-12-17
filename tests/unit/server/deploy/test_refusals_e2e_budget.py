"""The shared login budget of the strict refusals fake.

The login limiter counts per address and shares its budget with the 401s that address
already drew on other routes (check 1 makes two). These tests pin that model on the fake:
earlier 401s count against the same budget, and the budget expires once the window passes.

Run: TMPDIR=<scratch> PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/deploy/test_refusals_e2e_budget.py
"""
import json, os, sys, time, unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from refusals_fake_core import FAKE_VERIFIER, LOGIN_PER_ADDRESS  # noqa: E402
from refusals_fake_server import FakeStack  # noqa: E402


def login_body(index):
    return json.dumps({'username': 'unknown-%d' % index, 'auth_verifier': FAKE_VERIFIER})


class SharedLoginBudget(unittest.TestCase):
    """The login budget is per address and shared: a 401 already answered to that address on
    another route counts against the same budget until the window has passed."""

    def test_earlier_401s_from_other_routes_count_against_the_login_budget(self):
        stack = FakeStack().start()
        try:
            for path in ('/v1/auth/devices', '/v1/transcriptions'):
                self.assertEqual(stack.request('GET', path)[0], 401, msg=path)
            statuses = [stack.request('POST', '/v1/auth/login', body=login_body(i))[0]
                        for i in range(LOGIN_PER_ADDRESS)]
            self.assertEqual(statuses[:LOGIN_PER_ADDRESS - 2], [401] * (LOGIN_PER_ADDRESS - 2),
                             msg=str(statuses))
            self.assertEqual(statuses[LOGIN_PER_ADDRESS - 2], 429,
                             msg='the 19th try must be refused: ' + str(statuses))
            self.assertEqual(stack.request('POST', '/v1/auth/login',
                                           body=login_body(LOGIN_PER_ADDRESS))[0], 429)
        finally:
            stack.stop()

    def test_the_budget_expires_once_the_window_has_passed(self):
        stack = FakeStack(login_window_s=0.5).start()
        try:
            statuses = [stack.request('POST', '/v1/auth/login', body=login_body(i))[0]
                        for i in range(LOGIN_PER_ADDRESS + 1)]
            self.assertEqual(statuses[-1], 429, msg=str(statuses))
            time.sleep(0.6)
            self.assertEqual(stack.request('POST', '/v1/auth/login',
                                           body=login_body(LOGIN_PER_ADDRESS + 1))[0], 401)
        finally:
            stack.stop()


if __name__ == '__main__':
    unittest.main()
