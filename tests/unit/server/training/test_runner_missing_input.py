"""serve() keeps going past a malformed job: a job folder with job.json and no input folder.

Job "aaa" (oldest) has job.json but no input/ folder. Job "bbb" is complete. serve() runs with a
fake sleeper (no real pause), the popen shim, and enough cycles for both jobs. Checks: serve
returns normally; "bbb" ends done; "aaa" ends with a status other than done (its actual outcome is
recorded in the failure message); no scratch folder is left behind.

Control: this pins existing behaviour (serve logs a job's exception and continues). A mutant copy
of runner.py whose serve() re-raises must turn it red: see RUNNER_SRC in test_runner.py.

Run from the repository root:
    TMPDIR=/var/tmp PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/training/test_runner_missing_input.py
"""

import json
import logging
import os
import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

import test_runner
from test_runner import PopenShim, archive_body, make_job, scratch_harness, write_trainer

runner = test_runner.runner


class _Capture(logging.Handler):
    """Keeps every record the runner logs, so a test can see whether a traceback was logged."""

    def __init__(self):
        super().__init__(level=logging.DEBUG)
        self.records = []

    def emit(self, record):
        self.records.append(record)


class MissingInputTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp(prefix="runner-missing-input-", dir=os.environ.get("TMPDIR") or None))
        self.in_dir = self.root / "in"
        self.out_dir = self.root / "out"
        for folder in (self.in_dir, self.out_dir):
            folder.mkdir()
        self.scratch_root, self.chgrp_calls = scratch_harness(self, self.root)
        self.command = write_trainer(self.root, archive_body(0))
        self.capture = _Capture()
        self.logger = logging.getLogger("breaker.runner")
        self.logger.addHandler(self.capture)
        self.addCleanup(self.logger.removeHandler, self.capture)

    def status(self, job_id):
        path = self.out_dir / job_id / "status"
        if not path.exists():
            return None
        return json.loads(path.read_text(encoding="utf-8"))

    def make_bad_job(self):
        """A job folder with job.json and no input folder, the oldest of the spool."""
        bad = self.in_dir / "aaa"
        bad.mkdir()
        (bad / "job.json").write_text(json.dumps({"version": 1, "timeout_s": 3}), encoding="utf-8")
        os.utime(bad, ns=(1_000_000_000, 1_000_000_000))
        return bad

    def test_a_job_with_no_input_folder_is_refused_on_its_first_attempt_with_one_log_line(self):
        self.make_bad_job()
        try:
            state = runner.run_job("aaa", str(self.in_dir), str(self.out_dir), self.command,
                                   time.monotonic, time.sleep, popen=PopenShim())
        except Exception as exc:  # an AssertionError, so the red names the cause
            self.fail("run_job() raised on the first attempt: %s: %s" % (type(exc).__name__, exc))
        self.assertEqual("failed", state)
        self.assertEqual({"state": "failed", "exit": 126}, self.status("aaa"))
        self.assertEqual([], [r for r in self.capture.records if r.exc_info], "no traceback may be logged")
        errors = [r for r in self.capture.records if r.levelno >= logging.ERROR]
        self.assertEqual(1, len(errors), [r.getMessage() for r in errors])
        self.assertIn("input folder is missing", errors[0].getMessage())

    def test_serve_refuses_the_missing_input_job_and_the_next_job_is_done_with_no_scratch_left(self):
        self.make_bad_job()
        good = make_job(self.in_dir, "bbb")
        os.utime(good, ns=(2_000_000_000, 2_000_000_000))
        try:
            runner.serve(str(self.in_dir), str(self.out_dir), self.command,
                         sleeper=lambda seconds: None, cycles=4, popen=PopenShim())
        except Exception as exc:
            self.fail("serve() raised: %s: %s" % (type(exc).__name__, exc))
        self.assertEqual({"state": "failed", "exit": 126}, self.status("aaa"))
        self.assertEqual({"state": "done", "exit": 0}, self.status("bbb"))
        self.assertEqual([], [r for r in self.capture.records if r.exc_info], "no traceback may be logged")
        self.assertEqual([], sorted(p.name for p in self.scratch_root.iterdir()))

    def test_serve_keeps_serving_after_an_unexpected_exception_from_one_job(self):
        # Control for the generic handler in serve(): one job raises once, the loop logs it and goes on.
        # A serve() that re-raises (the mutant) must turn this red.
        planted = make_job(self.in_dir, "ccc")
        os.utime(planted, ns=(1_000_000_000, 1_000_000_000))
        good = make_job(self.in_dir, "bbb")
        os.utime(good, ns=(2_000_000_000, 2_000_000_000))
        real = runner.run_job
        calls = []

        def flaky(job_id, *args, **kwargs):
            calls.append(job_id)
            if job_id == "ccc" and calls.count("ccc") == 1:
                raise RuntimeError("planted unexpected failure")
            return real(job_id, *args, **kwargs)

        with mock.patch.object(runner, "run_job", flaky):
            try:
                runner.serve(str(self.in_dir), str(self.out_dir), self.command,
                             sleeper=lambda seconds: None, cycles=4, popen=PopenShim())
            except Exception as exc:
                self.fail("serve() re-raised the job's exception: %s: %s" % (type(exc).__name__, exc))
        self.assertEqual({"state": "done", "exit": 0}, self.status("ccc"))
        self.assertEqual({"state": "done", "exit": 0}, self.status("bbb"))
        self.assertTrue(any(r.exc_info for r in self.capture.records), "the generic handler logs the traceback")

    def test_a_job_with_no_input_folder_does_not_stop_serve_or_the_next_job(self):
        bad = self.in_dir / "aaa"
        bad.mkdir()
        (bad / "job.json").write_text(json.dumps({"version": 1, "timeout_s": 3}), encoding="utf-8")
        os.utime(bad, ns=(1_000_000_000, 1_000_000_000))
        good = make_job(self.in_dir, "bbb")
        os.utime(good, ns=(2_000_000_000, 2_000_000_000))

        sleeps = []
        try:
            runner.serve(
                str(self.in_dir), str(self.out_dir), self.command,
                sleeper=sleeps.append, cycles=6, popen=PopenShim(),
            )
        except Exception as exc:  # an AssertionError, so the red names the cause
            self.fail("serve() raised instead of returning: %s: %s" % (type(exc).__name__, exc))

        self.assertEqual(self.status("bbb"), {"state": "done", "exit": 0})
        self.assertTrue((self.out_dir / "bbb" / runner.ARCHIVE).exists())

        a_outcome = self.status("aaa")
        self.assertIsNotNone(a_outcome, "the malformed job must end with a status file")
        self.assertNotEqual("done", a_outcome.get("state"), "A's actual outcome: %r" % (a_outcome,))

        leftovers = sorted(p.name for p in self.scratch_root.iterdir())
        self.assertEqual([], leftovers, "no scratch folder may be left behind")


if __name__ == "__main__":
    unittest.main()
