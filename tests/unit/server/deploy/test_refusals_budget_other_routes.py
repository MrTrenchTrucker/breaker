"""Other routes do not draw on the fake's login budget: only login tries count.

The login budget is per address. Wrong-token GETs and bodies refused on other routes answer
401 and leave the budget alone, so the login tries that follow get their full allowance: the
cap tries answer 401 and the try after them answers 429.

Run: TMPDIR=<scratch> PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/deploy/test_refusals_budget_other_routes.py
"""
import json, os, sys, unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from refusals_fake_core import FAKE_VERIFIER, LOGIN_PER_ADDRESS  # noqa: E402
from refusals_fake_server import FakeStack  # noqa: E402


def login_body(index):
    return json.dumps({'username': 'unknown-%d' % index, 'auth_verifier': FAKE_VERIFIER})


class OtherRoutesDrawNothing(unittest.TestCase):

    def test_many_refusals_on_other_routes_leave_the_whole_login_budget(self):
        stack = FakeStack().start()
        try:
            for index in range(30):
                status = stack.request('GET', '/v1/auth/devices', token='not-minted-%d' % index)[0]
                self.assertEqual(status, 401, msg='wrong-token GET')
            for _ in range(10):
                status = stack.request('POST', '/v1/admin/reset-account', body='not json')[0]
                self.assertEqual(status, 401, msg='bad body with no token')
            statuses = [stack.request('POST', '/v1/auth/login', body=login_body(index))[0]
                        for index in range(LOGIN_PER_ADDRESS + 1)]
        finally:
            stack.stop()
        self.assertEqual(statuses, [401] * LOGIN_PER_ADDRESS + [429], msg=str(statuses))


if __name__ == '__main__':
    unittest.main()
