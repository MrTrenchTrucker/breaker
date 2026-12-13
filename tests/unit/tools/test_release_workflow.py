"""Pins on .github/workflows/release-build.yml (issue #719).

The release-build workflow must never sign, never use a secret, and never get
write access: signing stays on the project owner's machine. It must run the
checker on every build and keep the artifact marked CHECK-ONLY. These rules are
read from the workflow TEXT (yaml_subset refuses the trailing `# vX` comments
every pinned action carries, so the file is not parsed as YAML here).

Every rule is proven to fire: each test of the form test_rule_fires_* plants
one fault in a copy of the real text and asserts that rule names it; the
control is that the real file has no problem.

Run: python3 -m unittest discover -s tests/unit/tools -p 'test_release_workflow.py'
"""
import glob
import os
import re
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(HERE)))
WORKFLOW = os.path.join(ROOT, ".github", "workflows", "release-build.yml")
WORKFLOWS = sorted(glob.glob(os.path.join(ROOT, ".github", "workflows", "*.yml")))
BUILD_APK = os.path.join(ROOT, "server", "modules", "deploy", "scripts", "build-apk.sh")

# The fixed glob build-apk.sh documents for the unsigned APK; the workflow uses
# the same one, so a CI run is evidence for the script's path.
UNSIGNED_GLOB = "android/app/build/outputs/apk/release/*-unsigned.apk"

# The on: block, line for line (blank and comment lines aside). These are the
# only triggers the workflow may have: a tag push on app-v* and a manual run.
# Any other line in the block is a second trigger (a pull_request, a schedule,
# a branches filter under push, an extra tag pattern) and fails the rule.
EXPECTED_ON = ["  push:", '    tags: ["app-v*"]', "  workflow_dispatch:"]
TRIGGER_SENTENCE = "has a trigger other than push on app-v* tags and workflow_dispatch"


def on_block(text):
    found = re.search(r"^on:\n((?:[ \t]+.*\n|\n)*)", text, re.MULTILINE)
    return None if found is None else found.group(1)


def trigger_problem(text):
    block = on_block(text)
    if block is None:
        return "has no on: block"
    lines = [line.rstrip() for line in block.split("\n")
             if line.strip() and not line.strip().startswith("#")]
    if lines != EXPECTED_ON:
        return TRIGGER_SENTENCE
    return None


def read(path):
    with open(path, encoding="utf-8") as fh:
        return fh.read()


def pin_problems(text):
    """Every action ref must be pinned to a 40-hex commit, in any workflow."""
    found = []
    for line in re.findall(r"^\s*(?:-\s*)?uses:\s*(\S+)", text, re.MULTILINE):
        if not re.fullmatch(r"[\w.-]+/[\w./-]+@[0-9a-f]{40}", line):
            found.append("an action is not pinned to a commit: %s" % line)
    return found


def problems(text):
    found = []
    if re.search(r"\bsecrets\.", text) or "secrets[" in text:
        found.append("uses a secret")
    if re.search(r"""apksigner["']?\s+sign\b|jarsigner|signingConfig""", text):
        found.append("signs the APK")
    if re.search(r"\.p12\b|\.jks\b|\.keystore\b|--ks\b|storePassword|keyPassword", text):
        found.append("names a keystore")
    if re.search(r":\s*write\b", text) or "write-all" in text:
        found.append("asks for write access")
    if not re.search(r"^permissions:\n  contents: read\n(?!  )", text, re.MULTILINE):
        found.append("permissions are not exactly contents: read")
    if 'tags: ["app-v*"]' not in text:
        found.append("does not run on app-v* tags")
    if not re.search(r"^  workflow_dispatch:", text, re.MULTILINE):
        found.append("cannot be run by hand")
    if not re.search(r"if: startsWith\(github\.ref, 'refs/tags/app-v'\)\n(?:.*\n){0,3}.*release_check\.py version --tag", text):
        found.append("does not check the tag against the version literals")
    if not re.search(r"release_check\.py apk .*--expect-keys", text):
        found.append("does not run the APK check with the key asset expected")
    if 'rm -f "$RUNNER_TEMP/throwaway.pem"' not in text:
        found.append("keeps the throwaway private key")
    if "-PbreakerUpdateKeysFile=\"$RUNNER_TEMP/update-keys.txt\"" not in text:
        found.append("does not build with the throwaway key list")
    if "set -- " + UNSIGNED_GLOB + "\n" not in text:
        found.append("does not use build-apk.sh's unsigned APK glob")
    if not re.search(r"name: .*CHECK-ONLY", text) or "unsigned-CHECK-ONLY" not in text:
        found.append("does not mark the artifact CHECK-ONLY")
    found.extend(pin_problems(text))
    problem = trigger_problem(text)
    if problem:
        found.append(problem)
    return found


class ReleaseWorkflowTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.text = read(WORKFLOW)

    def assertFires(self, old, new, sentence):
        self.assertEqual(self.text.count(old), 1, "the sample text %r is not in the workflow once" % old)
        mutated = self.text.replace(old, new)
        found = problems(mutated)
        self.assertTrue(any(sentence in f for f in found),
                        "expected %r after the planted fault, got %r" % (sentence, found))

    def test_control_the_real_workflow_has_no_problem(self):
        self.assertEqual(problems(self.text), [])

    def test_build_apk_still_documents_the_same_glob(self):
        self.assertIn("DIR/" + UNSIGNED_GLOB, read(BUILD_APK))

    def test_rule_fires_on_a_secret(self):
        self.assertFires("TAG: ${{ github.ref_name }}", "TAG: ${{ secrets.KEYSTORE }}", "uses a secret")

    def test_rule_fires_on_signing(self):
        self.assertFires('"$tools/zipalign" -c 4 "$apk"',
                         '"$tools/apksigner" sign --ks-pass file:p "$apk"', "signs the APK")

    def test_rule_fires_on_a_keystore(self):
        self.assertFires('"$tools/zipalign" -c 4 "$apk"', 'cp release.jks "$apk.jks"', "names a keystore")

    def test_rule_fires_on_write_access(self):
        self.assertFires("permissions:\n  contents: read\n", "permissions:\n  contents: write\n",
                         "asks for write access")

    def test_rule_fires_on_an_added_permission(self):
        self.assertFires("permissions:\n  contents: read\n",
                         "permissions:\n  contents: read\n  id-token: none\n",
                         "permissions are not exactly contents: read")

    def test_rule_fires_without_the_tag_trigger(self):
        self.assertFires('tags: ["app-v*"]', 'tags: ["v*"]', "does not run on app-v* tags")

    def test_rule_fires_without_the_manual_trigger(self):
        self.assertFires("  workflow_dispatch:\n", "", "cannot be run by hand")

    def test_rule_fires_without_the_version_check(self):
        self.assertFires("release_check.py version --tag", "echo version --tag",
                         "does not check the tag against the version literals")

    def test_rule_fires_without_the_apk_check(self):
        self.assertFires("release_check.py apk", "echo apk",
                         "does not run the APK check with the key asset expected")

    def test_rule_fires_when_the_private_key_is_kept(self):
        self.assertFires('rm -f "$RUNNER_TEMP/throwaway.pem"', "true", "keeps the throwaway private key")

    def test_rule_fires_without_the_key_list(self):
        self.assertFires('-PbreakerUpdateKeysFile="$RUNNER_TEMP/update-keys.txt"', "",
                         "does not build with the throwaway key list")

    def test_rule_fires_on_another_glob(self):
        self.assertFires("set -- " + UNSIGNED_GLOB, "set -- android/app/build/outputs/apk/release/*.apk",
                         "does not use build-apk.sh's unsigned APK glob")

    def test_rule_fires_without_the_check_only_label(self):
        mutated = self.text.replace("CHECK-ONLY", "release")
        self.assertIn("does not mark the artifact CHECK-ONLY", problems(mutated))

    def test_rule_fires_on_an_unpinned_action(self):
        self.assertFires("actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9",
                         "actions/upload-artifact@v7", "an action is not pinned to a commit")

    def test_rule_fires_on_an_added_pull_request_trigger(self):
        self.assertFires("  workflow_dispatch:\n",
                         "  pull_request:\n    branches: [main]\n  workflow_dispatch:\n",
                         TRIGGER_SENTENCE)

    def test_rule_fires_on_an_added_pull_request_target_trigger(self):
        self.assertFires("  workflow_dispatch:\n",
                         "  pull_request_target:\n    branches: [main]\n  workflow_dispatch:\n",
                         TRIGGER_SENTENCE)

    def test_rule_fires_on_an_added_schedule_trigger(self):
        self.assertFires("  workflow_dispatch:\n",
                         '  schedule:\n    - cron: "0 3 * * *"\n  workflow_dispatch:\n',
                         TRIGGER_SENTENCE)

    def test_rule_fires_on_a_branches_filter_under_push(self):
        self.assertFires('    tags: ["app-v*"]\n',
                         '    branches: [main]\n    tags: ["app-v*"]\n',
                         TRIGGER_SENTENCE)

    def test_rule_fires_on_an_extra_tag_pattern(self):
        self.assertFires('tags: ["app-v*"]', 'tags: ["app-v*", "v*"]', TRIGGER_SENTENCE)

    def test_rule_fires_on_a_missing_on_block(self):
        self.assertFires("on:\n", "in:\n", "has no on: block")


    def test_the_workflow_list_is_not_empty_and_has_the_two_known_files(self):
        names = [os.path.basename(path) for path in WORKFLOWS]
        self.assertIn("checks.yml", names)
        self.assertIn("release-build.yml", names)

    def test_control_every_workflow_pins_its_actions(self):
        for path in WORKFLOWS:
            self.assertEqual(pin_problems(read(path)), [],
                             "unpinned action in %s" % os.path.basename(path))

    def test_rule_fires_on_an_unpinned_action_in_any_workflow(self):
        sample = "actions/setup-node@1d0ff469b7ec7b3cb9d8673fde0c81c44821de2a"
        self.assertEqual(read(WORKFLOWS[0]).count(sample), 1,
                         "the pinned setup-node ref is not in checks.yml once")
        mutated = read(WORKFLOWS[0]).replace(sample, "actions/setup-node@v4", 1)
        self.assertIn("an action is not pinned to a commit: actions/setup-node@v4",
                      pin_problems(mutated))

CHECKLIST = os.path.join(ROOT, "docs", "10-release-checklist.md")

# What docs/10 must keep naming: each release script in runbook order, the tag
# form, the first release's numbers (ADR-011), the CHECK-ONLY warning and the
# smoke test. Dropping one of these from the checklist is a lost step.
CHECKLIST_STEPS = [
    "build-apk.sh", "sign-apk.sh", "write-manifest.sh", "serve-release.sh",
]
CHECKLIST_MENTIONS = [
    "app-vA.B.C.D", "versionCode = 2", 'versionName = "0.0.0.1"',
    "release_check.py version", "never sign it and never ship it",
    "--current-manifest", "## 5. Phase 0 smoke test", "/releases/A.B.C.D-N/breaker.apk",
]


def checklist_problems(text):
    found = []
    positions = []
    for step in CHECKLIST_STEPS:
        at = text.find("scripts/" + step + " --")
        if at < 0:
            found.append("the checklist does not run %s" % step)
        positions.append(at)
    if not found and positions != sorted(positions):
        found.append("the checklist runs the release scripts out of order")
    for mention in CHECKLIST_MENTIONS:
        if mention not in text:
            found.append("the checklist does not mention %s" % mention)
    return found


class ReleaseChecklistTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.text = read(CHECKLIST)

    def test_control_the_real_checklist_has_no_problem(self):
        self.assertEqual(checklist_problems(self.text), [])

    def test_rule_fires_on_a_dropped_step(self):
        mutated = self.text.replace("scripts/sign-apk.sh --", "scripts/sign-apk.sh, ")
        self.assertIn("the checklist does not run sign-apk.sh", checklist_problems(mutated))

    def test_rule_fires_on_steps_out_of_order(self):
        mutated = self.text.replace("scripts/build-apk.sh --", "scripts/XX --", 1)
        mutated = mutated.replace("scripts/serve-release.sh --", "scripts/serve-release.sh -- scripts/build-apk.sh --", 1)
        self.assertIn("the checklist runs the release scripts out of order", checklist_problems(mutated))

    def test_rule_fires_on_a_dropped_mention(self):
        mutated = self.text.replace("never sign it and never ship it", "fine to ship")
        self.assertIn("the checklist does not mention never sign it and never ship it",
                      checklist_problems(mutated))


if __name__ == "__main__":
    unittest.main()
