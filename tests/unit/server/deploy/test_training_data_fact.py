"""deploy_training_data_fact: what the scripts tell sync-api about old recordings.

The REAL deploy-common.sh is sourced by sh with a stub docker on PATH. "never"
lets an account be deleted without asking the training server, so every doubt
has to give "maybe". The real scripts that call it are in
test_training_data_fact_scripts.py.

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_training_data_fact*.py'
"""
import os
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

DEPLOY = Path(__file__).resolve().parents[4] / "server" / "modules" / "deploy"
SCRIPTS = DEPLOY / "scripts"
COMMON = SCRIPTS / "deploy-common.sh"
COMPOSE = DEPLOY / "docker-compose.yml"
ENV_EXAMPLE = DEPLOY / ".env.example"
VOLUME = "breaker_breaker_training_data"
LISTING = "volume ls --format {{.Name}}"
NAME = "BREAKER_SYNC_API_TRAINING_DATA"

STUB_DOCKER = """#!/bin/sh
printf '%s\\n' "$*" >> "$STUB_LOG"
case "$*" in
    "volume ls "*) printf '%s\\n' "${STUB_LIST:-}"; exit "${STUB_RC:-0}" ;;
esac
exit 0
"""


class FactTest(unittest.TestCase):

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="breaker-fact-"))
        self.addCleanup(shutil.rmtree, str(self.tmp), True)
        self.bin = self.tmp / "bin"
        self.bin.mkdir()
        (self.bin / "docker").write_text(STUB_DOCKER, encoding="utf-8")
        os.chmod(str(self.bin / "docker"), 0o755)
        for tool in ("sh", "dirname", "awk", "sed", "grep", "tail", "cat"):
            os.symlink(shutil.which(tool), str(self.bin / tool))
        self.env_file = self.tmp / "stack.env"
        self.compose = self.tmp / "docker-compose.yml"
        self.compose.write_text(COMPOSE.read_text(encoding="utf-8"), encoding="utf-8")
        self.log = self.tmp / "docker.log"
        self.switch("off")

    def switch(self, value):
        self.env_file.write_text("BREAKER_TRAINING=%s\n" % value, encoding="utf-8")

    def edit(self, old, new):
        text = self.compose.read_text(encoding="utf-8")
        self.assertIn(old, text)
        self.compose.write_text(text.replace(old, new, 1), encoding="utf-8")

    def shell(self, body, **extra):
        self.log.write_text("", encoding="utf-8")
        env = {"PATH": str(self.bin), "STUB_LOG": str(self.log)}
        env.update(extra)
        return subprocess.run(
            ["sh", "-eu", "-c", '. "$1"; ENV_FILE=$2; COMPOSE_FILE=$3\n' + body, "sh",
             str(COMMON), str(self.env_file), str(self.compose)],
            capture_output=True, text=True, env=env, timeout=30)

    def fact(self, before="", **extra):
        """(value a child process sees, stderr lines, docker calls)."""
        r = self.shell(before + "\ndeploy_training_data_fact\n"
                       'sh -c \'echo "${%s-unset}"\'' % NAME, **extra)
        self.assertEqual(r.returncode, 0, r.stderr)
        return (r.stdout.strip(), r.stderr.splitlines(),
                self.log.read_text(encoding="utf-8").splitlines())

    def test_no_training_volume_is_never(self):
        self.assertEqual(self.fact(STUB_LIST="breaker_breaker_sync_api_data"), ("never", [], [LISTING]))
        self.assertEqual(self.fact(), ("never", [], [LISTING]))

    def test_the_training_volume_is_maybe(self):
        listed = "a\n%s\nb" % VOLUME
        self.assertEqual(self.fact(STUB_LIST=listed), ("maybe", [], [LISTING]))

    def test_a_name_that_only_contains_the_volume_name_is_never(self):
        for other in (VOLUME + "_old", "x" + VOLUME, "other_breaker_training_data"):
            self.assertEqual(self.fact(STUB_LIST=other)[0], "never", other)

    def test_a_failed_listing_never_says_never(self):
        for listed in ("", "breaker_breaker_sync_api_data"):
            value, errors, _calls = self.fact(STUB_LIST=listed, STUB_RC="1")
            self.assertEqual(value, "maybe")
            self.assertEqual(len(errors), 1, errors)
            self.assertIn("could not be listed", errors[0])

    def test_switch_on_is_maybe_without_asking_docker(self):
        self.switch("on")
        self.assertEqual(self.fact(), ("maybe", [], []))
        self.switch("yes")
        self.assertEqual(self.fact(), ("maybe", [], []))

    def test_on_in_either_the_shell_or_the_env_file_is_never_never(self):
        self.assertEqual(self.fact(BREAKER_TRAINING="on")[0], "maybe")
        self.assertEqual(self.fact(BREAKER_TRAINING="yes")[0], "maybe")
        self.switch("on")
        self.assertEqual(self.fact(BREAKER_TRAINING="off")[0], "maybe")
        self.assertEqual(self.fact(BREAKER_TRAINING="")[0], "maybe")

    def test_a_value_from_the_caller_is_replaced(self):
        self.assertEqual(self.fact(**{NAME: "maybe"})[0], "never")
        self.assertEqual(self.fact(STUB_LIST=VOLUME, **{NAME: "never"})[0], "maybe")

    def test_the_project_name_of_the_caller_changes_nothing(self):
        caller = {"COMPOSE_PROJECT_NAME": "other", "DEPLOY_PROJECT": "other"}
        self.assertEqual(self.fact(STUB_LIST=VOLUME, **caller)[0], "maybe")
        r = self.shell("deploy_compose ps", **caller)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn(" -p breaker -f ", self.log.read_text(encoding="utf-8"))

    def test_another_project_name_is_used_by_compose_and_the_listing(self):
        self.edit("name: breaker", "name: other")
        other = "DEPLOY_PROJECT=other"
        self.assertEqual(self.fact(other, STUB_LIST="other_breaker_training_data")[0], "maybe")
        self.assertEqual(self.fact(other, STUB_LIST=VOLUME)[0], "never")
        self.shell(other + "\ndeploy_compose ps")
        self.assertIn(" -p other -f ", self.log.read_text(encoding="utf-8"))

    def assert_doubt(self, why, before=""):
        value, errors, calls = self.fact(before)
        self.assertEqual((value, calls), ("maybe", []), why)
        self.assertEqual(len(errors), 1, (why, errors))
        self.assertIn("name of the training data volume is not certain", errors[0])

    def test_every_doubt_about_the_volume_name_is_maybe(self):
        original = self.compose.read_text(encoding="utf-8")
        entry = "\n  breaker_training_data:\n"
        for why, old, new in (
                ("no name", "name: breaker\n", "\n"),
                ("other name", "name: breaker\n", "name: other\n"),
                ("own name", entry, entry + "    name: kept\n"),
                ("external", entry, entry + "    # outside\n\n    external: true\n"),
                ("inline body", entry, "\n  breaker_training_data: {external: true}\n"),
                ("no entry", entry, "\n  another_volume:\n")):
            self.compose.write_text(original, encoding="utf-8")
            self.edit(old, new)
            self.assert_doubt(why)
        self.compose.write_text(original, encoding="utf-8")
        self.assert_doubt("empty variable", "DEPLOY_PROJECT=")
        self.compose.unlink()
        self.assert_doubt("no compose file")


class SourceTest(unittest.TestCase):

    def test_every_up_in_the_scripts_has_the_fact_before_it(self):
        with_up = []
        for script in sorted(SCRIPTS.glob("*.sh")):
            code = [line for line in script.read_text(encoding="utf-8").splitlines()
                    if line.strip() and not line.lstrip().startswith("#")]
            for index, line in enumerate(code):
                if not re.search(r"\bdeploy_compose up\b", line):
                    continue
                text = code[index - 1] + "\n" + line
                before = text[:text.index("deploy_compose up")]
                self.assertIn("deploy_training_data_fact", before, script.name)
                with_up.append(script.name)
        self.assertEqual(sorted(set(with_up)),
                         ["install.sh", "rollback.sh", "rotate-service-key.sh", "update.sh"])

    def test_compose_hands_sync_api_the_three_settings(self):
        text = COMPOSE.read_text(encoding="utf-8")
        sync_api = text[text.index("\n  sync-api:\n"):text.index("\n  whisper-server:\n")]
        lines = sync_api.splitlines()
        self.assertIn("      BREAKER_TRAINING:", lines)
        self.assertIn("      %s:" % NAME, lines)
        url = ("      BREAKER_SYNC_API_TRAINING_URL: http://"
               "${BREAKER_TRAINING_ADDRESS:?BREAKER_TRAINING_ADDRESS is required}:"
               "${BREAKER_TRAINING_PORT:?BREAKER_TRAINING_PORT is required}/")
        self.assertIn(url, lines)
        self.assertEqual(text.count(NAME), 1)

    def test_no_env_file_template_holds_the_data_fact(self):
        self.assertNotIn(NAME, ENV_EXAMPLE.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
