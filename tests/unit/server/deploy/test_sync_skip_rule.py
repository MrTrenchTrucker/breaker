"""The skip rule of the sync script: a skip never reads as a plain pass.

Runs the script against the fake with the admin knob off (the isolation sub-check skips)
or with every check green, then reads the RESULT line and the exit code. The tally class
is checked directly as well.
"""

import contextlib
import io
import tempfile
import unittest
from pathlib import Path

from test_sync_e2e_script import (STUB_HELPER_SRC, STUB_VERIFIER, FakeSyncServer, _write_helper,
                                  last_line, needs_node, run_sync)
from prove_sync_lib import Tally  # noqa: E402

SKIP_PREFIX = "SKIP sync-refusals: "


def run_with(helper, extra=(), **knobs):
    server = FakeSyncServer(probe_verifier=STUB_VERIFIER, **knobs)
    base = server.start()
    try:
        return run_sync(base, helper, extra=extra)
    finally:
        server.stop()


@needs_node
class SkipRuleRuns(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.helper = _write_helper(Path(cls.tmp.name), STUB_HELPER_SRC, "helper.py")

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def test_skip_without_the_flag_is_incomplete_and_never_zero(self):
        proc = run_with(self.helper, admin=False)
        self.assertEqual(proc.returncode, 2, proc.stdout + proc.stderr)
        self.assertEqual(last_line(proc), "RESULT INCOMPLETE, skipped: 9")
        self.assertNotIn("RESULT PASS", proc.stdout.splitlines())

    def test_allow_skip_gives_pass_with_skip_and_never_a_bare_pass(self):
        proc = run_with(self.helper, extra=("--allow-skip", "9"), admin=False)
        self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        self.assertEqual(last_line(proc), "RESULT PASS WITH SKIP 9")
        self.assertNotIn("RESULT PASS", proc.stdout.splitlines())

    def test_fail_beats_skip_with_and_without_the_flag(self):
        for extra in ((), ("--allow-skip", "9")):
            with self.subTest(extra=extra):
                proc = run_with(self.helper, extra=extra, admin=False,
                                break_check="sync-push-stored")
                lines = proc.stdout.splitlines()
                self.assertEqual(proc.returncode, 1, proc.stdout + proc.stderr)
                self.assertEqual(last_line(proc), "RESULT FAIL")
                self.assertIn("FAIL sync-push-stored: push answered HTTP 200, want 204", lines)
                self.assertTrue(any(line.startswith(SKIP_PREFIX) for line in lines))

    def test_flag_naming_a_check_that_did_not_skip_is_refused(self):
        proc = run_with(self.helper, extra=("--allow-skip", "4"))
        self.assertEqual(proc.returncode, 2, proc.stdout + proc.stderr)
        self.assertEqual(last_line(proc),
                         "RESULT INCOMPLETE, --allow-skip names a check that did not skip: 4")

    def test_flag_naming_nine_on_a_green_run_is_refused(self):
        proc = run_with(self.helper, extra=("--allow-skip", "9"))
        self.assertEqual(proc.returncode, 2, proc.stdout + proc.stderr)
        self.assertEqual(last_line(proc),
                         "RESULT INCOMPLETE, --allow-skip names a check that did not skip: 9")

    def test_an_unused_flag_beside_a_used_one_is_refused(self):
        proc = run_with(self.helper, extra=("--allow-skip", "9", "--allow-skip", "4"), admin=False)
        self.assertEqual(proc.returncode, 2, proc.stdout + proc.stderr)
        self.assertEqual(last_line(proc),
                         "RESULT INCOMPLETE, --allow-skip names a check that did not skip: 4")

    def test_a_green_run_without_flags_is_a_bare_pass(self):
        proc = run_with(self.helper)
        self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        self.assertEqual(last_line(proc), "RESULT PASS")


class TallyRule(unittest.TestCase):
    def tally(self, statuses):
        tally = Tally()
        for number, status in enumerate(statuses, 1):
            tally.add(number, status, "x" if status != "PASS" else "")
        return tally

    def finish(self, statuses, allow_skip):
        buffer = io.StringIO()
        with contextlib.redirect_stdout(buffer):
            code = self.tally(statuses).finish(allow_skip)
        return code, buffer.getvalue().splitlines()[-1]

    def test_a_skip_without_the_flag_is_incomplete(self):
        statuses = ["PASS"] * 8 + ["SKIP", "PASS", "PASS"]
        self.assertEqual(self.finish(statuses, []), (2, "RESULT INCOMPLETE, skipped: 9"))

    def test_the_flag_turns_the_skip_into_pass_with_skip(self):
        statuses = ["PASS"] * 8 + ["SKIP", "PASS", "PASS"]
        self.assertEqual(self.finish(statuses, [9]), (0, "RESULT PASS WITH SKIP 9"))

    def test_a_fail_wins_over_a_skip(self):
        statuses = ["FAIL"] + ["PASS"] * 7 + ["SKIP", "PASS", "PASS"]
        self.assertEqual(self.finish(statuses, [9]), (1, "RESULT FAIL"))

    def test_all_pass_is_a_bare_pass(self):
        self.assertEqual(self.finish(["PASS"] * 11, []), (0, "RESULT PASS"))


if __name__ == "__main__":
    unittest.main()
