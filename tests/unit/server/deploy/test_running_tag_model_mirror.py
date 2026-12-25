"""The running release is read without model-mirror.

A rollback to a release that has no model-mirror leaves that container running with the
newer tag. The next update reads which release is running, to go back to it when the new
one is not healthy. The mirror holds no data that this check protects, so its tag must not
hide the answer of the services that do.

Tests 1 to 3 call the real deploy_running_image_tag through the stub docker of
test_running_tag_compose_args.py; test 4 runs the real update.sh in the fixture of
test_update.py.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p 'test_running_tag_model_mirror.py'
"""
import os
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

# The modules, not their classes: a test class imported by name would run here a second time.
import test_running_tag_compose_args as read_fixture  # noqa: E402
import test_update as update_fixture  # noqa: E402

LEFTOVER = "model-mirror breaker/model-mirror:1.0.1"
FIVE = ["proxy breaker/proxy:1.0.0",
        "sync-api breaker/sync-api:1.0.0",
        "trainer-runner breaker/trainer-runner:1.0.0",
        "web-fe breaker/web-fe:1.0.0",
        "whisper-server breaker/whisper-server:1.0.0"]


class RunningTagWithoutTheMirror(unittest.TestCase):

    def answer(self, lines):
        fixture = read_fixture.RunningTagComposeArgsTest()
        fixture.setUp()
        self.addCleanup(fixture.tearDown)
        result = fixture.running(lines, "off")
        self.assertEqual(1, len(fixture.ps_calls()), "docker is read once")
        self.assertEqual("", result.stderr)
        return result.returncode, result.stdout

    def test_the_leftover_mirror_does_not_hide_the_running_release(self):
        for place in (0, 2, len(FIVE)):
            with self.subTest(place=place):
                lines = FIVE[:place] + [LEFTOVER] + FIVE[place:]
                self.assertEqual((0, "1.0.0\n"), self.answer(lines))

    def test_two_services_that_differ_are_still_mixed(self):
        lines = [LEFTOVER, "sync-api breaker/sync-api:1.0.0", "web-fe breaker/web-fe:1.0.1"]
        self.assertEqual((1, "mixed: sync-api=1.0.0, web-fe=1.0.1\n"), self.answer(lines))

    def test_the_mirror_alone_is_no_running_release(self):
        self.assertEqual((1, "unknown\n"), self.answer([LEFTOVER]))

    def test_only_the_whole_name_is_left_out(self):
        lines = ["sync-api breaker/sync-api:1.0.0", "model-mirror-two breaker/model-mirror-two:1.0.1"]
        self.assertEqual((1, "mixed: model-mirror-two=1.0.1, sync-api=1.0.0\n"), self.answer(lines))


class RecoveryWithALeftoverMirror(unittest.TestCase):

    def test_a_failed_update_goes_back_to_the_release_that_ran(self):
        fixture = update_fixture.UpdateTest()
        fixture.setUp()
        self.addCleanup(fixture.tearDown)
        fixture.write_ps("model-mirror breaker/model-mirror:v1.2.0\n"
                         "sync-api breaker/sync-api:v1.0.0\n"
                         "web-fe breaker/web-fe:v1.0.0\n"
                         "whisper-server breaker/whisper-server:v1.0.0\n")
        r = fixture.run_ok(env_extra={"STUB_CURL_RC": "1"})
        self.assertEqual(1, r.returncode, r.stderr)
        recovery = fixture.recovery_argv()
        self.assertEqual(1, len(recovery), r.stdout)
        self.assertTrue(recovery[0].endswith(" --recovery --tag v1.0.0"), recovery)
        self.assertIn("update: recovery ok\n", r.stdout)
        self.assertIn("update: running tag v1.0.0\n", r.stdout)


if __name__ == "__main__":
    unittest.main()
