"""Check nine's second-account sub-check: its skip words, its restore rule and the switch.

Each case is one run of the script against a fake with one knob or one patched route.
A patched route is put back in a finally block, so no case leaks into the next one.
"""

import contextlib
import tempfile
import unittest
from pathlib import Path

from test_sync_e2e_script import (STUB_HELPER_SRC, STUB_VERIFIER, _write_helper, last_line,
                                  needs_node, run_sync, verdict_rows)
from sync_fake import FakeSyncHandler, FakeSyncServer

SWITCH = "/v1/admin/registration-open"
SKIP_NOT_ADMIN = ("SKIP sync-refusals: second-account isolation not run: "
                  "the account is not an admin; the refusal cases passed")


@contextlib.contextmanager
def route_patch(name, replacement):
    original = getattr(FakeSyncHandler, name)
    setattr(FakeSyncHandler, name, replacement)
    try:
        yield original
    finally:
        setattr(FakeSyncHandler, name, original)


def run_on(server, helper, extra=()):
    base = server.start()
    try:
        return run_sync(base, helper, extra=extra)
    finally:
        server.stop()


def isolation_accounts(server):
    return [name for name in server.accounts if name.startswith("sync-iso-")]


@needs_node
class IsolationRuns(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.helper = _write_helper(Path(cls.tmp.name), STUB_HELPER_SRC, "helper.py")

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def test_non_admin_skips_and_exits_incomplete_without_touching_the_switch(self):
        server = FakeSyncServer(admin=False, probe_verifier=STUB_VERIFIER)
        proc = run_on(server, self.helper)
        self.assertEqual(proc.returncode, 2, proc.stdout + proc.stderr)
        self.assertIn(SKIP_NOT_ADMIN, proc.stdout.splitlines())
        self.assertEqual(last_line(proc), "RESULT INCOMPLETE, skipped: 9")
        self.assertEqual([status for status, _, _ in verdict_rows(proc)].count("PASS"), 10)
        self.assertEqual([entry for entry in server.requests if entry[1] == SWITCH], [])

    def test_non_admin_with_allow_skip_passes_with_the_skip_named(self):
        proc = run_on(FakeSyncServer(admin=False, probe_verifier=STUB_VERIFIER), self.helper, extra=("--allow-skip", "9"))
        self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        self.assertIn(SKIP_NOT_ADMIN, proc.stdout.splitlines())
        self.assertEqual(last_line(proc), "RESULT PASS WITH SKIP 9")

    def test_failed_restore_fails_and_leaves_the_switch_open(self):
        server = FakeSyncServer(fail_restore=True, probe_verifier=STUB_VERIFIER)
        proc = run_on(server, self.helper)
        self.assertEqual(proc.returncode, 1, proc.stdout + proc.stderr)
        self.assertIn("FAIL sync-refusals: the registration switch could not be restored "
                      "(HTTP 500); the stack may be left open for registration",
                      proc.stdout.splitlines())
        self.assertEqual(last_line(proc), "RESULT FAIL")
        self.assertTrue(server.registration_open)

    def test_open_switch_is_never_written(self):
        server = FakeSyncServer(registration_open=True, probe_verifier=STUB_VERIFIER)
        proc = run_on(server, self.helper)
        self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        self.assertEqual(last_line(proc), "RESULT PASS")
        self.assertNotIn(("PUT", SWITCH), server.requests)
        self.assertTrue(server.registration_open)
        self.assertEqual(len(isolation_accounts(server)), 1)

    def test_normal_run_registers_one_account_and_restores_the_switch_closed(self):
        server = FakeSyncServer(probe_verifier=STUB_VERIFIER)
        proc = run_on(server, self.helper)
        self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        self.assertEqual(last_line(proc), "RESULT PASS")
        self.assertEqual(server.requests.count(("PUT", SWITCH)), 2)
        self.assertFalse(server.registration_open)
        self.assertEqual(len(isolation_accounts(server)), 1)

    def test_refused_register_fails_and_still_restores_the_switch(self):
        for status in (403, 409):
            with self.subTest(status=status):
                def refuse(handler, path, query, body, status=status):
                    handler._send(status, {"error": "refused", "message": "Refused."})

                server = FakeSyncServer(probe_verifier=STUB_VERIFIER)
                with route_patch("_register", refuse):
                    proc = run_on(server, self.helper)
                self.assertEqual(proc.returncode, 1, proc.stdout + proc.stderr)
                self.assertIn("FAIL sync-refusals: register answered HTTP %d, want 201" % status,
                              proc.stdout.splitlines())
                self.assertFalse(server.registration_open)
                self.assertEqual(server.requests.count(("PUT", SWITCH)), 2)

    def test_refused_second_sign_in_fails_and_still_restores_the_switch(self):
        original_login = FakeSyncHandler._login

        def refuse_second(handler, path, query, body):
            if isinstance(body, dict) and str(body.get("username", "")).startswith("sync-iso-"):
                handler._send(401, {"error": "unauthorized", "message": "Invalid credentials"})
                return
            original_login(handler, path, query, body)

        server = FakeSyncServer(probe_verifier=STUB_VERIFIER)
        with route_patch("_login", refuse_second):
            proc = run_on(server, self.helper)
        self.assertEqual(proc.returncode, 1, proc.stdout + proc.stderr)
        self.assertIn("FAIL sync-refusals: the second account sign-in answered HTTP 401, want 200",
                      proc.stdout.splitlines())
        self.assertFalse(server.registration_open)
        self.assertEqual(server.requests.count(("PUT", SWITCH)), 2)

    def test_refused_switch_read_skips_without_a_write(self):
        def refuse_read(handler, path, query, body):
            handler._send(500, {"error": "unavailable", "message": "The switch could not be read."})

        server = FakeSyncServer(probe_verifier=STUB_VERIFIER)
        with route_patch("_get_switch", refuse_read):
            proc = run_on(server, self.helper)
        self.assertEqual(proc.returncode, 2, proc.stdout + proc.stderr)
        self.assertIn("SKIP sync-refusals: second-account isolation not run: the registration "
                      "switch refused (HTTP 500); the refusal cases passed",
                      proc.stdout.splitlines())
        self.assertEqual(last_line(proc), "RESULT INCOMPLETE, skipped: 9")
        self.assertNotIn(("PUT", SWITCH), server.requests)

    def test_refused_open_skips_and_leaves_the_switch_closed(self):
        def refuse_write(handler, path, query, body):
            handler._send(500, {"error": "unavailable", "message": "The switch could not be written."})

        server = FakeSyncServer(probe_verifier=STUB_VERIFIER)
        with route_patch("_put_switch", refuse_write):
            proc = run_on(server, self.helper)
        self.assertEqual(proc.returncode, 2, proc.stdout + proc.stderr)
        self.assertIn("SKIP sync-refusals: second-account isolation not run: could not open "
                      "registration (HTTP 500); the refusal cases passed",
                      proc.stdout.splitlines())
        self.assertEqual(server.requests.count(("PUT", SWITCH)), 1)
        self.assertFalse(server.registration_open)


if __name__ == "__main__":
    unittest.main()
