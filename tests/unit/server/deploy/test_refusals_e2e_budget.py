"""The shared login budget of the strict refusals fake.

The login limiter counts login tries per address. The 401s that address draws on other
routes do not use that budget. These tests pin that model on the fake: login tries are the
only count, and the budget expires once the window passes.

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
    """The login budget is per address and counts login tries only; the window bounds it."""

    # The 401s other routes answer to this address do not use the login budget: the
    # LOGIN_PER_ADDRESS login tries all answer 401 and the try after them answers 429.
    def test_earlier_401s_from_other_routes_leave_the_login_budget_whole(self):
        stack = FakeStack().start()
        try:
            for path in ('/v1/auth/devices', '/v1/transcriptions'):
                self.assertEqual(stack.request('GET', path)[0], 401, msg=path)
            statuses = [stack.request('POST', '/v1/auth/login', body=login_body(i))[0]
                        for i in range(LOGIN_PER_ADDRESS)]
            self.assertEqual(statuses, [401] * LOGIN_PER_ADDRESS, msg=str(statuses))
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
