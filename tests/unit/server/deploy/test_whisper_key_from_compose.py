"""Pins for the whisper service key line: the decision reads the compose file only.

deploy_whisper_key_line decides from the compose file alone whether the env
file carries the whisper service key line. A compose file that names the key
with ':?' gets an empty line filled from the key file, and a differing value
is refused. A compose file that does not name it gets a leftover line removed.
The example beside the compose file only documents names, so a name listed
there alone must not decide anything.

The real deploy-common.sh is sourced by a small driver in a temp folder. No
docker, no network and no host file is touched. Failure messages never carry
the env file or the key, so a red run cannot print a value.

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_whisper_key_from_compose.py'
"""
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[4]
COMMON = REPO_ROOT / "server" / "modules" / "deploy" / "scripts" / "deploy-common.sh"
WHISPER = "BREAKER_WHISPER_SYNC_API_SERVICE_KEY"
KEY_VALUE = "Q" * 43
DUMMY_VALUE = "D" * 43
DRIVER = '. "$1"\nshift\n"$@"\n'
PLAIN_COMPOSE = (
    "services:\n"
    "  x:\n"
    "    image: x:${BREAKER_CUSTOM:?BREAKER_CUSTOM is required}\n"
)
NAMING_COMPOSE = (
    "services:\n"
    "  x:\n"
    "    environment:\n"
    "      KEY: ${%s:?%s is required}\n" % (WHISPER, WHISPER)
)
EXAMPLE = "BREAKER_CUSTOM=\n%s=\n" % WHISPER


class WhisperKeyFromCompose(unittest.TestCase):

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="whisper-key-test-"))
        self.driver = self.tmp / "driver.sh"
        self.driver.write_text(DRIVER, encoding="utf-8")
        self.module = self.tmp / "module"
        self.module.mkdir()
        self.env_file = self.tmp / "stack.env"
        self.key_file = self.tmp / "key"
        self.key_file.write_text(KEY_VALUE + "\n", encoding="utf-8")
        os.chmod(str(self.key_file), 0o600)

    def tearDown(self):
        shutil.rmtree(str(self.tmp), ignore_errors=True)

    def release(self, compose_text):
        """Write a compose file and the example beside it; return the compose path."""
        compose = self.module / "docker-compose.yml"
        compose.write_text(compose_text, encoding="utf-8")
        (self.module / ".env.example").write_text(EXAMPLE, encoding="utf-8")
        return compose

    def env(self, lines):
        self.env_file.write_text("".join(line + "\n" for line in lines), encoding="utf-8")
        os.chmod(str(self.env_file), 0o600)

    def env_text(self):
        return self.env_file.read_text(encoding="utf-8")

    def run_key_line(self, compose, key=None):
        env = dict(os.environ)
        env["ENV_FILE"] = str(self.env_file)
        env.pop("COMPOSE_FILE", None)
        if compose is not None:
            env["COMPOSE_FILE"] = str(compose)
        return subprocess.run(
            ["sh", str(self.driver), str(COMMON), "deploy_whisper_key_line",
             str(key if key is not None else self.key_file)],
            capture_output=True, text=True, env=env, timeout=60)

    def test_a_release_that_does_not_name_the_key_removes_the_line(self):
        compose = self.release(PLAIN_COMPOSE)
        self.env(["BREAKER_CUSTOM=set", "%s=%s" % (WHISPER, DUMMY_VALUE)])
        result = self.run_key_line(compose)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertFalse(WHISPER + "=" in self.env_text(),
                         "the whisper key line is still in the env file")
        self.assertTrue("BREAKER_CUSTOM=set\n" in self.env_text(),
                        "another line of the env file was changed")
        self.assertIn("removed from the env file", result.stdout)
        self.assertEqual(os.stat(str(self.env_file)).st_mode & 0o777, 0o600)
        everything = result.stdout + result.stderr
        self.assertFalse(KEY_VALUE in everything, "the key value reached the output")
        self.assertFalse(DUMMY_VALUE in everything, "the env value reached the output")

    def test_an_unset_compose_file_removes_the_line(self):
        self.release(NAMING_COMPOSE)
        self.env(["%s=%s" % (WHISPER, DUMMY_VALUE)])
        result = self.run_key_line(None)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertFalse(WHISPER + "=" in self.env_text(),
                         "the whisper key line is still in the env file")

    def test_a_missing_compose_file_names_nothing_and_removes_the_line(self):
        self.release(PLAIN_COMPOSE)
        self.env(["%s=%s" % (WHISPER, DUMMY_VALUE)])
        result = self.run_key_line(self.module / "absent-compose.yml")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertFalse(WHISPER + "=" in self.env_text(),
                         "the whisper key line is still in the env file")

    def test_a_release_that_names_the_key_fills_an_empty_line(self):
        compose = self.release(NAMING_COMPOSE)
        self.env(["BREAKER_CUSTOM=set", "%s=" % WHISPER])
        result = self.run_key_line(compose)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(("%s=%s\n" % (WHISPER, KEY_VALUE)) in self.env_text(),
                        "the empty whisper line was not filled from the key file")
        self.assertIn("filled from the key file", result.stdout)
        self.assertFalse(KEY_VALUE in result.stdout + result.stderr,
                         "the key value reached the output")

    def test_a_release_that_names_the_key_refuses_a_differing_value(self):
        compose = self.release(NAMING_COMPOSE)
        self.env(["%s=%s" % (WHISPER, DUMMY_VALUE)])
        before = self.env_text()
        result = self.run_key_line(compose)
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn("does not match %s" % WHISPER, result.stderr)
        self.assertTrue(self.env_text() == before, "the env file changed on a refusal")
        self.assertFalse(KEY_VALUE in result.stderr, "the key value reached the output")
        self.assertFalse(DUMMY_VALUE in result.stderr, "the env value reached the output")

    def test_a_release_that_names_the_key_needs_the_key_file(self):
        compose = self.release(NAMING_COMPOSE)
        self.env(["%s=" % WHISPER])
        before = self.env_text()
        result = self.run_key_line(compose, key=self.tmp / "absent-key")
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn("BREAKER_SYNC_API_SERVICE_KEY_HOST is missing", result.stderr)
        self.assertTrue(self.env_text() == before, "the env file changed without a key file")


if __name__ == "__main__":
    unittest.main()
