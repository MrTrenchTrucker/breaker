"""Unit tests for set_env_key in scripts/rotate-service-key.sh.

The script runs its steps when it is read, so these tests read the one function from the
script text and run it in a small driver. The harness stubs for chmod, chown and mv are on
PATH, so each failure is a stub failure. After any failure inside the function the temp
file of the env line must be gone, because no later step in the rotation removes it on
every path a caller can reach.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p 'test_rotate_set_env_key.py'
"""
import subprocess
import unittest

from rotate_service_key_fixture import OLD_KEY, ROTATE, WHISPER, RotateHarness

FUNC_HEAD = "set_env_key() {"
NEW_KEY = "new-key-test-value"


class SetEnvKey(RotateHarness):

    def setUp(self):
        super().setUp()
        self.new_key_file = self.etc / "new-key-for-env"
        self.new_key_file.write_text(NEW_KEY + "\n", encoding="utf-8")
        self.env_tmp = self.etc / ".rotate-service-key.env.4242.tmp"

    def function_text(self):
        lines = ROTATE.read_text(encoding="utf-8").splitlines(keepends=True)
        heads = [i for i, line in enumerate(lines) if line.startswith(FUNC_HEAD)]
        self.assertEqual(len(heads), 1, "set_env_key must be defined once in the script")
        end = next(i for i in range(heads[0] + 1, len(lines)) if lines[i].rstrip("\n") == "}")
        return "".join(lines[heads[0]:end + 1])

    def run_set_env_key(self, key_file, extra=None):
        driver = self.tmp / "set-env-key-driver.sh"
        driver.write_text(self.function_text() + 'set_env_key "$SET_KEY_FILE"\necho "rc=$?"\n',
                          encoding="utf-8")
        env = self.base_env({"ENV_TMP": str(self.env_tmp), "ENV_FILE": str(self.env),
                             "ENV_OWNER": "10002:10003", "WHISPER": WHISPER,
                             "SET_KEY_FILE": str(key_file)})
        env.update(extra or {})
        return subprocess.run(["sh", str(driver)], capture_output=True, text=True, env=env,
                              cwd=str(self.tmp), timeout=60)

    def test_a_good_key_replaces_the_env_line_and_leaves_no_temp_file(self):
        r = self.run_set_env_key(self.new_key_file)
        self.assertIn("rc=0", r.stdout, r.stdout + r.stderr)
        self.assertEqual(self.env_value(), NEW_KEY, "the env line was not replaced")
        self.assertFalse(self.env_tmp.exists(), "the temp file is left after a good write")

    def test_a_failed_env_move_leaves_no_temp_file(self):
        r = self.run_set_env_key(self.new_key_file, extra={"STUB_MV_FAIL": "env"})
        self.assertIn("rc=1", r.stdout, r.stdout + r.stderr)
        self.assertFalse(self.env_tmp.exists(), "the temp file with the new key is left behind")
        self.assertEqual(self.env_value(), OLD_KEY, "the env line changed on a failed move")

    def test_a_failed_env_chmod_leaves_no_temp_file(self):
        r = self.run_set_env_key(self.new_key_file,
                                 extra={"STUB_CHMOD_FAIL": ".rotate-service-key.env"})
        self.assertIn("rc=1", r.stdout, r.stdout + r.stderr)
        self.assertFalse(self.env_tmp.exists(), "the temp file is left behind after a failed chmod")
        self.assertEqual(self.env_value(), OLD_KEY, "the env line changed on a failed chmod")

    def test_a_failed_env_chown_leaves_no_temp_file(self):
        r = self.run_set_env_key(self.new_key_file,
                                 extra={"STUB_CHOWN_FAIL": ".rotate-service-key.env"})
        self.assertIn("rc=1", r.stdout, r.stdout + r.stderr)
        self.assertFalse(self.env_tmp.exists(), "the temp file is left behind after a failed chown")
        self.assertEqual(self.env_value(), OLD_KEY, "the env line changed on a failed chown")

    def test_an_empty_key_leaves_no_temp_file(self):
        empty = self.etc / "empty-key"
        empty.write_bytes(b"")
        r = self.run_set_env_key(empty)
        self.assertIn("rc=1", r.stdout, r.stdout + r.stderr)
        self.assertFalse(self.env_tmp.exists(), "the temp file is left behind after an empty key")
        self.assertEqual(self.env_value(), OLD_KEY, "the env line changed on an empty key")


if __name__ == "__main__":
    unittest.main()
