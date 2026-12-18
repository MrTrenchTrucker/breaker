"""Failure, restore, rerun and training-switch tests for scripts/rotate-service-key.sh.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p 'test_rotate_service_key_recovery.py'
"""
import os
import signal
import subprocess
import time
import unittest

from rotate_service_key_fixture import (
    OLD_KEY, PS_CALL, RECREATE, REAL_MV, RotateHarness)

KEYS = ["stack.env", "sync-api-service-key"]
COPY_PREFIX = ".rotate-service-key.old."
ENV_COPY_PREFIX = ".rotate-service-key.prior-env."

# Counts the mv calls that write the env file; fails from the STUB_ENV_MV_FAIL_AT-th one.
MV_ENV_COUNT = """#!/bin/sh
case "$2" in
    */stack.env)
        n=$(cat "$STUB_ENV_MV_COUNT" 2>/dev/null || echo 0)
        n=$((n + 1))
        echo "$n" > "$STUB_ENV_MV_COUNT"
        if [ "$n" -ge "$STUB_ENV_MV_FAIL_AT" ]; then exit 1; fi
        ;;
esac
exec "REAL_MV_PATH" "$@"
""".replace("REAL_MV_PATH", REAL_MV)

# Marks the key-file move and then waits, so the run can be killed right after the rename.
MV_PARK = """#!/bin/sh
"REAL_MV_PATH" "$@" || exit $?
case "$2" in
    */sync-api-service-key) : > "$STUB_PARK_MARK"; sleep 3 ;;
esac
exit 0
""".replace("REAL_MV_PATH", REAL_MV)


class Recovery(RotateHarness):

    def put_mv(self, text):
        path = self.bin / "mv"
        path.write_text(text, encoding="utf-8")
        os.chmod(str(path), 0o755)

    def listing(self):
        return sorted(os.listdir(str(self.etc)))

    def leftovers(self):
        return [name for name in self.listing() if name not in KEYS]

    def key_text(self):
        return self.key.read_text(encoding="utf-8").rstrip("\n")


class RestoreOrder(Recovery):

    def test_env_restore_failure_leaves_key_and_env_agreeing_and_says_the_stack_is_down(self):
        self.put_mv(MV_ENV_COUNT)
        counter = self.tmp / "envmv.count"
        r = self.run_rotate(extra={"STUB_FAIL": RECREATE,
                                   "STUB_ENV_MV_COUNT": str(counter),
                                   "STUB_ENV_MV_FAIL_AT": "2"})
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertEqual(self.env_value(), self.key_text(),
                         "key file and env line differ after the refusal")
        self.assertIn("the key file and the env line both hold the new key; "
                      "the stack is stopped: start it by hand", r.stderr)
        self.assertFalse(OLD_KEY in r.stdout + r.stderr, "the old key reached the output")

    def test_failed_move_back_leaves_no_copy_of_the_old_key_and_states_both_files(self):
        r = self.run_rotate(extra={"STUB_FAIL": RECREATE,
                                   "STUB_MV_FAIL": COPY_PREFIX})
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertEqual(self.leftovers(), [], "a copy of the old key is left beside the key file")
        self.assertEqual(self.env_value(), self.key_text(),
                         "key file and env line differ after the refusal")
        self.assertIn("the old key file could not be put back: the key file and the env line "
                      "both hold the new key; the stack is stopped: start it by hand", r.stderr)


class LeftoverCopy(Recovery):

    def test_a_crash_after_the_key_rename_makes_a_rerun_refuse_with_the_real_copy_named(self):
        self.put_mv(MV_PARK)
        park = self.tmp / "park.mark"
        proc = subprocess.Popen(["sh", str(self.script), "--env-file", str(self.env)],
                                stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
                                env=self.base_env({"STUB_PARK_MARK": str(park)}),
                                cwd=str(self.tmp), start_new_session=True)
        try:
            deadline = time.monotonic() + 30
            while not park.exists() and proc.poll() is None and time.monotonic() < deadline:
                time.sleep(0.02)
            self.assertTrue(park.exists(), "the run never reached the parked move")
            os.killpg(proc.pid, signal.SIGKILL)
            proc.communicate(timeout=30)
        finally:
            if proc.poll() is None:
                proc.kill()
                proc.communicate()
        copies = [name for name in self.listing() if name.startswith(COPY_PREFIX)]
        self.assertEqual(len(copies), 1, self.listing())
        copy = self.etc / copies[0]
        self.assertEqual(copy.read_text(encoding="utf-8").rstrip("\n"), OLD_KEY)
        env_copies = [name for name in self.listing() if name.startswith(ENV_COPY_PREFIX)]
        self.assertEqual(len(env_copies), 1, self.listing())
        env_copy = self.etc / env_copies[0]
        before = self.snapshot()
        calls = len(self.docker_lines())
        r = self.run_rotate()
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("a copy of the old key is left beside the key file (%s)" % copy, r.stderr)
        self.assertIn("mv '%s' '%s'" % (copy, self.key), r.stderr)
        self.assertIn("rm -f '%s'" % copy, r.stderr)
        self.assertIn("a copy of the env file is left beside the env file (%s)" % env_copy, r.stderr)
        self.assertEqual(len(self.docker_lines()), calls, "the rerun called docker")
        self.assertTrue(self.snapshot() == before, "the key or env file changed on the refusal")
        self.assertEqual(self.listing(), sorted(KEYS + copies + env_copies))
        self.assertFalse(OLD_KEY in r.stdout + r.stderr, "the old key reached the output")

    def test_a_planted_copy_makes_a_rerun_refuse_and_changes_nothing(self):
        copy = self.etc / (COPY_PREFIX + "4242")
        copy.write_text(OLD_KEY + "\n", encoding="utf-8")
        os.chmod(str(copy), 0o600)
        before = self.snapshot()
        r = self.run_rotate()
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("mv '%s' '%s'" % (copy, self.key), r.stderr)
        self.assertIn("rm -f '%s'" % copy, r.stderr)
        self.assertEqual(self.tails(), [], self.log_text())
        self.assertTrue(self.snapshot() == before, "the key or env file changed")
        self.assertTrue(copy.exists(), "the copy was removed by a refusal")


class TrainingContainer(Recovery):

    def test_refuses_when_a_training_container_runs_with_the_switch_off(self):
        before = self.snapshot()
        r = self.run_rotate(extra={"STUB_PS_OUT": "training"})
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("the training container is running", r.stderr)
        self.assertEqual([line for line in self.docker_lines() if not line.endswith(PS_CALL)],
                         [], self.log_text())
        self.assertEqual(self.tails(), [], self.log_text())
        self.assertTrue(self.snapshot() == before, "the key or env file changed on a refusal")

    def test_refuses_when_the_running_containers_cannot_be_read(self):
        before = self.snapshot()
        r = self.run_rotate(extra={"STUB_PS_RC": "1"})
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("the running containers could not be read", r.stderr)
        self.assertEqual(self.tails(), [], self.log_text())
        self.assertTrue(self.snapshot() == before, "the key or env file changed on a refusal")


class SignalDuringEnvWrite(Recovery):

    def test_a_signal_during_the_env_write_leaves_no_temp_file(self):
        # The signal lands in the chown of the env temp file, after the key has been
        # renamed and before the env line is written: the restore must remove the temp file.
        before = self.snapshot()
        r = self.run_and_signal(".rotate-service-key.env.", via="STUB_CHOWN_BLOCK")
        self.assertIn("interrupted by a signal", r.stderr, r.stdout + r.stderr)
        temps = [name for name in self.listing() if name.startswith(".rotate-service-key.env.")]
        self.assertEqual(temps, [], "a temp file with key text is left in the env folder")
        self.assert_restored(r, before, "the old key and its env line are back")


if __name__ == "__main__":
    unittest.main()
