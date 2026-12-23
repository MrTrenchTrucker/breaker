"""Tests for the dictation proof's answer when the server refuses to reset an account.
A reset that the server refuses with 409 means the account is its only usable admin. The proof
then stops with its own reason, before any completion call. Any other refusal keeps its status.
The reset answer comes from a subclass of the fake in dictation_fake.py, which is left as it is.
"""

import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))  # the fixtures sit beside this file; a run under -I skips the script folder
import test_dictation_e2e_script as base  # noqa: E402
from dictation_fake import _bearer  # noqa: E402
from dictation_fake_jobs import _json  # noqa: E402

ONLY_ADMIN = ("the server refuses to reset its only admin; use an account that has a second admin "
              "beside it, or a fresh server")
RESET = "/v1/admin/reset-account"
COMPLETE = "/v1/auth/complete-reset"
KEYS = "/v1/auth/keys"
ONLY_ADMIN_BODY = {"error": "conflict", "message": "The last admin cannot reset their own account"}


class LastAdminFake(base.FakeDictationServer):
    """The fake in dictation_fake.py with one answer set: a reset by a signed-in session gets reset_answer."""

    reset_answer = None

    def handle(self, method, raw_path, headers, raw):
        path = raw_path.split("?")[0]
        if self.reset_answer and method == "POST" and path == RESET and _bearer(headers) in self.user_tokens:
            self.requests.append((method, path))
            code, body = self.reset_answer
            return _json(code, body)
        return super().handle(method, raw_path, headers, raw)


@unittest.skipUnless(base.NODE_OK, base.SKIP_NODE)
class DictationLastAdminReset(unittest.TestCase):
    longMessage = False

    def _run_reset(self, answer):
        server = LastAdminFake(base.PASSWORD, str(base.HELPER), "node")
        self.addCleanup(server.stop)
        server.keyed = True
        server.reset_answer = answer
        server.start()
        proc = base._run(server.base, "--allow-account-reset")
        self.assertTrue(server.user_tokens, "dictation proof: no session token came back, so none is in play")
        return server, proc

    def test_only_admin_refusal_gives_its_own_reason(self):
        """Catches a 409 on the account reset that reads as the generic refusal, or that goes on to a completion call."""
        server, proc = self._run_reset((409, ONLY_ADMIN_BODY))
        self.assertEqual(base._line(proc, "agent-submit"), "FAIL agent-submit: " + ONLY_ADMIN, base._where(proc))
        self.assertEqual(base._line(proc, "job-poll"), base.NOT_RUN % ("job-poll", "agent-submit"), base._where(proc))
        self.assertEqual(proc.returncode, 1, base._where(proc))
        self.assertEqual(base._last(proc), "RESULT FAIL", base._where(proc))
        self.assertIn(("POST", RESET), server.requests, base._where(proc))
        self.assertNotIn(("POST", COMPLETE), server.requests, base._where(proc))
        self.assertNotIn(("POST", KEYS), server.requests, base._where(proc))

    def test_only_admin_refusal_prints_no_secret(self):
        """Catches a password or a session token printed on the refusal line or in stderr."""
        server, proc = self._run_reset((409, ONLY_ADMIN_BODY))
        for secret in [base.PASSWORD] + sorted(server.user_tokens):
            self.assertNotIn(secret, proc.stdout + proc.stderr, "dictation proof: a secret appeared in the output")

    def test_other_refusal_keeps_its_status(self):
        """Catches a 500 on the account reset that is read as the only-admin refusal."""
        server, proc = self._run_reset((500, {"error": "internal"}))
        self.assertEqual(base._line(proc, "agent-submit"),
                         "FAIL agent-submit: account reset refused (HTTP 500)", base._where(proc))
        self.assertEqual(proc.returncode, 1, base._where(proc))
        self.assertEqual(base._last(proc), "RESULT FAIL", base._where(proc))
        self.assertNotIn(("POST", COMPLETE), server.requests, base._where(proc))


if __name__ == "__main__":
    unittest.main()
