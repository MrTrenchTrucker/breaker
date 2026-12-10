"""Per-job scratch folder and input copy.

Each job gets SCRATCH/job-<id> (mode 2770, group = trainer gid) with input/ and out/ inside it. The
input clips are copied in without following links; the trainer is started on the copy, and the
scratch folder is removed after every job, also on error.

Run from the repository root:
    TMPDIR=/var/tmp PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/training/test_runner_scratch.py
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
GID = 10004


class ScratchTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp(prefix="runner-scratch-", dir=os.environ.get("TMPDIR") or None))
        self.in_dir = self.root / "in"
        self.out_dir = self.root / "out"
        self.rec = self.root / "rec"
        for folder in (self.in_dir, self.out_dir, self.rec):
            folder.mkdir()
        self.scratch_root, self.chgrp_calls = scratch_harness(self, self.root)

    def job_scratch(self, job_id):
        return self.scratch_root / f"job-{job_id}"

    def run_with(self, job_id, command, shim=None):
        return runner.run_job(
            job_id, str(self.in_dir), str(self.out_dir), command, time.monotonic, time.sleep,
            popen=shim if shim is not None else PopenShim(),
        )

    def test_make_scratch_is_2770_and_handed_to_the_trainer_group(self):
        path = Path(runner.make_scratch("job"))
        self.assertEqual(path, self.job_scratch("job"))
        for sub in (path, path / "input", path / "out"):
            self.assertEqual(stat.S_IMODE(os.stat(sub).st_mode), 0o2770, str(sub))
            self.assertIn((str(sub), -1, GID), self.chgrp_calls, str(sub))

    def test_copy_input_copies_regular_files_and_skips_links_and_fifos(self):
        src = self.root / "src"
        (src / "wake").mkdir(parents=True)
        (src / "wake" / "x.wav").write_bytes(b"\x00\x01wav")
        (src / "a.bin").write_bytes(b"model bytes")
        os.symlink("/etc/passwd", src / "link")
        os.mkfifo(src / "fifo")
        dst = self.root / "dst"
        dst.mkdir()
        result = {}

        def copy():
            result["out"] = runner.copy_input(str(src), str(dst))

        worker = threading.Thread(target=copy, daemon=True)
        worker.start()
        worker.join(5)
        self.assertFalse(worker.is_alive(), "the FIFO in the input blocked the copy")
        files, nbytes, skipped = result["out"]
        self.assertEqual((files, skipped), (2, 2))
        self.assertEqual(nbytes, len(b"model bytes") + len(b"\x00\x01wav"))
        self.assertEqual((dst / "a.bin").read_bytes(), b"model bytes")
        self.assertEqual(stat.S_IMODE(os.stat(dst / "a.bin").st_mode), 0o640)
        self.assertEqual((dst / "wake" / "x.wav").read_bytes(), b"\x00\x01wav")
        self.assertFalse(os.path.lexists(dst / "link"))
        self.assertFalse(os.path.lexists(dst / "fifo"))
        self.assertIn((str(dst / "a.bin"), -1, GID), self.chgrp_calls)

    def test_over_a_cap_the_job_fails_126_and_the_trainer_is_never_started(self):
        command = write_trainer(self.root, archive_body(0))
        caps = {
            "BREAKER_RUNNER_MAX_INPUT_FILES": "1",
            "BREAKER_RUNNER_MAX_INPUT_FILE_BYTES": "4",
            "BREAKER_RUNNER_MAX_INPUT_BYTES": "4",
        }
        for index, (name, value) in enumerate(caps.items()):
            with self.subTest(cap=name):
                job = f"capped{index}"
                clips = make_job(self.in_dir, job) / "input"
                (clips / "a.bin").write_bytes(b"12345678")
                (clips / "b.bin").write_bytes(b"12345678")
                shim = PopenShim()
                with mock.patch.dict(os.environ, {name: value}):
                    self.assertEqual(self.run_with(job, command, shim), "failed")
                self.assertEqual(shim.calls, [])
                status = json.loads((self.out_dir / job / "status").read_text(encoding="utf-8"))
                self.assertEqual(status, {"state": "failed", "exit": 126})
                self.assertFalse(self.job_scratch(job).exists())

    def test_a_leftover_scratch_folder_is_gone_before_the_spawn(self):
        make_job(self.in_dir, "job")
        command = write_trainer(self.root, archive_body(0))
        leftover = self.job_scratch("job") / "leftover.txt"
        leftover.parent.mkdir(parents=True)
        leftover.write_text("from an earlier run", encoding="utf-8")
        seen = []
        shim = PopenShim(before=lambda argv: seen.append(os.path.exists(leftover)))
        self.assertEqual(self.run_with("job", command, shim), "done")
        self.assertEqual(seen, [False])

    def test_the_trainer_gets_the_copied_input_the_scratch_out_and_a_scratch_home(self):
        make_job(self.in_dir, "job")
        command = write_trainer(self.root, archive_body(0))
        shim = PopenShim()
        self.assertEqual(self.run_with("job", command, shim), "done")
        argv, kwargs = shim.calls[0]
        scratch = self.job_scratch("job")
        self.assertEqual(argv[1], str(scratch / "input"))
        self.assertEqual(argv[2], str(scratch / "out" / runner.ARCHIVE))
        self.assertEqual(kwargs["env"]["TMPDIR"], str(scratch))
        self.assertEqual(kwargs["env"]["HOME"], str(scratch))

    def test_scratch_exists_during_the_run_and_is_removed_after_done_failed_and_error(self):
        (self.root / "bad").mkdir()
        command_ok = write_trainer(self.root, archive_body(0))
        command_bad = write_trainer(self.root / "bad", archive_body(3))  # write_trainer names trainer.sh
        for job, command, state in (("done", command_ok, "done"), ("failed", command_bad, "failed")):
            with self.subTest(outcome=state):
                make_job(self.in_dir, job)
                seen = []
                shim = PopenShim(before=lambda argv, j=job: seen.append(os.path.isdir(self.job_scratch(j))))
                self.assertEqual(self.run_with(job, command, shim), state)
                self.assertEqual(seen, [True])
                self.assertFalse(self.job_scratch(job).exists())

        make_job(self.in_dir, "raised")
        seen = []

        def raising(argv, **kwargs):
            seen.append(os.path.isdir(self.job_scratch("raised")))
            raise RuntimeError("spawn broke")

        with self.subTest(outcome="error"):
            with self.assertRaises(RuntimeError):
                runner.run_job(
                    "raised", str(self.in_dir), str(self.out_dir), command_ok, time.monotonic, time.sleep,
                    popen=raising,
                )
            self.assertEqual(seen, [True])
            self.assertFalse(self.job_scratch("raised").exists())


if __name__ == "__main__":
    unittest.main()
