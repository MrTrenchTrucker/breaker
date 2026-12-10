"""Scratch cleanup when the supervisor cannot delete what the trainer made (E2).

The trainer makes folders with mode 0700, which the root supervisor cannot list or delete. When
remove_tree raises PermissionError, scrub_scratch starts a cleanup as the trainer ids through the
same single spawn helper, waits a bounded time, and removes what is left. A normal run never starts
the cleanup.

Run from the repository root:
    TMPDIR=/var/tmp PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/training/test_runner_scrub.py
"""

import os
import sys
import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

import test_runner
from test_runner import PopenShim, archive_body, make_job, scratch_harness, write_trainer

runner = test_runner.runner


class ScrubTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp(prefix="runner-scrub-", dir=os.environ.get("TMPDIR") or None))
        self.in_dir = self.root / "in"
        self.out_dir = self.root / "out"
        for folder in (self.in_dir, self.out_dir):
            folder.mkdir()
        self.scratch_root, self.chgrp_calls = scratch_harness(self, self.root)

    def test_the_cleanup_after_a_refused_delete_goes_through_the_one_spawn_helper(self):
        make_job(self.in_dir, "job")
        command = write_trainer(self.root, archive_body(0))
        real_remove = runner.remove_tree
        calls = []

        def flaky_remove(path):
            calls.append(path)
            if len(calls) == 1:
                raise PermissionError(13, "denied: a folder made by the trainer")
            return real_remove(path)

        shim = PopenShim()
        with mock.patch.object(runner, "remove_tree", flaky_remove):
            try:
                state = runner.run_job(
                    "job", str(self.in_dir), str(self.out_dir), command, time.monotonic, time.sleep,
                    popen=shim,
                )
            except PermissionError as exc:
                state = repr(exc)
        self.assertEqual(state, "done")
        cleanup = [(argv, kwargs) for argv, kwargs in shim.calls if argv[0] == sys.executable]
        self.assertEqual(len(cleanup), 1, [argv[0] for argv, _ in shim.calls])
        self.assertEqual(cleanup[0][0][-1], str(self.scratch_root / "job-job"))
        for argv, kwargs in shim.calls:
            self.assertEqual(kwargs["user"], 10004, argv[0])
            self.assertEqual(kwargs["group"], 10004, argv[0])
        self.assertFalse((self.scratch_root / "job-job").exists())

    def test_a_normal_run_never_starts_the_cleanup(self):
        make_job(self.in_dir, "job")
        command = write_trainer(self.root, archive_body(0))
        shim = PopenShim()
        self.assertEqual(
            runner.run_job("job", str(self.in_dir), str(self.out_dir), command, time.monotonic, time.sleep,
                           popen=shim),
            "done",
        )
        self.assertEqual([argv[0] for argv, _ in shim.calls], [command])


if __name__ == "__main__":
    unittest.main()
