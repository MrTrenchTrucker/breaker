"""Tests of the cleanup report (item 3).

cleanup() answers ok when both deletes answer 204, and one status per clause otherwise: the refused
code of each delete, and 0 for a request that is dropped. The script prints ONE info line from that
answer, before the RESULT line; the RESULT line and the exit code do not change.
Runs in process; the fake-driven tests answer the cleanup deletes through FakeTrainingServer.
"""

import contextlib
import io
import os
import secrets
import sys
import unittest
from pathlib import Path
from unittest import mock

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))  # the fixture sits beside this file
from training_stack_fake import FakeTrainingServer  # noqa: E402

BASE = HERE.parents[3]
SCRIPTS = BASE / "server/modules/deploy/scripts"
sys.path.insert(0, str(SCRIPTS))
import prove_training_e2e_stack as prove  # noqa: E402
import prove_training_stack_lib as lib  # noqa: E402

USER_TOKEN = "tok-user-" + secrets.token_urlsafe(24)
OTHER_TOKEN = "tok-other-" + secrets.token_urlsafe(24)
CHECKS = ["upload", "start-poll", "model", "refusal", "stop-by-delete"]
OK_LINE = "cleanup: ok"
BAD_LINE = "cleanup: the model could not be deleted: status 503"


def planted_run(entry):
    """Run main in process against a fake, plus an optional check (None adds none). Returns (rc, lines)."""
    server = FakeTrainingServer(USER_TOKEN, OTHER_TOKEN)
    server.start()
    out, plan = io.StringIO(), prove.PLAN + ((entry,) if entry else ())
    env = {"PROVE_USER_TOKEN": USER_TOKEN, "PROVE_OTHER_TOKEN": OTHER_TOKEN}
    try:
        with mock.patch.dict(os.environ, env), mock.patch.object(prove, "PLAN", plan), contextlib.redirect_stdout(out):
            rc = prove.main([server.base, "--interval", "0.05", "--timeout", "2"])
    finally:
        server.stop()
    return rc, out.getvalue().splitlines()


class CleanupNet:
    """A net whose DELETEs answer the scripted codes for the samples path and for the model path.
    drop names the paths whose DELETE raises, as a dropped request does."""

    def __init__(self, samples=204, model=204, drop=()):
        self.codes = {"samples": samples, "model": model}
        self.drop = set(drop)
        self.deletes = []

    def request(self, method, path, token=None, body=None):
        if method == "DELETE":
            what = "samples" if path.endswith("samples") else "model"
            self.deletes.append(what)
            if what in self.drop:
                raise lib.RequestFailed()
            return self.codes[what], {}, b""
        return 200, {}, b"{}"


def _ctx():
    return {"user": USER_TOKEN, "other": OTHER_TOKEN, "interval": 0.01, "timeout": 1.0}


class CleanupReport(unittest.TestCase):
    longMessage = False

    def test_cleanup_returns_ok_when_both_deletes_answer_204(self):
        """Catches a cleanup that answers not-ok on a clean account."""
        net = CleanupNet()
        self.assertEqual(lib.cleanup(net, _ctx()), (True, {"samples": 204, "model": 204}))
        self.assertEqual(net.deletes, ["samples", "model"])

    def test_cleanup_names_the_samples_clause_status_when_only_samples_is_refused(self):
        """Catches a cleanup that swaps the clauses, or that answers one shared status for both."""
        net = CleanupNet(samples=503)
        self.assertEqual(lib.cleanup(net, _ctx()), (False, {"samples": 503, "model": 204}))

    def test_cleanup_names_the_model_clause_status_when_only_model_is_refused(self):
        """Catches a cleanup that swaps the clauses, or that answers one shared status for both."""
        net = CleanupNet(model=503)
        self.assertEqual(lib.cleanup(net, _ctx()), (False, {"samples": 204, "model": 503}))

    def test_cleanup_names_each_clause_with_its_own_status_when_both_deletes_are_refused(self):
        """Catches a cleanup that keeps one code for both clauses, the first or the last, instead
        of one status per clause."""
        net = CleanupNet(samples=500, model=503)
        self.assertEqual(lib.cleanup(net, _ctx()), (False, {"samples": 500, "model": 503}))

    def test_cleanup_reports_a_dropped_request_as_status_0(self):
        """Catches a cleanup that lets a dropped request raise out of it, or that answers None
        for a dropped request instead of status 0."""
        net = CleanupNet(drop=("samples", "model"))
        self.assertEqual(lib.cleanup(net, _ctx()), (False, {"samples": 0, "model": 0}))

    def test_cleanup_reports_a_dropped_delete_as_status_0_beside_a_refused_clause(self):
        """Catches a cleanup that answers one shared status when one clause is dropped and the
        other is refused."""
        net = CleanupNet(samples=503, drop=("model",))
        self.assertEqual(lib.cleanup(net, _ctx()), (False, {"samples": 503, "model": 0}))


class CleanupLineInARun(unittest.TestCase):
    longMessage = False

    def _run(self, break_):
        """One full run of the script against the fake; returns (rc, stdout lines)."""
        server = FakeTrainingServer(USER_TOKEN, OTHER_TOKEN, break_)
        self.addCleanup(server.stop)
        server.start()
        out = io.StringIO()
        env = {"PROVE_USER_TOKEN": USER_TOKEN, "PROVE_OTHER_TOKEN": OTHER_TOKEN}
        argv = [server.base, "--interval", "0.05", "--timeout", "2"]
        with mock.patch.dict(os.environ, env), contextlib.redirect_stdout(out):
            rc = prove.main(argv)
        return rc, out.getvalue().splitlines()

    def test_the_cleanup_line_is_the_only_extra_line_a_run_prints(self):
        """Catches a run that prints more than the one cleanup line beside its check and RESULT lines."""
        rc, lines = self._run(None)
        self.assertEqual((rc, lines[-1]), (0, "RESULT PASS"))
        self.assertEqual([x for x in lines if x[:5] in ("PASS ", "FAIL ")],
                         ["PASS " + n for n in CHECKS])
        self.assertEqual(len(lines), len(CHECKS) + 2)  # the five check lines, the cleanup line, RESULT
        self.assertEqual(lines.count(OK_LINE), 1)
        self.assertLess(lines.index(OK_LINE), lines.index("RESULT PASS"))

    def test_a_run_whose_cleanup_is_refused_prints_the_status_line_and_nothing_else_changes(self):
        """Catches a cleanup report that changes the RESULT line, the exit code, or the check lines."""
        rc, lines = self._run("BREAK_CLEANUP_REFUSED")
        self.assertEqual((rc, lines[-1]), (0, "RESULT PASS"))
        self.assertEqual(lines.count(BAD_LINE), 1)
        self.assertLess(lines.index(BAD_LINE), lines.index("RESULT PASS"))
        self.assertEqual(len(lines), len(CHECKS) + 2)
        self.assertEqual([x for x in lines if x[:5] in ("PASS ", "FAIL ")],
                         ["PASS " + n for n in CHECKS])
        self.assertNotIn(USER_TOKEN, "\n".join(lines))

    def test_a_cleanup_refusing_both_deletes_prints_two_clauses_joined_with_semicolons(self):
        """Catches a cleanup report that prints one shared status line, names only one clause, or
        joins the two clauses with anything but '; '."""
        server = FakeTrainingServer(USER_TOKEN, OTHER_TOKEN)
        self.addCleanup(server.stop)
        server.start()
        scripted = (False, {"samples": 500, "model": 503})
        joined = ("cleanup: the samples could not be deleted: status 500;"
                  " cleanup: the model could not be deleted: status 503")
        out = io.StringIO()
        env = {"PROVE_USER_TOKEN": USER_TOKEN, "PROVE_OTHER_TOKEN": OTHER_TOKEN}
        argv = [server.base, "--interval", "0.05", "--timeout", "2"]
        with mock.patch.object(prove.lib, "cleanup", lambda net, ctx: scripted), \
                mock.patch.dict(os.environ, env), contextlib.redirect_stdout(out):
            rc = prove.main(argv)
        lines = out.getvalue().splitlines()
        self.assertEqual(rc, 0)
        self.assertEqual(lines[-1], "RESULT PASS")
        self.assertEqual(lines.count(joined), 1)
        self.assertLess(lines.index(joined), lines.index("RESULT PASS"))
        self.assertEqual(len(lines), len(CHECKS) + 2)

    def test_cleanup_line_present_on_all_pass(self):
        """Fails when the cleanup line is missing from an all-PASS run."""
        rc, lines = planted_run(None)
        self.assertEqual(rc, 0)
        self.assertIn("cleanup: ok", lines, str(lines))

    def test_cleanup_line_directly_before_result(self):
        """Fails when the cleanup line is missing or does not sit directly before the RESULT line."""
        rc, lines = planted_run(None)
        self.assertEqual(rc, 0)
        self.assertEqual(lines[-1], "RESULT PASS", str(lines))
        self.assertEqual(lines[-2], "cleanup: ok", str(lines))


if __name__ == "__main__":
    unittest.main()
