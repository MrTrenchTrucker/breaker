"""The heartbeat keeps ticking while the input is copied and while the archive is published (E1).

copy_input and publish_archive take an optional on_tick and call it after every chunk they write.
run_job hands its on_tick to both. COPY_CHUNK is made small so a 12-byte file is three chunks.

Run from the repository root:
    TMPDIR=/var/tmp PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/training/test_runner_heartbeat.py
"""

import os
import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

import test_runner
from test_runner import PopenShim, archive_body, make_job, scratch_harness, write_trainer

runner = test_runner.runner
PAYLOAD = b"abcdefghijkl"  # 12 bytes: three chunks of 4


class HeartbeatTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp(prefix="runner-heartbeat-", dir=os.environ.get("TMPDIR") or None))
        self.in_dir = self.root / "in"
        self.out_dir = self.root / "out"
        for folder in (self.in_dir, self.out_dir):
            folder.mkdir()
        self.scratch_root, self.chgrp_calls = scratch_harness(self, self.root)

    def test_copy_input_calls_on_tick_after_each_chunk(self):
        src = self.root / "src"
        src.mkdir()
        (src / "clip.bin").write_bytes(PAYLOAD)
        dst = self.root / "dst"
        dst.mkdir()
        ticks = []
        with mock.patch.object(runner, "COPY_CHUNK", 4):
            files, nbytes, skipped = runner.copy_input(str(src), str(dst), on_tick=lambda: ticks.append(1))
        self.assertEqual((dst / "clip.bin").read_bytes(), PAYLOAD)
        self.assertGreaterEqual(len(ticks), 3, ticks)

    def test_publish_archive_calls_on_tick_after_each_chunk(self):
        scratch_out = self.root / "scratch_out"
        scratch_out.mkdir()
        (scratch_out / runner.ARCHIVE).write_bytes(PAYLOAD)
        out_job = self.out_dir / "job"
        out_job.mkdir()
        ticks = []

        def on_tick():
            ticks.append((out_job / runner.PARTIAL).exists())

        with mock.patch.object(runner, "COPY_CHUNK", 4):
            out_fd = os.open(scratch_out, os.O_RDONLY | os.O_DIRECTORY)
            try:
                runner.publish_archive(out_fd, str(out_job), on_tick=on_tick)
            finally:
                os.close(out_fd)
        self.assertEqual((out_job / runner.ARCHIVE).read_bytes(), PAYLOAD)
        self.assertEqual(ticks, [True, True, True], ticks)

    def test_run_job_hands_its_on_tick_to_the_input_copy(self):
        make_job(self.in_dir, "job")
        (self.in_dir / "job" / "input" / "clip.bin").write_bytes(PAYLOAD)
        command = write_trainer(self.root, archive_body(0))
        spawned = []
        shim = PopenShim(before=lambda argv: spawned.append(1))
        before_spawn = []

        def on_tick():
            if not spawned:
                before_spawn.append(1)

        with mock.patch.object(runner, "COPY_CHUNK", 4):
            state = runner.run_job(
                "job", str(self.in_dir), str(self.out_dir), command, time.monotonic, time.sleep,
                on_tick=on_tick, popen=shim,
            )
        self.assertEqual(state, "done")
        self.assertGreaterEqual(len(before_spawn), 3, before_spawn)

    def test_run_job_hands_its_on_tick_to_the_publish(self):
        make_job(self.in_dir, "job")
        command = write_trainer(self.root, 'printf "%s" abcdefghijkl > "$2"\nexit 0\n')
        out_job = self.out_dir / "job"
        during_publish = []

        def on_tick():
            during_publish.append((out_job / runner.PARTIAL).exists())

        with mock.patch.object(runner, "COPY_CHUNK", 4):
            state = runner.run_job(
                "job", str(self.in_dir), str(self.out_dir), command, time.monotonic, time.sleep,
                on_tick=on_tick, popen=PopenShim(),
            )
        self.assertEqual(state, "done")
        self.assertGreaterEqual(sum(during_publish), 3, during_publish)


if __name__ == "__main__":
    unittest.main()
