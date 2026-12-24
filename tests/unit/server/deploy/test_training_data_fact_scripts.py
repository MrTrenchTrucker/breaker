"""The real install, update, rollback and rotation hand the data fact to `up`.

Each case runs one real script with the stubs of that script's own tests. A
small wrapper in front of the stub docker writes down what `up` can see.

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_training_data_fact*.py'
"""
import os
import unittest

import rotate_service_key_fixture
import test_install
import test_rollback
import test_update

VOLUME = "breaker_breaker_training_data"
NAME = "BREAKER_SYNC_API_TRAINING_DATA"
OTHERS = "breaker_breaker_sync_api_data\nbreaker_breaker_whisper_data\n"

WRAPPER = """#!/bin/sh
case "$*" in
    *" up -d"*) printf '%s\\n' "${BREAKER_SYNC_API_TRAINING_DATA-unset}" >> "@FACTS@" ;;
esac
exec "$0.real" "$@"
"""


def fresh(h, label):
    """A second run in one harness needs its own pull folder and backup folder."""
    h.staging = h.tmp / ("staging-" + label)
    h.backup_out = h.tmp / ("backups-" + label)


class ScriptCase(unittest.TestCase):

    def harness(self, cls):
        """A set-up harness of another test file, with the wrapper in front of docker."""
        h = cls()
        h.setUp()
        self.addCleanup(h.doCleanups)
        self.addCleanup(h.tearDown)
        self.facts_file = h.tmp / "facts.log"
        docker = h.bin / "docker"
        os.rename(str(docker), str(docker) + ".real")
        docker.write_text(WRAPPER.replace("@FACTS@", str(self.facts_file)), encoding="utf-8")
        os.chmod(str(docker), 0o755)
        return h

    def facts(self, result):
        """What every `up` of this run saw; the list is emptied for the next run."""
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        seen = self.facts_file.read_text(encoding="utf-8").split()
        self.facts_file.unlink()
        return seen


class InstallFact(ScriptCase):

    def test_install_hands_never_then_maybe_to_up(self):
        h = self.harness(test_install.InstallTest)
        self.assertEqual(self.facts(h.run_default(extra={NAME: "maybe"})), ["never"])
        h.volumes.write_text(h.volumes.read_text(encoding="utf-8") + VOLUME + "\n", encoding="utf-8")
        self.assertEqual(self.facts(h.run_default()), ["maybe"])


class UpdateFact(ScriptCase):

    def test_update_hands_never_then_maybe_to_up(self):
        h = self.harness(test_update.UpdateTest)
        self.assertEqual(self.facts(h.run_ok(env_extra={NAME: "maybe"})), ["never"])
        fresh(h, "second")
        listed = {"STUB_VOLUME_LIST": OTHERS + VOLUME}
        self.assertEqual(self.facts(h.run_ok(env_extra=listed)), ["maybe"])


class RollbackFact(ScriptCase):

    def test_rollback_hands_the_fact_to_up_through_a_switch_of_training(self):
        h = self.harness(test_rollback.RollbackTest)
        volumes = h.bin / "default-volumes"
        self.assertEqual(self.facts(h.run_ok(env_extra={NAME: "maybe"})), ["never"])
        h.write_env({"BREAKER_TRAINING": "on"})
        fresh(h, "second")
        self.assertEqual(self.facts(h.run_ok()), ["maybe"])
        # Training ran once: docker made its volume and keeps it.
        volumes.write_text(volumes.read_text(encoding="utf-8") + VOLUME + "\n", encoding="utf-8")
        h.write_env({"BREAKER_TRAINING": "off"})
        fresh(h, "third")
        self.assertEqual(self.facts(h.run_ok()), ["maybe"])


class RotateFact(ScriptCase):

    def rotate(self, compose=True):
        h = self.harness(rotate_service_key_fixture.RotateHarness)
        if compose:
            h.compose.write_text(test_rollback.COMPOSE.read_text(encoding="utf-8"), encoding="utf-8")
        return h

    def test_rotation_hands_never_to_both_up_calls(self):
        h = self.rotate()
        self.assertEqual(self.facts(h.run_rotate(extra={NAME: "maybe"})), ["never", "never"])
        self.assertIn("volume ls --format {{.Name}}", h.log_text())

    def test_rotation_with_the_training_volume_hands_maybe(self):
        h = self.rotate()
        docker = h.bin / "docker"
        text = docker.read_text(encoding="utf-8")
        docker.write_text(text.replace(
            'exec "$0.real"', 'case "$*" in "volume ls "*) echo %s; exit 0 ;; esac\nexec "$0.real"'
            % VOLUME), encoding="utf-8")
        self.assertEqual(self.facts(h.run_rotate()), ["maybe", "maybe"])

    def test_rotation_with_a_failed_listing_hands_maybe(self):
        h = self.rotate()
        r = h.run_rotate(extra={"STUB_FAIL": "volume ls"})
        self.assertIn("could not be listed", r.stderr)
        self.assertEqual(self.facts(r), ["maybe", "maybe"])

    def test_rotation_without_a_project_name_asks_docker_nothing_new(self):
        h = self.rotate(compose=False)
        self.assertEqual(self.facts(h.run_rotate(extra={NAME: "never"})), ["maybe", "maybe"])
        self.assertNotIn("volume ls", h.log_text())


if __name__ == "__main__":
    unittest.main()
