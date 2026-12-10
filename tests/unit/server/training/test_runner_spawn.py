"""The spawn seam of runner.py: the trainer is started with the trainer ids.

The spawn goes through the popen keyword. The first test passes PopenShim, which records the keyword
arguments and starts the trainer without the ids (a normal user cannot switch uid). The second test
runs a real trainer through PopenShim and reads back the file-size limit the child really got.

Run from the repository root:
    TMPDIR=/var/tmp PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/training/test_runner_spawn.py
"""

import os
import tempfile
import time
import unittest
from pathlib import Path

import test_runner
from test_runner import PopenShim, archive_body, make_job, write_trainer

runner = test_runner.runner


class SpawnTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp(prefix="runner-spawn-", dir=os.environ.get("TMPDIR") or None))
        self.in_dir = self.root / "in"
        self.out_dir = self.root / "out"
        self.rec = self.root / "rec"
        for folder in (self.in_dir, self.out_dir, self.rec):
            folder.mkdir()
        self.scratch_root, self.chgrp_calls = test_runner.scratch_harness(self, self.root)

    def run_with(self, job_id, command, shim):
        return runner.run_job(
            job_id, str(self.in_dir), str(self.out_dir), command, time.monotonic, time.sleep, popen=shim
        )

    def test_spawn_asks_for_the_trainer_ids_and_the_fixture_streams(self):
        make_job(self.in_dir, "job")
        command = write_trainer(self.root, archive_body(0))
        shim = PopenShim()
        self.assertEqual(self.run_with("job", command, shim), "done")
        self.assertEqual(len(shim.calls), 1)
        argv, kwargs = shim.calls[0]
        self.assertEqual(argv[0], command)
        self.assertEqual(kwargs["user"], 10004)
        self.assertEqual(kwargs["group"], 10004)
        self.assertEqual(kwargs["extra_groups"], [])
        self.assertEqual(kwargs["umask"], 0o007)
        self.assertIs(kwargs["start_new_session"], True)
        self.assertIs(kwargs["close_fds"], True)
        self.assertEqual(kwargs["stdin"], runner.subprocess.DEVNULL)
        self.assertEqual(kwargs["stdout"], runner.subprocess.DEVNULL)
        self.assertEqual(kwargs["stderr"], runner.subprocess.DEVNULL)
        self.assertTrue(callable(kwargs["preexec_fn"]))

    def test_the_trainer_ids_are_defined_once_as_a_pair(self):
        self.assertEqual(runner.TRAINER_IDS, (10004, 10004))

    def test_the_child_gets_the_file_size_limit_from_the_env_value(self):
        make_job(self.in_dir, "job")
        report = self.rec / "rlimit"
        command = write_trainer(
            self.root,
            "python3 -c \"import resource; open('%s', 'w').write(repr(resource.getrlimit(resource.RLIMIT_FSIZE)))\"\n"
            % report + archive_body(0),
        )
        old = os.environ.get("BREAKER_RUNNER_FSIZE_BYTES")
        os.environ["BREAKER_RUNNER_FSIZE_BYTES"] = "4096"
        try:
            self.assertEqual(self.run_with("job", command, PopenShim()), "done")
        finally:
            if old is None:
                del os.environ["BREAKER_RUNNER_FSIZE_BYTES"]
            else:
                os.environ["BREAKER_RUNNER_FSIZE_BYTES"] = old
        self.assertEqual(report.read_text(encoding="utf-8"), "(4096, 4096)")


if __name__ == "__main__":
    unittest.main()
