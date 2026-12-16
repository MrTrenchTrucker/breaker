"""The running-image-tag read passes the env file, the compose file and the training profiles.

A stub docker on PATH records every argv line. It answers the running set only
when the whole argv text equals the expected text the test sets (exact, in
order, no wildcard), so a read that drops, reorders or adds a flag gets no
answer and the read says unknown.

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_running_tag_compose_args.py'
"""
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[4]
DEPLOY = REPO_ROOT / "server" / "modules" / "deploy"
COMPOSE = DEPLOY / "docker-compose.yml"
# The mutant proofs point DEPLOY_COMMON_SRC at a scratch copy with one line removed.
COMMON_SRC = Path(os.environ.get("DEPLOY_COMMON_SRC", str(DEPLOY / "scripts" / "deploy-common.sh")))

DRIVER = """#!/bin/sh
. "$DEPLOY_COMMON"
"$@"
"""

STUB_DOCKER = """#!/bin/sh
printf 'docker %s\\n' "$*" >> "$STUB_LOG"
case "$*" in
    *" ps "*)
        if [ "docker $*" = "$STUB_PS_EXPECT" ]; then
            cat "$STUB_PS_FILE"
        fi
        exit 0
        ;;
esac
exit 0
"""

TOOLS = ("sh", "dirname", "sed", "awk", "sort", "grep", "tail", "cat", "cut", "tr")
PROFILES_ON = "--profile training-service --profile training "
OLD_PS = "docker compose -p breaker ps --format {{.Service}} {{.Image}}"


class RunningTagComposeArgsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="breaker-running-tag-"))
        self.bin = self.tmp / "bin"
        self.bin.mkdir()
        self._write(self.bin / "docker", STUB_DOCKER)
        for tool in TOOLS:
            source = shutil.which(tool)
            if source:
                os.symlink(source, str(self.bin / tool))
        self.driver = self.tmp / "driver"
        self._write(self.driver, DRIVER)
        self.env_file = self.tmp / "stack.env"
        self.ps_file = self.tmp / "ps"
        self.log = self.tmp / "stub.log"
        self.env = dict(os.environ)
        self.env["PATH"] = str(self.bin)
        self.env["SCRIPT_DIR"] = str(COMMON_SRC.parent)
        self.env["DEPLOY_COMMON"] = str(COMMON_SRC)
        self.env["STUB_LOG"] = str(self.log)
        self.env["STUB_PS_FILE"] = str(self.ps_file)
        self.env["ENV_FILE"] = str(self.env_file)
        self.env["COMPOSE_FILE"] = str(COMPOSE)

    def tearDown(self):
        shutil.rmtree(str(self.tmp), ignore_errors=True)

    @staticmethod
    def _write(path, text):
        path.write_text(text, encoding="utf-8")
        os.chmod(str(path), 0o755)

    def running(self, lines, training, expect=None):
        """Run the read; the stub answers only the argv text EXPECT (default: the full new argv)."""
        self.ps_file.write_text("".join("%s\n" % line for line in lines), encoding="utf-8")
        self.env_file.write_text("BREAKER_TRAINING=%s\n" % training, encoding="utf-8")
        self.log.write_text("", encoding="utf-8")
        if expect is None:
            expect = self.expected_ps(PROFILES_ON if training == "on" else "")
        env = dict(self.env)
        env["STUB_PS_EXPECT"] = expect
        return subprocess.run(["sh", str(self.driver), "deploy_running_image_tag"],
                              capture_output=True, text=True, env=env, timeout=30)

    def ps_calls(self):
        text = self.log.read_text(encoding="utf-8") if self.log.exists() else ""
        return [line for line in text.splitlines() if line.startswith("docker ") and " ps " in line]

    def expected_ps(self, profiles=""):
        return ("docker compose --env-file %s -p breaker -f %s %sps --format {{.Service}} {{.Image}}"
                % (self.env_file, COMPOSE, profiles))

    def test_off_passes_the_env_file_and_the_compose_file_and_no_profile(self):
        result = self.running(["sync-api breaker/sync-api:v1.2.0",
                               "web-fe breaker/web-fe:v1.2.0"], "off")
        self.assertEqual((result.returncode, result.stdout, result.stderr),
                         (0, "v1.2.0\n", ""))
        self.assertEqual(self.ps_calls(), [self.expected_ps()])

    def test_on_adds_both_training_profiles_to_the_running_read(self):
        result = self.running(["sync-api breaker/sync-api:v1.2.0",
                               "web-fe breaker/web-fe:v1.2.0"], "on")
        self.assertEqual((result.returncode, result.stdout), (0, "v1.2.0\n"))
        self.assertEqual(self.ps_calls(), [self.expected_ps(PROFILES_ON)])

    def test_on_mixed_tags_name_both_services_and_are_unknown(self):
        result = self.running(["sync-api breaker/sync-api:v1.2.0",
                               "training breaker/training:v1.1.0"], "on")
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertTrue(result.stdout.startswith("mixed:"), result.stdout)
        self.assertIn("sync-api=v1.2.0", result.stdout)
        self.assertIn("training=v1.1.0", result.stdout)
        self.assertEqual(result.stderr, "")

    def test_on_one_tag_including_training_is_that_tag(self):
        result = self.running(["sync-api breaker/sync-api:v1.2.0",
                               "training breaker/training:v1.2.0",
                               "trainer-runner breaker/trainer-runner:v1.2.0"], "on")
        self.assertEqual((result.returncode, result.stdout, result.stderr),
                         (0, "v1.2.0\n", ""))
        self.assertEqual(self.ps_calls(), [self.expected_ps(PROFILES_ON)])

    def test_an_unknown_training_switch_reads_nothing(self):
        result = self.running(["sync-api breaker/sync-api:v1.2.0"], "banana")
        self.assertEqual((result.returncode, result.stdout), (1, "unknown\n"))
        self.assertEqual(self.ps_calls(), [])

    def test_a_wrong_env_file_or_compose_file_text_gets_no_answer(self):
        # The stub matches the whole argv text, so a stub told a wrong env file
        # path or a wrong compose file path answers nothing, and the read says
        # unknown. A loosened stub would answer here and fail this test.
        right = self.expected_ps()
        wrong_env = right.replace(str(self.env_file), str(self.tmp / "other.env"))
        wrong_compose = right.replace(str(COMPOSE), str(DEPLOY / "other-compose.yml"))
        self.assertNotEqual(wrong_env, right)
        self.assertNotEqual(wrong_compose, right)
        for expect in (wrong_env, wrong_compose):
            with self.subTest(expect=expect):
                result = self.running(["sync-api breaker/sync-api:v1.2.0"], "off", expect=expect)
                self.assertEqual((result.returncode, result.stdout), (1, "unknown\n"))

    def test_the_old_argv_without_the_env_file_or_the_compose_file_answers_unknown(self):
        # The stub answers only the old argv text here, so the read, which must
        # send the full argv, gets no answer and says unknown. A read that sent
        # the old argv would get the tag, so this pins the full argv.
        result = self.running(["sync-api breaker/sync-api:v1.2.0"], "off", expect=OLD_PS)
        self.assertEqual((result.returncode, result.stdout), (1, "unknown\n"))
        self.assertEqual(self.ps_calls(), [self.expected_ps()])


    def test_a_compose_profiles_value_in_the_environment_does_not_reach_the_read(self):
        # deploy_compose drops COMPOSE_PROFILES by design; the running-tag read must too, or a stray
        # value would change which services the read sees.
        self._write(self.bin / "docker", "#!/bin/sh\nprintf 'profiles=%s\\n' \"${COMPOSE_PROFILES-unset}\" >> \"$STUB_LOG\"\ncat \"$STUB_PS_FILE\"\n")
        self.ps_file.write_text("sync-api breaker/sync-api:v1.2.0\n", encoding="utf-8")
        self.env_file.write_text("BREAKER_TRAINING=off\n", encoding="utf-8")
        self.log.write_text("", encoding="utf-8")
        env = dict(self.env)
        env["COMPOSE_PROFILES"] = "training"
        result = subprocess.run(["sh", str(self.driver), "deploy_running_image_tag"],
                                capture_output=True, text=True, env=env, timeout=30)
        self.assertEqual((result.returncode, result.stdout), (0, "v1.2.0\n"))
        self.assertEqual(self.log.read_text(encoding="utf-8").splitlines(), ["profiles=unset"])

if __name__ == "__main__":
    unittest.main()
