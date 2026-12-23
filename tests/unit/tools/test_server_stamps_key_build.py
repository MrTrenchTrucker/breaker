"""Pins on the update key part of android/app/build.gradle.kts for a release
build whose key each server stamps.

Read from the build file TEXT; no Gradle runs here. The rules: a release asked
for by name without a key file is refused unless the property
breakerServerStampsKey is the exact text true; with that property the check
logs one note and passes; a key file together with the property is refused; the
copy task gets a path only from a named key file.

Each rule is proven to fire on a planted fault in a copy of the real text.

Run: python3 -m unittest discover -s tests/unit/tools -p 'test_server_stamps_key_build.py'
"""
import os
import re
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(HERE)))
BUILD_FILE = os.path.join(ROOT, "android", "app", "build.gradle.kts")

NAME = 'val serverStampsKeyProperty = "breakerServerStampsKey"'
VALUE = ("val serverStampsKey: Boolean = "
         'providers.gradleProperty(serverStampsKeyProperty).orNull?.trim() == "true"')
NOTE = ('val serverStampsKeyNote = "this release build holds no update key: '
        'each server stamps its own key into the app it serves"')
BOTH = ('val serverStampsKeyBothSentence = "give an update key file or the property '
        '$serverStampsKeyProperty, not both"')
ARMS = """\
        if (serverStampsKey) {
            if (source != null) throw GradleException(serverStampsKeyBothSentence)
            logger.lifecycle(serverStampsKeyNote)
        } else if (source == null) {
            if (releaseArtifactRequested) {
                throw GradleException(updateKeysRequiredSentence)
            } else {
                logger.warn(updateKeysUnsetWarning)
            }
        } else {
"""
COPY_PATH = "updateKeysSource?.let { file -> keyFilePath.set(file.absolutePath) }"


def read():
    with open(BUILD_FILE, encoding="utf-8") as fh:
        return fh.read()


def problems(text):
    found = []
    lines = [line.strip() for line in text.split("\n")]
    if lines.count(NAME) != 1 or text.count("breakerServerStampsKey") != 1:
        found.append("the property name is not written once")
    if lines.count(VALUE) != 1:
        found.append("the property does not count only as the exact text true")
    if lines.count(NOTE) != 1 or lines.count(BOTH) != 1:
        found.append("a pinned text differs")
    if text.count(ARMS) != 1:
        found.append("the three arms are not the pinned ones")
    if text.count(COPY_PATH) != 1 or len(re.findall(r"keyFilePath\.set\(", text)) != 1:
        found.append("the copy path is not set from a named key file only")
    return found


class ServerStampsKeyBuildTest(unittest.TestCase):
    def setUp(self):
        self.text = read()

    def assert_fires(self, sample, planted, sentence):
        self.assertEqual(self.text.count(sample), 1, "the sample text %r is not there once" % sample)
        self.assertIn(sentence, problems(self.text.replace(sample, planted)))

    def test_control_the_real_build_file_has_no_problem(self):
        self.assertEqual(problems(self.text), [])

    def test_rule_fires_when_a_key_file_with_the_property_passes(self):
        self.assert_fires("            if (source != null) throw GradleException(serverStampsKeyBothSentence)\n", "",
                          "the three arms are not the pinned ones")

    def test_rule_fires_when_the_by_name_refusal_goes(self):
        self.assert_fires("throw GradleException(updateKeysRequiredSentence)", "logger.warn(updateKeysUnsetWarning)",
                          "the three arms are not the pinned ones")

    def test_rule_fires_when_any_value_counts(self):
        self.assert_fires('gradleProperty(serverStampsKeyProperty).orNull?.trim() == "true"',
                          "gradleProperty(serverStampsKeyProperty).isPresent",
                          "the property does not count only as the exact text true")

    def test_rule_fires_when_the_note_is_not_logged(self):
        self.assert_fires("            logger.lifecycle(serverStampsKeyNote)\n", "",
                          "the three arms are not the pinned ones")

    def test_rule_fires_when_an_unset_build_gets_a_copy_path(self):
        self.assert_fires(COPY_PATH, 'keyFilePath.set((updateKeysSource ?: File(".")).absolutePath)',
                          "the copy path is not set from a named key file only")


if __name__ == "__main__":
    unittest.main()
