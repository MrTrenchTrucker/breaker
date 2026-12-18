"""Pins for the text and the files named by two failure-after paths, and for an unreadable
key file on the rotate side.

fail_after puts the env file back first. If that move fails, the text must say the env
line is the new key only when set_env_key had finished; if the key file cannot be put
back, the refusal may name only the copies that are on disk. The unreadable key is a
cat stub on the key path, because a mode 000 key is refused by the mode check first.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p 'test_rotate_failure_text.py' </dev/null
"""
import os
import re
import unittest

from rotate_service_key_fixture import OLD_KEY, RotateHarness

COPY_NAME = re.compile(r"\.rotate-service-key\.(?:old|prior-env)\.\d+$")
NAMED_COPY = re.compile(r"(/[^\s;,']*\.rotate-service-key\.(?:old|prior-env)\.\d+)")


def copies_on_disk(*folders):
    found = set()
    for folder in folders:
        for name in os.listdir(folder):
            if COPY_NAME.search(name):
                found.add(os.path.join(folder, name))
    return found


class FailAfterText(RotateHarness):

    def new_key(self):
        return self.key.read_text(encoding="utf-8").rstrip("\n")

    def test_a_failed_move_back_after_the_env_copy_moved_names_only_copies_on_disk(self):
        # set_env_key fails at the start (chmod) and so does the old key move back (mv), but the
        # env copy move back succeeds: the env line is the old key, the key file the new key.
        r = self.run_rotate(extra={"STUB_CHMOD_FAIL": ".rotate-service-key.env.", "STUB_MV_FAIL": "old."})
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("the key file holds the new key, the env line holds the old key", r.stderr)
        self.assertNotEqual(self.new_key(), OLD_KEY, "the key file was not changed")
        self.assertEqual(self.env_value(), OLD_KEY, "the env line was not put back")
        named = set(NAMED_COPY.findall(r.stderr))
        self.assertTrue(named, "the refusal names no copy: " + r.stderr)
        on_disk = copies_on_disk(str(self.key.parent), str(self.env.parent))
        self.assertEqual(named, on_disk, "the refusal names a copy that is not on disk: " + r.stderr)

    def test_a_failed_env_restore_after_a_failed_set_env_key_says_key_new_and_env_old(self):
        # set_env_key fails (chmod) at the rewrite, so the env line is still the old key; the env
        # copy move back then fails too. The refusal must say the env line is the old key.
        r = self.run_rotate(extra={"STUB_CHMOD_FAIL": ".rotate-service-key.env.", "STUB_MV_FAIL": "prior-env"})
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("the key file holds the new key and the env line holds the old key", r.stderr)
        self.assertNotIn("both hold the new key", r.stderr)
        self.assertNotEqual(self.new_key(), OLD_KEY, "the key file was not changed")
        self.assertEqual(self.env_value(), OLD_KEY, "the env line changed")
        self.assertEqual(copies_on_disk(str(self.key.parent), str(self.env.parent)), set(),
                         "a copy is left on disk after the refusal")

    def test_a_failed_env_restore_after_a_finished_set_env_key_says_both_hold_the_new_key(self):
        # Pin: set_env_key finished (env line new), the first start failed, and the env copy move
        # back fails: the env line and the key file both hold the new key, and the text says so.
        r = self.run_rotate(extra={"STUB_FAIL": "up -d", "STUB_MV_FAIL": "prior-env"})
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("the key file and the env line both hold the new key", r.stderr)
        self.assertEqual(self.env_value(), self.new_key(), "the env line is not the new key")
        self.assertEqual(copies_on_disk(str(self.key.parent), str(self.env.parent)), set(),
                         "a copy is left on disk after the refusal")


class UnreadableKeyRotate(RotateHarness):

    def test_an_unreadable_key_file_is_refused_before_anything_changes(self):
        # A mode 000 key is refused earlier by the mode check, so the read itself is reached
        # with the key at mode 0600 and the cat stub failing on the key path only.
        env_before = self.env.read_bytes()
        r = self.run_rotate(extra={"STUB_CAT_FAIL": "sync-api-service-key"})
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("the service key file could not be read", r.stderr)
        self.assertEqual(self.docker_lines(), [], self.log_text())
        self.assertEqual(self.env.read_bytes(), env_before, "the env file changed on a refusal")
        self.assertEqual(os.stat(str(self.key)).st_mode & 0o777, 0o600, "the key file mode changed")


class SignalBeforeRename(RotateHarness):
    """A signal at PHASE=renamed, before the rename: the key file and the env line are still old."""

    def run_signal(self, **extra):
        return self.run_and_signal("new.", via="STUB_MV_BLOCK", extra=extra)

    def test_a_signal_before_the_rename_and_a_failed_env_restore_says_both_hold_the_old_key(self):
        r = self.run_signal(STUB_MV_FAIL="prior-env")
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("both hold the old key", r.stderr)
        self.assertNotIn("both hold the new key", r.stderr)
        self.assertEqual(self.key.read_text(encoding="utf-8").rstrip("\n"), OLD_KEY)
        self.assertEqual(self.env_value(), OLD_KEY)
        self.assertEqual(copies_on_disk(str(self.key.parent), str(self.env.parent)), set())

    def test_a_signal_before_the_rename_and_a_done_set_env_key_says_both_hold_the_old_key(self):
        r = self.run_signal(STUB_MV_FAIL="old.")
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("both hold the old key", r.stderr)
        self.assertNotIn("both hold the new key", r.stderr)
        self.assertEqual(self.key.read_text(encoding="utf-8").rstrip("\n"), OLD_KEY)
        self.assertEqual(self.env_value(), OLD_KEY)
        self.assertEqual(copies_on_disk(str(self.key.parent), str(self.env.parent)), set())

    def test_a_signal_before_the_rename_and_a_failed_set_env_key_says_the_old_key_is_kept(self):
        r = self.run_signal(STUB_MV_FAIL="old.", STUB_CHMOD_FAIL=".rotate-service-key.env.")
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("the key file holds the old key, the env line holds the old key", r.stderr)
        self.assertNotIn("holds the new key", r.stderr)
        self.assertEqual(self.key.read_text(encoding="utf-8").rstrip("\n"), OLD_KEY)
        self.assertEqual(self.env_value(), OLD_KEY)
        self.assertEqual(len(copies_on_disk(str(self.key.parent), str(self.env.parent))), 1)


class UnreadableKeyBothReads(RotateHarness):

    def test_an_unreadable_key_file_says_could_not_be_read_not_43_characters(self):
        # Both reads of the key fail (the length check and the read refusal), as for an unreadable file.
        env_before = self.env.read_bytes()
        r = self.run_rotate(extra={"STUB_TR_FAIL": "A-Za-z0-9_-", "STUB_CAT_FAIL": "sync-api-service-key"})
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("could not be read", r.stderr)
        self.assertNotIn("43 characters", r.stderr)
        self.assertEqual(self.docker_lines(), [], self.log_text())
        self.assertEqual(self.env.read_bytes(), env_before, "the env file changed on a refusal")


class NewKeyTempFile(RotateHarness):
    """A failure before the rename leaves the temp file of the NEW key on disk; each refusal of
    fail_after must remove it: no file named like the new-key temp file may remain in the key folder."""

    def new_key_temps(self):
        return [n for n in os.listdir(str(self.key.parent)) if n.startswith(".rotate-service-key.new.")]

    def test_the_env_restore_refusal_removes_the_new_key_temp_file(self):
        r = self.run_and_signal("new.", via="STUB_MV_BLOCK", extra={"STUB_MV_FAIL": "prior-env"})
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("the env line could not be put back", r.stderr)
        self.assertEqual(self.new_key_temps(), [], "a temp file with the new key is left in the key folder")

    def test_the_done_set_env_key_refusal_removes_the_new_key_temp_file(self):
        r = self.run_and_signal("new.", via="STUB_MV_BLOCK", extra={"STUB_MV_FAIL": "old."})
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("the old key file could not be put back: the key file and the env line both hold the old key", r.stderr)
        self.assertEqual(self.new_key_temps(), [], "a temp file with the new key is left in the key folder")

    def test_the_failed_set_env_key_refusal_removes_the_new_key_temp_file(self):
        r = self.run_and_signal("new.", via="STUB_MV_BLOCK",
                                extra={"STUB_MV_FAIL": "old.", "STUB_CHMOD_FAIL": ".rotate-service-key.env."})
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("the copy of the old key is kept at", r.stderr)
        self.assertEqual(self.new_key_temps(), [], "a temp file with the new key is left in the key folder")


if __name__ == "__main__":
    unittest.main()
