"""Refused out folders, the serve pause, and cancel_ack at a natural finish.

An out/<id> that already exists as a real folder is never reused: the job is refused, a failed
status is written into it when there is none, and the loop pauses instead of spinning. A cancel
file that is present when the trainer ends on its own gives a cancel_ack before the status.

Run from the repository root:
    TMPDIR=/var/tmp PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/training/test_runner_refusal.py
"""

import json
import os
import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

import test_runner
from test_runner import PopenShim, archive_body, make_job, scratch_harness, write_trainer

runner = test_runner.runner


class FinishedProc:
    """A trainer that has already exited with 0. Its first poll() runs on_poll (the cancel race)."""

    def __init__(self, on_poll):
        self.pid = 2147483646
        self.returncode = 0
        self.on_poll = on_poll

    def poll(self):
        self.on_poll()
        return self.returncode

    def wait(self, timeout=None):
        return self.returncode


class RefusalTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp(prefix="runner-refusal-", dir=os.environ.get("TMPDIR") or None))
        self.in_dir = self.root / "in"
        self.out_dir = self.root / "out"
        for folder in (self.in_dir, self.out_dir):
            folder.mkdir()
        self.scratch_root, self.chgrp_calls = scratch_harness(self, self.root)
        self.command = write_trainer(self.root, archive_body(0))

    def status(self, job_id):
        return json.loads((self.out_dir / job_id / "status").read_text(encoding="utf-8"))

    def test_a_planted_out_folder_is_refused_failed_and_the_trainer_is_not_started(self):
        make_job(self.in_dir, "job")
        (self.out_dir / "job").mkdir()
        shim = PopenShim()
        state = runner.run_job("job", str(self.in_dir), str(self.out_dir), self.command, time.monotonic,
                               time.sleep, popen=shim)
        self.assertIsNone(state)
        self.assertEqual(shim.calls, [])
        self.assertEqual(self.status("job"), {"state": "failed", "exit": 126})
        self.assertEqual(sorted(p.name for p in (self.out_dir / "job").iterdir()), ["status"])

    def test_serve_pauses_for_each_refused_job_and_the_next_good_job_still_runs(self):
        make_job(self.in_dir, "aaa")
        make_job(self.in_dir, "bbb")
        os.utime(self.in_dir / "aaa", ns=(1_000_000_000, 1_000_000_000))
        os.utime(self.in_dir / "bbb", ns=(2_000_000_000, 2_000_000_000))
        (self.out_dir / "aaa").mkdir()
        sleeps = []
        runner.serve(
            str(self.in_dir), str(self.out_dir), self.command,
            sleeper=sleeps.append, cycles=2, popen=PopenShim(),
        )
        self.assertEqual(self.status("aaa"), {"state": "failed", "exit": 126})
        self.assertEqual(self.status("bbb"), {"state": "done", "exit": 0})
        self.assertGreaterEqual(len(sleeps), 1, "a refused job must pause the loop")

    def test_a_leftover_publish_part_in_a_refused_folder_does_not_stop_the_next_run(self):
        make_job(self.in_dir, "stale")
        make_job(self.in_dir, "next")
        (self.out_dir / "stale").mkdir()
        (self.out_dir / "stale" / runner.PARTIAL).write_bytes(b"half a file")
        self.assertIsNone(runner.run_job("stale", str(self.in_dir), str(self.out_dir), self.command,
                                         time.monotonic, time.sleep, popen=PopenShim()))
        self.assertEqual(
            runner.run_job("next", str(self.in_dir), str(self.out_dir), self.command,
                           time.monotonic, time.sleep, popen=PopenShim()),
            "done",
        )
        self.assertEqual((self.out_dir / "next" / runner.ARCHIVE).read_bytes(), b"ARCHIVE")

    def run_natural_finish(self, job_id, cancel_during_exit):
        job = make_job(self.in_dir, job_id)
        cancel = job / "cancel"

        def on_poll():
            if cancel_during_exit and not cancel.exists():
                cancel.write_text("", encoding="utf-8")

        def fake_popen(argv, **kwargs):
            Path(argv[2]).write_bytes(b"ARCHIVE")
            return FinishedProc(on_poll)

        order = []
        real = runner._write_atomic

        def spy(path, data):
            order.append(os.path.basename(path))
            return real(path, data)

        with mock.patch.object(runner, "_write_atomic", spy):
            state = runner.run_job(
                job_id, str(self.in_dir), str(self.out_dir), self.command, time.monotonic, time.sleep,
                killer=lambda proc: ("fallback", {}), popen=fake_popen,
            )
        return state, order

    def test_a_cancel_present_at_natural_finish_writes_cancel_ack_before_status_and_stays_done(self):
        state, order = self.run_natural_finish("job", cancel_during_exit=True)
        self.assertEqual(state, "done")
        self.assertEqual(order, ["cancel_ack", "status"])
        self.assertTrue((self.out_dir / "job" / runner.CANCEL_ACK).exists())
        self.assertEqual(self.status("job"), {"state": "done", "exit": 0})

    def test_no_cancel_file_at_natural_finish_writes_no_cancel_ack(self):
        state, order = self.run_natural_finish("job", cancel_during_exit=False)
        self.assertEqual(state, "done")
        self.assertEqual(order, ["status"])
        self.assertFalse((self.out_dir / "job" / runner.CANCEL_ACK).exists())


if __name__ == "__main__":
    unittest.main()
