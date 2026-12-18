"""Tests for scripts/rotate-service-key.sh, run through rotate_service_key_fixture.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p 'test_rotate_service_key.py'
"""
import os
import re
import unittest

from rotate_service_key_fixture import (
    KEY_UID, ENV_OWNER, OLD_KEY, RECREATE, TAILS, WHISPER, RotateHarness)


class RotateRefusals(RotateHarness):

    def test_usage_error_for_an_unknown_option_exits_2_and_touches_nothing(self):
        before = self.snapshot()
        r = self.run_rotate("--bogus")
        self.assertEqual(r.returncode, 2, r.stdout + r.stderr)
        self.assertIn("usage: rotate-service-key.sh [--env-file FILE] [--host-key FILE]", r.stderr)
        self.assertEqual(self.docker_lines(), [], self.log_text())
        self.assertTrue(self.snapshot() == before, "the key or env file changed on a usage error")

    def test_refuses_a_42_character_key_and_changes_nothing(self):
        self.set_key(b"A" * 42 + b"\n", env_value="A" * 42)
        before = self.snapshot()
        r = self.run_rotate()
        self.assert_refused(r, "is not 43 characters", before)

    def test_refuses_a_44_character_key_without_a_newline_and_changes_nothing(self):
        self.set_key(b"A" * 44, env_value="A" * 44)
        before = self.snapshot()
        r = self.run_rotate()
        self.assert_refused(r, "is not 43 characters", before)

    def test_refuses_a_45_character_key_and_changes_nothing(self):
        self.set_key(b"A" * 45, env_value="A" * 45)
        before = self.snapshot()
        r = self.run_rotate()
        self.assert_refused(r, "is not 43 characters", before)

    def test_refuses_a_key_file_with_mode_0640_and_changes_nothing(self):
        self.set_key(OLD_KEY.encode("utf-8") + b"\n", mode=0o640)
        before = self.snapshot()
        r = self.run_rotate()
        self.assert_refused(r, "mode is not 0600", before)

    def test_refuses_a_symbolic_link_to_a_valid_key_and_changes_nothing(self):
        real = self.etc / "real-key"
        os.replace(str(self.key), str(real))
        os.symlink(str(real), str(self.key))
        before = self.snapshot()
        r = self.run_rotate()
        self.assert_refused(r, "missing or a link", before)

    def test_refuses_an_env_line_that_differs_from_the_key_file(self):
        self.set_key(OLD_KEY.encode("utf-8") + b"\n", env_value="B" * 43)
        before = self.snapshot()
        r = self.run_rotate()
        self.assert_refused(r, "the service key file does not match %s" % WHISPER,
                            before, "B" * 43)

    def test_refuses_an_empty_env_line_while_the_key_file_is_present(self):
        self.set_key(OLD_KEY.encode("utf-8") + b"\n", env_value="")
        before = self.snapshot()
        r = self.run_rotate()
        self.assert_refused(r, "is empty", before)

    def test_refuses_when_there_is_no_key_file(self):
        os.replace(str(self.key), str(self.etc / "parked-key"))
        before = self.snapshot()
        r = self.run_rotate()
        self.assert_refused(r, "missing or a link", before)

    def test_refuses_an_env_file_that_is_not_0600(self):
        self.set_key(OLD_KEY.encode("utf-8") + b"\n", env_mode=0o644)
        before = self.snapshot()
        r = self.run_rotate()
        self.assert_refused(r, "ENV_FILE mode is not 0600", before)

    def test_refuses_when_the_compose_file_is_missing(self):
        os.replace(str(self.compose), str(self.deploy / "parked-compose.yml"))
        before = self.snapshot()
        r = self.run_rotate()
        self.assert_refused(r, "the compose file is missing", before)

    def test_refuses_while_the_training_switch_is_on_and_changes_nothing(self):
        self.set_key(OLD_KEY.encode("utf-8") + b"\n", training="on")
        before = self.snapshot()
        r = self.run_rotate()
        self.assert_refused(r, "while BREAKER_TRAINING is on", before)


# Every docker, mv, cp, chown, chmod and rm call the stubs log carries the host key's presence.
CHECKED_TOOLS = ("docker", "mv", "cp", "chown", "chmod", "rm")


def assert_key_present_at_every_call(case):
    """Each checked call line is followed by 'host-key present'; all six kinds occur."""
    lines = case.log_text().splitlines()
    calls = [i for i, line in enumerate(lines) if line.split(" ", 1)[0] in CHECKED_TOOLS]
    case.assertEqual({lines[i].split(" ", 1)[0] for i in calls}, set(CHECKED_TOOLS), case.log_text())
    for i in calls:
        case.assertEqual(lines[i + 1:i + 2], ["host-key present"], lines[i] + "\n" + case.log_text())


class RotateHappyPath(RotateHarness):

    def setUp(self):
        super().setUp()
        self.before = self.snapshot()
        self.r = self.run_rotate()
        self.assertEqual(self.r.returncode, 0, self.r.stdout + self.r.stderr)
        self.new = self.key.read_text(encoding="utf-8").rstrip("\n")

    def test_rotates_to_a_new_43_character_key_at_mode_0600(self):
        self.assertTrue(self.new != OLD_KEY, "the new key equals the old key")
        self.assertTrue(re.fullmatch(r"[A-Za-z0-9_-]{43}", self.new) is not None,
                        "the new key is not 43 URL-safe characters")
        self.assertEqual(os.stat(str(self.key)).st_mode & 0o777, 0o600)

    def test_the_key_file_is_replaced_by_rename_and_never_missing(self):
        self.assertNotEqual(os.stat(str(self.key)).st_ino, self.before[1])
        self.assertEqual(sorted(os.listdir(str(self.etc))), ["stack.env", "sync-api-service-key"])
        self.assertNotIn("host-key absent", self.log_text())
        assert_key_present_at_every_call(self)

    def test_the_whisper_env_line_equals_the_new_key(self):
        self.assertTrue(self.env_value() == self.new, "the env line is not the new key")
        self.assertEqual(os.stat(str(self.env)).st_mode & 0o777, 0o600)

    def test_docker_calls_run_in_order_then_the_health_check(self):
        self.assertEqual(self.tails(), TAILS, self.log_text())
        self.assertGreater(self.log_text().index("curl"),
                           self.log_text().rindex("up -d --pull never whisper-server"))

    def test_sync_api_is_started_with_force_recreate_so_it_reads_the_new_inode(self):
        self.assertIn(RECREATE, self.tails(), self.log_text())

    def test_no_key_text_reaches_stdout_stderr_or_the_docker_log(self):
        out = self.r.stdout + self.r.stderr + self.log_text()
        self.assertFalse(self.new in out, "the new key reached the output or the log")
        self.assertFalse(OLD_KEY in out, "the old key reached the output or the log")


class RotateOwnership(RotateHarness):

    def test_the_new_key_file_is_given_the_key_owner(self):
        self.seed_owner(self.key, KEY_UID, KEY_UID)
        r = self.run_rotate()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.owner_of(self.key)[0], KEY_UID, self.log_text())

    def test_the_env_file_keeps_its_owner_and_group(self):
        self.seed_owner(self.env, ENV_OWNER[0], ENV_OWNER[1])
        r = self.run_rotate()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.owner_of(self.env), ENV_OWNER, self.log_text())

    def test_a_failure_after_the_rename_restores_the_key_with_its_owner(self):
        self.seed_owner(self.key, KEY_UID, KEY_UID)
        before = self.snapshot()
        r = self.run_rotate(extra={"STUB_FAIL": RECREATE})
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertTrue(re.search(r"chown %d \S*\.rotate-service-key\.old\.\d+\n" % KEY_UID,
                                  self.log_text() + "\n"), self.log_text())
        self.assertEqual(self.owner_of(self.key)[0], KEY_UID, "the restored key lost its owner")
        self.assertTrue(self.key.read_bytes() == before[0], "the old key bytes changed")
        self.assertTrue(self.env_value() == OLD_KEY, "the env line was not put back")
        self.assertEqual(os.stat(str(self.key)).st_mode & 0o777, 0o600)

    def test_a_failed_chown_of_the_old_copy_refuses_before_anything_stops(self):
        before = self.snapshot()
        r = self.run_rotate(extra={"STUB_CHOWN_FAIL": ".rotate-service-key.old"})
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("nothing was changed", r.stderr)
        self.assertEqual(self.tails(), [], self.log_text())
        self.assertTrue(self.snapshot() == before, "the key or env file changed")
        self.assertEqual(sorted(os.listdir(str(self.etc))), ["stack.env", "sync-api-service-key"])

    def test_a_failed_env_write_after_the_rename_restores_the_old_key_and_env(self):
        before = self.snapshot()
        r = self.run_rotate(extra={"STUB_CHOWN_FAIL": ".rotate-service-key.env"})
        self.assert_restored(r, before, "the old key and its env line are back")
        self.assertIn("the env line could not be changed", r.stderr)


class RotateFailures(RotateHarness):

    def test_a_failure_before_the_rename_restarts_the_old_stack_and_keeps_the_old_key(self):
        before = self.snapshot()
        r = self.run_rotate(extra={"STUB_FAIL": "stop sync-api"})
        self.assert_restored(r, before, "the old key is still in place")
        self.assertEqual(self.tails(), TAILS, self.log_text())
        self.assertNotIn("host-key absent", self.log_text())

    def test_a_failure_at_start_sync_api_after_the_rename_puts_the_old_key_back(self):
        before = self.snapshot()
        r = self.run_rotate(extra={"STUB_FAIL": RECREATE})
        self.assert_restored(r, before, "the old key and its env line are back")
        self.assertEqual(self.log_text().count(RECREATE), 2)

    def test_a_failed_health_check_after_the_rename_puts_the_old_key_back(self):
        before = self.snapshot()
        r = self.run_rotate(extra={"STUB_CURL_RC": "1"})
        self.assert_restored(r, before, "the old key and its env line are back")
        self.assertIn("curl", self.log_text())

    def test_a_failed_move_of_the_new_key_keeps_the_old_key_and_restarts_the_stack(self):
        before = self.snapshot()
        r = self.run_rotate(extra={"STUB_MV_FAIL": ".rotate-service-key.new"})
        self.assert_restored(r, before, "the old key is still in place")
        self.assertIn("the key file could not be replaced", r.stderr)
        self.assertEqual(self.tails(), TAILS, self.log_text())

    def env_temp_files(self):
        return [n for n in os.listdir(str(self.etc)) if n.startswith(".rotate-service-key.env.")]

    def test_env_temp_file_does_not_survive_a_failed_env_move(self):
        # The env move and its restore both fail, so nothing after them can clean up.
        r = self.run_rotate(extra={"STUB_MV_FAIL": "env"})
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertEqual(self.env_temp_files(), [],
                         "an env temp file with key text is left in the key folder")

    def test_env_temp_file_does_not_survive_a_failed_env_chmod(self):
        # The chmod and the restore's move both fail, so nothing after them can clean up.
        r = self.run_rotate(extra={"STUB_CHMOD_FAIL": ".rotate-service-key.env", "STUB_MV_FAIL": "env"})
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertEqual(self.env_temp_files(), [],
                         "an env temp file is left in the key folder after a failed chmod")

    def test_a_failed_start_restores_duplicate_env_lines_byte_for_byte(self):
        lines = ["BREAKER_BIND_ADDR=192.0.2.10", "BREAKER_PROXY_PORT=8080",
                 "BREAKER_TRAINING=off", "BREAKER_SYNC_API_SERVICE_KEY_HOST=%s" % self.key,
                 "%s=%s" % (WHISPER, "Z" * 43), "%s=%s" % (WHISPER, OLD_KEY)]
        self.env.write_text("\n".join(lines) + "\n", encoding="utf-8")
        os.chmod(str(self.env), 0o600)
        original = self.env.read_bytes()
        r = self.run_rotate(extra={"STUB_FAIL": RECREATE})
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertEqual(self.env.read_bytes(), original,
                         "the env file is not byte-identical after the restore")


class RotateSuccessCleanup(RotateHarness):

    def test_a_copy_that_cannot_be_removed_is_named_and_the_rotation_still_exits_0(self):
        r = self.run_rotate(extra={"STUB_RM_FAIL": ".rotate-service-key.old."})
        copies = [n for n in sorted(os.listdir(str(self.etc))) if n.startswith(".rotate-service-key.old.")]
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(len(copies), 1, self.log_text())
        self.assertIn(str(self.etc / copies[0]), r.stderr, "the copy that stayed is not named")
        self.assertFalse(OLD_KEY in r.stdout + r.stderr, "the old key reached the output")
        new = self.key.read_text(encoding="utf-8").rstrip("\n")
        self.assertEqual(self.env_value(), new)
        self.assertEqual(self.tails(), TAILS, self.log_text())


class RotateSignals(RotateHarness):

    def test_a_signal_after_the_stop_restarts_the_old_stack_with_the_old_key(self):
        before = self.snapshot()
        r = self.run_and_signal("stop sync-api")
        self.assert_restored(r, before, "the old key is still in place")
        self.assertIn("interrupted by a signal", r.stderr)
        self.assertEqual(self.tails(), TAILS, self.log_text())

    def test_a_signal_after_the_rename_restores_the_old_key_and_env_and_restarts(self):
        before = self.snapshot()
        r = self.run_and_signal("up -d --pull never")
        self.assert_restored(r, before, "the old key and its env line are back")
        # the blocked start of sync-api, then the restore: stop both, start both again
        self.assertEqual(self.tails(), TAILS[:3] + TAILS[:2] + TAILS[2:], self.log_text())

    def test_a_signal_after_the_rotation_finished_exits_0_with_the_new_key_in_place(self):
        r = self.run_and_signal(".rotate-service-key.old.", via="STUB_RM_BLOCK")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("interrupted by a signal after the rotation finished", r.stderr)
        new = self.key.read_text(encoding="utf-8").rstrip("\n")
        self.assertNotEqual(new, OLD_KEY, "the key was not rotated")
        self.assertEqual(self.env_value(), new)
        self.assertEqual(self.tails(), TAILS, self.log_text())
        self.assertEqual(sorted(os.listdir(str(self.etc))), ["stack.env", "sync-api-service-key"])


if __name__ == "__main__":
    unittest.main()
