"""One break per check: the named check FAILs and every other check line stays PASS.

The break names must be the same tuple in the script and in the fake, and that tuple
must be the contract's check names.
"""

import tempfile
import unittest
from pathlib import Path

from test_sync_e2e_script import (CHECK_NAMES, STUB_HELPER_SRC, STUB_VERIFIER, FakeSyncServer,
                                  _write_helper, last_line, needs_node, run_sync, verdict_rows)
from prove_sync_lib import SYNC_CHECKS as SCRIPT_CHECKS  # noqa: E402
from sync_fake import SYNC_CHECKS as FAKE_CHECKS  # noqa: E402


class BreakNames(unittest.TestCase):
    def test_script_names_equal_fake_names(self):
        self.assertEqual(tuple(SCRIPT_CHECKS), tuple(FAKE_CHECKS))

    def test_fake_names_are_the_contract_names(self):
        self.assertEqual(tuple(FAKE_CHECKS), CHECK_NAMES)

    def test_an_unknown_break_name_is_refused(self):
        with self.assertRaises(ValueError):
            FakeSyncServer(break_check="sync-not-a-check")


@needs_node
class EachBreakFailsItsOwnCheckOnly(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.helper = _write_helper(Path(cls.tmp.name), STUB_HELPER_SRC, "helper.py")

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def test_each_break_moves_only_its_own_check(self):
        for name in FAKE_CHECKS:
            with self.subTest(break_check=name):
                server = FakeSyncServer(break_check=name, probe_verifier=STUB_VERIFIER)
                base = server.start()
                try:
                    proc = run_sync(base, self.helper)
                finally:
                    server.stop()
                self.assertEqual(proc.returncode, 1, proc.stdout + proc.stderr)
                self.assertEqual(last_line(proc), "RESULT FAIL")
                self.assertNotIn("Traceback", proc.stderr)
                rows = verdict_rows(proc)
                self.assertEqual([check for _, check, _ in rows], list(CHECK_NAMES))
                for status, check, reason in rows:
                    expected = "FAIL" if check == name else "PASS"
                    self.assertEqual(status, expected, msg=check + " " + reason)


@needs_node
class KeptRefusalBreak(unittest.TestCase):
    """A refused push kept by the fake makes only the store check of the second device FAIL."""

    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.helper = _write_helper(Path(cls.tmp.name), STUB_HELPER_SRC, "helper.py")

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def test_kept_refused_pushes_fail_the_second_device_store_check_only(self):
        server = FakeSyncServer(break_check="sync-push-refused-kept", probe_verifier=STUB_VERIFIER)
        base = server.start()
        try:
            proc = run_sync(base, self.helper)
        finally:
            server.stop()
        self.assertEqual(proc.returncode, 1, proc.stdout + proc.stderr)
        self.assertEqual(last_line(proc), "RESULT FAIL")
        expected = [("FAIL", "sync-second-device-sees-push", "a refused id is stored")
                    if name == "sync-second-device-sees-push" else ("PASS", name, "")
                    for name in CHECK_NAMES]
        self.assertEqual(verdict_rows(proc), expected)


if __name__ == "__main__":
    unittest.main()
