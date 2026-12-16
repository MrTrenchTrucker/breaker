"""Unit tests for the training health URL that deploy_health_urls adds.

The tests source the real deploy-common.sh through a short sh -c call, with an
env file that carries only the BREAKER_TRAINING line under test. Nothing else
runs: no docker, no network, no stack.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p test_health_urls_training.py
"""
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[4]
SCRIPTS = REPO_ROOT / "server" / "modules" / "deploy" / "scripts"
COMMON = SCRIPTS / "deploy-common.sh"

# $1 is the file to source; the rest of the argv is the function and its arguments.
RUNNER = '. "$1" && shift && "$@"'

FOUR = (
    "http://10.8.0.5:8080/health\n"
    "http://10.8.0.5:8080/health/sync-api\n"
    "http://10.8.0.5:8080/health/whisper-server\n"
    "http://10.8.0.5:8080/health/web-fe\n"
)
TRAINING = "http://10.8.0.5:8080/health/training\n"


class HealthUrlsTrainingTest(unittest.TestCase):

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="breaker-health-training-"))
        self.env_file = self.tmp / "stack.env"

    def tearDown(self):
        shutil.rmtree(str(self.tmp), ignore_errors=True)

    def set_env(self, text):
        self.env_file.write_text(text, encoding="utf-8")
        os.chmod(str(self.env_file), 0o600)

    def drive(self, *args):
        env = {
            "PATH": os.environ.get("PATH", ""),
            "SCRIPT_DIR": str(SCRIPTS),
            "ENV_FILE": str(self.env_file),
        }
        return subprocess.run(["sh", "-c", RUNNER, "driver", str(COMMON), *args],
                              capture_output=True, text=True, env=env, timeout=30)

    def health(self, bind="10.8.0.5", port="8080"):
        return self.drive("deploy_health_urls", bind, port)

    def test_training_on_adds_the_fifth_url_after_the_four(self):
        self.set_env("BREAKER_TRAINING=on\n")
        result = self.health()
        self.assertEqual((result.returncode, result.stdout, result.stderr),
                         (0, FOUR + TRAINING, ""), result.stderr)

    def test_training_off_prints_exactly_the_four_lines(self):
        self.set_env("BREAKER_TRAINING=off\n")
        result = self.health()
        self.assertEqual((result.returncode, result.stdout, result.stderr),
                         (0, FOUR, ""), result.stderr)

    def test_training_without_a_line_prints_exactly_the_four_lines(self):
        self.set_env("BREAKER_BIND_ADDR=10.8.0.5\n")
        result = self.health()
        self.assertEqual((result.returncode, result.stdout, result.stderr),
                         (0, FOUR, ""), result.stderr)

    def test_training_with_an_empty_value_prints_exactly_the_four_lines(self):
        self.set_env("BREAKER_TRAINING=\n")
        result = self.health()
        self.assertEqual((result.returncode, result.stdout, result.stderr),
                         (0, FOUR, ""), result.stderr)

    def test_a_bad_training_value_prints_the_four_lines_and_nothing_about_training(self):
        self.set_env("BREAKER_TRAINING=banana\n")
        result = self.health()
        self.assertEqual((result.returncode, result.stdout, result.stderr),
                         (0, FOUR, ""), result.stderr)

    def test_hostile_training_values_do_not_turn_training_on(self):
        for value in ("ON", " on", "on ", "onn", "true", "1", "yes"):
            with self.subTest(value=value):
                self.set_env("BREAKER_TRAINING=%s\n" % value)
                result = self.health()
                self.assertEqual((result.returncode, result.stdout, result.stderr),
                                 (0, FOUR, ""), result.stderr)

    def test_commented_or_renamed_lines_do_not_turn_training_on(self):
        for line in ("#BREAKER_TRAINING=on", "export BREAKER_TRAINING=on",
                     "BREAKER_TRAINING_X=on"):
            with self.subTest(line=line):
                self.set_env(line + "\n")
                result = self.health()
                self.assertEqual((result.returncode, result.stdout, result.stderr),
                                 (0, FOUR, ""), result.stderr)

    def test_the_last_training_line_decides(self):
        self.set_env("BREAKER_TRAINING=on\nBREAKER_TRAINING=off\n")
        result = self.health()
        self.assertEqual((result.returncode, result.stdout), (0, FOUR), result.stderr)
        self.set_env("BREAKER_TRAINING=off\nBREAKER_TRAINING=on\n")
        result = self.health()
        self.assertEqual((result.returncode, result.stdout), (0, FOUR + TRAINING),
                         result.stderr)

    def test_training_on_brackets_the_fifth_url_for_an_ipv6_or_wildcard_bind(self):
        self.set_env("BREAKER_TRAINING=on\n")
        for bind, host in (("fd00::5", "[fd00::5]"), ("*", "[*]")):
            with self.subTest(bind=bind):
                result = self.health(bind, "8080")
                expected = FOUR.replace("10.8.0.5", host) + (
                    "http://%s:8080/health/training\n" % host)
                self.assertEqual((result.returncode, result.stdout, result.stderr),
                                 (0, expected, ""), result.stderr)

    def test_a_one_argument_call_is_still_a_usage_error_with_training_on(self):
        self.set_env("BREAKER_TRAINING=on\n")
        result = self.drive("deploy_health_urls", "10.8.0.5")
        self.assertEqual(result.returncode, 2, result.stderr)
        self.assertEqual(result.stdout, "")
        self.assertIn("deploy_health_urls", result.stderr)


if __name__ == "__main__":
    unittest.main()
