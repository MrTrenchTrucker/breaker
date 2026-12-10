"""Publishing the trainer's archive from the scratch folder.

After a normal exit 0 the archive is copied from SCRATCH/job-<id>/out into the out folder, with
mode 0640, and only a regular, non-empty, capped file is accepted. Anything else ends the job
failed with exit 0 (the trainer's real code) and the reason goes to the log.

Run from the repository root:
    TMPDIR=/var/tmp PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/training/test_runner_publish.py
"""

import json
import os
import stat
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest import mock

import test_runner
from test_runner import PopenShim, archive_body, make_job, scratch_harness, write_trainer

runner = test_runner.runner
HANG_GUARD_S = 15


class PublishTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp(prefix="runner-publish-", dir=os.environ.get("TMPDIR") or None))
        self.in_dir = self.root / "in"
        self.out_dir = self.root / "out"
        for folder in (self.in_dir, self.out_dir):
            folder.mkdir()
        self.scratch_root, self.chgrp_calls = scratch_harness(self, self.root)

    def run_guarded(self, job_id, command):
        """run_job in a thread with a hang guard: a hang fails the test instead of stalling the run."""
        result = {}

        def work():
            result["state"] = runner.run_job(
                job_id, str(self.in_dir), str(self.out_dir), command, time.monotonic, time.sleep,
                popen=PopenShim(),
            )

        worker = threading.Thread(target=work, daemon=True)
        worker.start()
        worker.join(HANG_GUARD_S)
        self.assertFalse(worker.is_alive(), "the runner hung on the archive")
        return result["state"]

    def status(self, job_id):
        return json.loads((self.out_dir / job_id / "status").read_text(encoding="utf-8"))

    def test_regular_archive_is_published_with_mode_0640_and_identical_bytes(self):
        make_job(self.in_dir, "job")
        command = write_trainer(self.root, archive_body(0))
        self.assertEqual(self.run_guarded("job", command), "done")
        archive = self.out_dir / "job" / runner.ARCHIVE
        self.assertEqual(archive.read_bytes(), b"ARCHIVE")
        self.assertEqual(stat.S_IMODE(os.stat(archive).st_mode), 0o640)
        self.assertFalse((self.out_dir / "job" / runner.PARTIAL).exists())

    def assert_refused(self, job_id, command):
        self.assertEqual(self.run_guarded(job_id, command), "failed")
        self.assertEqual(self.status(job_id), {"state": "failed", "exit": 0})
        self.assertFalse(os.path.lexists(self.out_dir / job_id / runner.ARCHIVE))
        self.assertFalse(os.path.lexists(self.out_dir / job_id / runner.PARTIAL))

    def test_a_fifo_named_archive_is_refused_and_the_runner_does_not_hang(self):
        make_job(self.in_dir, "fifo")
        command = write_trainer(self.root, 'mkfifo "$2"\nexit 0\n')
        self.assert_refused("fifo", command)

    def test_a_symlink_archive_is_refused(self):
        make_job(self.in_dir, "link")
        command = write_trainer(self.root, 'ln -s /etc/hostname "$2"\nexit 0\n')
        self.assert_refused("link", command)

    def test_a_directory_named_archive_is_refused(self):
        make_job(self.in_dir, "dir")
        command = write_trainer(self.root, 'mkdir "$2"\nexit 0\n')
        self.assert_refused("dir", command)

    def test_a_zero_byte_archive_is_refused(self):
        make_job(self.in_dir, "zero")
        command = write_trainer(self.root, ': > "$2"\nexit 0\n')
        self.assert_refused("zero", command)

    def test_an_oversize_archive_is_refused_under_the_env_cap(self):
        make_job(self.in_dir, "big")
        command = write_trainer(self.root, archive_body(0))  # writes 7 bytes
        with mock.patch.dict(os.environ, {"BREAKER_RUNNER_MAX_ARCHIVE_BYTES": "4"}):
            self.assert_refused("big", command)

    def test_a_non_exit_zero_run_publishes_nothing(self):
        make_job(self.in_dir, "bad")
        command = write_trainer(self.root, archive_body(3))
        self.assertEqual(self.run_guarded("bad", command), "failed")
        self.assertEqual(self.status("bad"), {"state": "failed", "exit": 3})
        self.assertFalse(os.path.lexists(self.out_dir / "bad" / runner.ARCHIVE))


if __name__ == "__main__":
    unittest.main()
