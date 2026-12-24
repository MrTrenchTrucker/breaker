"""A job folder that is gone, and the order of clearing and answering.

Standard library only; the harness and the popen shim come from test_runner. At most one short
/bin/sh trainer and its child are alive at once, each run with a timeout of a few seconds.
"""

import os
import shutil
import time
import unittest
from unittest import mock

from test_runner import PopenShim, SpoolTest, _gone, archive_body, make_job, runner, write_trainer


class GoneFolderTest(SpoolTest):
    def run_and_remove(self, job_id, remove_out):
        """Runs a sleeping trainer and removes the job folder once it runs, as the service does."""
        job = make_job(self.in_dir, job_id, timeout_s=5)
        command = write_trainer(self.root, archive_body(0, "sleep 30\n"))
        removed, beats = [], []
        real_kill = runner.kill_tree

        def kill_and_tick(proc, on_tick=None):
            answer = real_kill(proc)
            if on_tick is not None:
                on_tick()
            return answer

        def on_tick():
            beats.append(bool(removed))
            if not removed and len(beats) > 3:
                removed.append(time.monotonic())
                os.rename(job, self.in_dir / f".gone-{job_id}")
                if remove_out:
                    shutil.rmtree(self.out_dir / job_id)

        with mock.patch.object(runner, "kill_tree", kill_and_tick):
            state = runner.run_job(
                job_id, str(self.in_dir), str(self.out_dir), command, time.monotonic, time.sleep,
                on_tick=on_tick, killer=runner.kill_tree, popen=PopenShim(),
            )
        return state, removed, beats

    def test_a_job_folder_that_is_gone_is_a_cancel_and_the_scratch_is_cleared(self):
        state, removed, _ = self.run_and_remove("job", remove_out=False)
        self.assertEqual(state, "cancelled")
        self.assertLess(time.monotonic() - removed[0], 4.0)  # not the job's time limit
        self.assertFalse((self.scratch_root / "job-job").exists())
        self.assertTrue((self.out_dir / "job" / runner.CANCEL_ACK).exists())

    def test_with_the_out_folder_gone_too_the_run_ends_without_an_error(self):
        state, _, _ = self.run_and_remove("job", remove_out=True)
        self.assertEqual(state, "cancelled")
        self.assertFalse((self.scratch_root / "job-job").exists())
        self.assertFalse((self.out_dir / "job").exists())

    def test_no_heartbeat_between_the_removal_and_the_cleared_scratch(self):
        _, removed, beats = self.run_and_remove("job", remove_out=False)
        self.assertTrue(removed)
        self.assertGreater(len(beats), 0)
        self.assertNotIn(True, beats)


class ServeLoopTest(SpoolTest):
    """The runner's own loop (serve), with one short /bin/sh child at a time."""

    def serve_and_remove_the_first_job(self):
        """Serves two jobs; the first one's folder goes while its child runs, as the service does it."""
        pid_file = self.rec / "pid"
        first = make_job(self.in_dir, "first", timeout_s=5)
        command = write_trainer(self.root, (
            f'case "$1" in *job-first*) echo $$ > "{pid_file}"; exec sleep 30;; esac\n'
            'printf ARCHIVE > "$2"\n'
        ))
        removed, at_answer = [], {}
        real_write = runner._write_atomic

        def spy(path, data):
            job_id = os.path.basename(os.path.dirname(path))
            at_answer.setdefault((job_id, os.path.basename(path)), sorted(os.listdir(self.scratch_root)))
            return real_write(path, data)

        def sleeper(seconds):
            if not removed and pid_file.exists() and pid_file.read_text().strip():
                removed.append(time.monotonic())
                os.rename(first, self.in_dir / ".gone-first")
                make_job(self.in_dir, "second", timeout_s=5)
            time.sleep(min(seconds, 0.05))

        with mock.patch.object(runner, "_write_atomic", spy):
            runner.serve(str(self.in_dir), str(self.out_dir), command, sleeper=sleeper, cycles=2, popen=PopenShim())
        self.assertEqual(len(removed), 1)
        return int(pid_file.read_text()), time.monotonic() - removed[0], at_answer

    def test_serve_ends_the_child_clears_the_scratch_and_takes_the_next_job(self):
        pid, seconds, _ = self.serve_and_remove_the_first_job()
        self.assertTrue(_gone(pid), "the child of the removed job is still there")
        self.assertLess(seconds, 4.0)  # not the job's time limit
        self.assertEqual(os.listdir(self.scratch_root), [])
        self.assertEqual((self.out_dir / "second" / runner.ARCHIVE).read_bytes(), b"ARCHIVE")
        self.assertIn('"done"', (self.out_dir / "second" / "status").read_text(encoding="utf-8"))

    def test_the_scratch_is_empty_at_the_moment_cancel_ack_appears(self):
        _, _, at_answer = self.serve_and_remove_the_first_job()
        self.assertEqual(at_answer.get(("first", "cancel_ack")), [])
        self.assertEqual(at_answer.get(("first", "status")), [])


class ClearBeforeAnswerTest(SpoolTest):
    def answers(self, job_id, command, on_tick=None):
        """Every answer file written, with whether the job's scratch folder is still there."""
        scratch = self.scratch_root / f"job-{job_id}"
        seen = []
        real = runner._write_atomic

        def spy(path, data):
            seen.append((os.path.basename(path), scratch.exists()))
            return real(path, data)

        with mock.patch.object(runner, "_write_atomic", spy):
            self.run_job(job_id, command, on_tick=on_tick)
        return seen

    def test_the_scratch_is_gone_before_the_cancel_ack_and_the_status(self):
        job = make_job(self.in_dir, "job", timeout_s=3)
        command = write_trainer(self.root, archive_body(0, "sleep 30\n"))

        def on_tick():
            (job / "cancel").write_text("", encoding="utf-8")

        self.assertEqual(self.answers("job", command, on_tick), [("cancel_ack", False), ("status", False)])

    def test_the_scratch_is_gone_before_the_status_of_a_job_that_ends_on_its_own(self):
        make_job(self.in_dir, "job")
        command = write_trainer(self.root, archive_body(0))
        self.assertEqual(self.answers("job", command), [("status", False)])

    def test_the_scratch_is_gone_before_the_status_of_a_refused_input(self):
        make_job(self.in_dir, "job")
        with mock.patch.dict(os.environ, {runner.INPUT_FILES_ENV: "0"}):
            (self.in_dir / "job" / "input" / "wake" / "a.wav").write_bytes(b"clip")
            seen = self.answers("job", "/bin/false")
        self.assertEqual(seen, [("status", False)])

    def test_nothing_is_answered_until_a_scratch_that_would_not_go_is_gone(self):
        make_job(self.in_dir, "job")
        command = write_trainer(self.root, archive_body(0))
        real = runner.scrub_scratch
        calls = []

        def stubborn(path, popen):
            calls.append((self.out_dir / "job" / "status").exists())
            if len(calls) in (2, 3):  # the first call makes the folder; then two clearings fail
                return False
            return real(path, popen)

        pauses = []
        with mock.patch.object(runner, "scrub_scratch", stubborn):
            state = runner.run_job(
                "job", str(self.in_dir), str(self.out_dir), command, time.monotonic,
                lambda seconds: pauses.append(seconds) or time.sleep(0.01), popen=PopenShim(),
            )
        self.assertEqual(state, "done")
        self.assertEqual(calls, [False, False, False, False])
        self.assertEqual(pauses.count(runner.HEARTBEAT_S), 2)
        self.assertFalse((self.scratch_root / "job-job").exists())


class ScratchThatWillNotGoTest(SpoolTest):
    """A removal that raises, and one that never works. The clock and the pauses are made up."""

    def setUp(self):
        super().setUp()
        make_job(self.in_dir, "job")
        self.command = write_trainer(self.root, archive_body(0))
        self.now = [0.0]
        self.real = runner.scrub_scratch

    def sleeper(self, seconds):
        if seconds != runner.HEARTBEAT_S:
            time.sleep(0.01)  # the poll of the running trainer
            seconds = 0.01
        self.now[0] += seconds

    def serve(self, scrub):
        with mock.patch.object(runner, "scrub_scratch", scrub):
            runner.serve(str(self.in_dir), str(self.out_dir), self.command, clock=lambda: self.now[0],
                         sleeper=self.sleeper, cycles=1, popen=PopenShim())

    def answers(self):
        return [name for name in ("status", runner.CANCEL_ACK) if (self.out_dir / "job" / name).exists()]

    def test_a_removal_that_raises_twice_is_tried_again_with_no_answer_and_no_beat(self):
        seen = []

        def scrub(path, popen):
            seen.append((self.answers(), (self.out_dir / ".alive").stat().st_mtime_ns))
            time.sleep(0.02)  # so that a beat in between would have another time
            if len(seen) in (2, 3):  # the first call makes the folder
                raise OSError(39, "Directory not empty")
            return self.real(path, popen)

        self.serve(scrub)
        self.assertEqual(len(seen), 4)
        self.assertEqual(seen[2], seen[1])
        self.assertEqual(seen[3], seen[1])
        self.assertEqual(seen[3][0], [])
        self.assertEqual(self.answers(), ["status"])

    def test_a_scratch_that_never_goes_ends_the_runner_with_no_answer_and_no_beat(self):
        beats, started = [], []

        def scrub(path, popen):
            beats.append((self.out_dir / ".alive").stat().st_mtime_ns)
            started.append(self.now[0])
            time.sleep(0.005)
            if len(beats) == 1:
                return self.real(path, popen)
            return len(beats) > 200  # bounded: without a limit in the runner this test ends, and fails

        with self.assertRaises(SystemExit) as ended:
            self.serve(scrub)
        self.assertNotEqual(ended.exception.code, 0)
        self.assertEqual(self.answers(), [])
        self.assertEqual(len(set(beats[1:])), 1)
        self.assertEqual((self.out_dir / ".alive").stat().st_mtime_ns, beats[1])
        self.assertGreaterEqual(started[-1] - started[1], runner.SCRUB_GIVE_UP_S - runner.HEARTBEAT_S)
        self.assertLess(started[-1] - started[1], 2 * runner.SCRUB_GIVE_UP_S)


if __name__ == "__main__":
    unittest.main()
