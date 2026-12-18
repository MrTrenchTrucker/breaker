"""The secret guard of the sync script: refused inputs make no request and echo nothing.

Also the catch-all lines: an unexpected error inside a check, inside setup, or outside
both prints one standard FAIL line, never a traceback and never the exception message.
"""

import contextlib
import io
import secrets
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from test_sync_e2e_script import (CHECK_NAMES, NOTE_LINE, PASSWORD, STUB_HELPER_SRC,
                                  STUB_VERIFIER, FakeSyncServer, _write_helper, last_line,
                                  needs_node, run_sync, secret_slices, secrets_of)
import prove_account_lib as lib  # noqa: E402
import prove_sync_checks as checks  # noqa: E402
import prove_sync_e2e as e2e  # noqa: E402
import prove_sync_lib as sl  # noqa: E402

BAD_INSIDE = "the password holds characters it cannot have"


def long_with(separator):
    return "x" + secrets.token_hex(12) + separator + secrets.token_hex(12)


@needs_node
class PasswordAndRequests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.helper = _write_helper(Path(cls.tmp.name), STUB_HELPER_SRC, "helper.py")

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def setUp(self):
        self.server = FakeSyncServer(probe_verifier=STUB_VERIFIER)
        self.base = self.server.start()
        self.addCleanup(self.server.stop)

    def test_refused_passwords_make_no_request_and_print_only_the_reason(self):
        cases = (
            ("carriage return", long_with("\r"), BAD_INSIDE),
            ("line feed", long_with("\n"), BAD_INSIDE),
            ("tab", long_with("\t"), BAD_INSIDE),
            ("empty", "", "no password in the environment"),
            ("whitespace only", " \t\r\n ", "no password in the environment"),
        )
        for label, value, reason in cases:
            with self.subTest(case=label):
                proc = run_sync(self.base, self.helper, password=value)
                self.assertEqual(proc.returncode, 1, proc.stdout + proc.stderr)
                self.assertEqual(proc.stdout.splitlines(),
                                 ["FAIL setup: " + reason, NOTE_LINE, "RESULT FAIL"])
                self.assertEqual(proc.stderr, "")
                text = proc.stdout + proc.stderr
                leaked = [piece for piece in secret_slices(value.strip()) if piece in text]
                self.assertEqual(len(leaked), 0, "a slice of the refused password is printed")
        self.assertEqual(self.server.requests, [])

    def test_a_long_clean_password_is_stripped_and_never_printed(self):
        password = "  " + PASSWORD + "  "
        proc = run_sync(self.base, self.helper, password=password)
        self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        self.assertEqual(last_line(proc), "RESULT PASS")
        self.assertFalse(PASSWORD in proc.stdout + proc.stderr)


@needs_node
class UsernameAndBaseUrl(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.helper = _write_helper(Path(cls.tmp.name), STUB_HELPER_SRC, "helper.py")

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def setUp(self):
        self.server = FakeSyncServer()
        self.base = self.server.start()
        self.addCleanup(self.server.stop)

    def test_refused_usernames_make_no_request(self):
        for value in ("a\tb", "a b", "a\nb", "a\rb", "", "   "):
            with self.subTest(username=value.replace("\n", "LF").replace("\r", "CR").replace("\t", "TAB")):
                proc = run_sync(self.base, self.helper, extra=("--username", value))
                self.assertEqual(proc.stdout.splitlines(),
                                 ["FAIL setup: --username holds characters it cannot have",
                                  NOTE_LINE, "RESULT FAIL"])
                self.assertEqual(proc.returncode, 1)
        self.assertEqual(self.server.requests, [])

    def test_refused_base_urls_make_no_request_and_are_not_echoed(self):
        cases = (
            (self.base + " ", "the base URL holds characters it cannot have"),
            (self.base + "\t", "the base URL holds characters it cannot have"),
            (self.base + "\n", "the base URL holds characters it cannot have"),
            ("ftp://127.0.0.1:9", "the base URL is not an http or https URL"),
        )
        for value, reason in cases:
            with self.subTest(reason=reason):
                proc = run_sync(value, self.helper)
                self.assertEqual(proc.returncode, 1, proc.stdout + proc.stderr)
                self.assertEqual(proc.stdout.splitlines(),
                                 ["FAIL setup: " + reason, NOTE_LINE, "RESULT FAIL"])
                self.assertFalse(self.base in proc.stdout)
        self.assertEqual(self.server.requests, [])


class CleanTests(unittest.TestCase):
    def test_nul_is_refused_by_the_direct_checks(self):
        value, reason = sl.clean_password("pw\x00x")
        self.assertIsNone(value)
        self.assertEqual(reason, BAD_INSIDE)
        self.assertEqual(sl.clean_username("a\x00b"), "--username holds characters it cannot have")
        self.assertEqual(sl.clean_base("http://127.0.0.1:9\x00"),
                         "the base URL holds characters it cannot have")

    def test_a_clean_password_comes_back_stripped(self):
        self.assertEqual(sl.clean_password("  pw  "), ("pw", ""))


@needs_node
class SliceOfASecret(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.helper = _write_helper(Path(cls.tmp.name), STUB_HELPER_SRC, "helper.py")

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def test_no_eight_character_slice_of_a_secret_is_printed(self):
        password = "pw-" + secrets.token_hex(24)
        for label, break_check in (("clean", None), ("broken", "sync-push-stored")):
            with self.subTest(run=label):
                server = FakeSyncServer(break_check=break_check, probe_verifier=STUB_VERIFIER)
                base = server.start()
                try:
                    proc = run_sync(base, self.helper, password=password)
                finally:
                    server.stop()
                text = proc.stdout + proc.stderr
                self.assertNotIn("Traceback", text)
                values = [password] + secrets_of(server)
                leaked = [1 for value in values for piece in secret_slices(value) if piece in text]
                self.assertEqual(len(leaked), 0, "a slice of a secret is printed")


class CatchAll(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.helper = _write_helper(Path(cls.tmp.name), STUB_HELPER_SRC, "helper.py")

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def test_unexpected_error_in_a_check_is_one_check_line(self):
        marker = "marker-" + secrets.token_hex(8)

        def boom(session):
            raise RuntimeError(marker)

        patched = tuple(boom if fn is checks.check_8 else fn for fn in checks.CHECKS)
        buffer = io.StringIO()
        with mock.patch.object(checks, "CHECKS", patched), contextlib.redirect_stdout(buffer):
            code = e2e.selftest(self.helper)
        text = buffer.getvalue()
        self.assertEqual(code, 1)
        self.assertIn("FAIL sync-delete-repeat-noop: check error: RuntimeError", text.splitlines())
        self.assertEqual(text.splitlines()[-1], "RESULT FAIL")
        self.assertFalse(marker in text, "the exception message is printed")
        self.assertNotIn("Traceback", text)

    def test_unexpected_error_in_setup_names_the_class_only(self):
        marker = "marker-" + secrets.token_hex(8)

        def boom(session):
            raise RuntimeError(marker)

        buffer = io.StringIO()
        with mock.patch.object(sl, "_setup", boom), contextlib.redirect_stdout(buffer):
            code = e2e.selftest(self.helper)
        lines = buffer.getvalue().splitlines()
        self.assertEqual(code, 1)
        self.assertEqual(lines[:len(CHECK_NAMES)],
                         ["FAIL %s: setup: error: RuntimeError" % name for name in CHECK_NAMES])
        self.assertEqual(lines[-1], "RESULT FAIL")
        self.assertFalse(marker in buffer.getvalue(), "the exception message is printed")

    @needs_node
    def test_unexpected_error_outside_the_checks_is_one_fixed_run_line(self):
        marker = "marker-" + secrets.token_hex(8)

        def boom(raw):
            raise RuntimeError(marker)

        out, err = io.StringIO(), io.StringIO()
        with mock.patch.object(lib, "PASSWORD", PASSWORD), mock.patch.object(sl, "clean_base", boom), \
                contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = e2e.main(["http://127.0.0.1:9", "--crypto-helper", self.helper])
        self.assertEqual(code, 1)
        self.assertEqual(out.getvalue().splitlines(),
                         ["FAIL run: unexpected error RuntimeError", NOTE_LINE, "RESULT FAIL"])
        self.assertEqual(err.getvalue(), "")
        self.assertFalse(marker in out.getvalue())


if __name__ == "__main__":
    unittest.main()
