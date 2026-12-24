"""Pins on .github/workflows/release-build.yml (issue #719).

The release-build workflow must never sign and never use a secret: each server
signs the app it serves with its own key. The build holds no update key, the
checker runs on every build, and only the job that publishes the two release
files of a tag has write access, to the contents alone. These rules are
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
import shutil
import subprocess
import tempfile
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


PUBLISH_PERMISSIONS = "    permissions:\n      contents: write\n      actions: read\n    steps:\n"
CHECKOUT_WITHOUT_TOKEN = " # v7.0.1\n        with:\n          persist-credentials: false\n"
PUBLISH_IF = ("    if: github.server_url == 'https://github.com' && "
              "startsWith(github.ref, 'refs/tags/app-v')\n")


def job(text, name):
    """The text of one job, or an empty text."""
    found = re.search(r"^  %s:\n((?:    .*\n|[ ]*\n)*)" % re.escape(name), text, re.MULTILINE)
    return "" if found is None else found.group(1)


def run_block(text, step):
    """The shell text of the step with this name."""
    found = re.search(r"^      - name: %s\n(?:        (?!run:).*\n)*        run: \|\n((?:          .*\n|[ ]*\n)*)"
                      % re.escape(step), text, re.MULTILINE)
    return "" if found is None else re.sub(r"^          ", "", found.group(1), flags=re.MULTILINE)


def problems(text):
    found = []
    if re.search(r"\bsecrets\.", text) or "secrets[" in text:
        found.append("uses a secret")
    if re.search(r"""apksigner["']?\s+sign\b|jarsigner|signingConfig""", text):
        found.append("signs the APK")
    if re.search(r"\.p12\b|\.jks\b|\.keystore\b|--ks\b|storePassword|keyPassword", text):
        found.append("names a keystore")
    build, publish = job(text, "release-apk"), job(text, "publish")
    if re.search(r":\s*write\b", text.replace(PUBLISH_PERMISSIONS, "")) or "write-all" in text:
        found.append("asks for write access")
    if publish.count(PUBLISH_PERMISSIONS) != 1 or text.count("permissions:") != 2:
        found.append("the publishing job does not have exactly its two permissions")
    if "gradlew" in publish or "uses:" in publish:
        found.append("the publishing job runs more than the publication")
    if "    needs: release-apk\n" not in publish or PUBLISH_IF not in publish:
        found.append("publishes without the checked build of an app tag")
    if re.search(r"--clobber|release delete|release edit", text):
        found.append("replaces a published file")
    if "github.token" in build:
        found.append("hands the token to the build")
    if not re.search(r"^permissions:\n  contents: read\n(?!  )", text, re.MULTILINE):
        found.append("permissions are not exactly contents: read")
    if 'tags: ["app-v*"]' not in text:
        found.append("does not run on app-v* tags")
    if not re.search(r"^  workflow_dispatch:", text, re.MULTILINE):
        found.append("cannot be run by hand")
    if not re.search(r"if: startsWith\(github\.ref, 'refs/tags/app-v'\)\n(?:.*\n){0,3}.*release_check\.py version --tag", text):
        found.append("does not check the tag against the version literals")
    if not re.search(r"release_check\.py apk .*--expect-no-keys\n", text):
        found.append("does not run the APK check with no key asset expected")
    if "assembleRelease -PbreakerServerStampsKey=true\n" not in text or "breakerUpdateKeysFile" in text:
        found.append("does not build without an update key")
    if "set -- " + UNSIGNED_GLOB + "\n" not in text:
        found.append("does not use build-apk.sh's unsigned APK glob")
    if 'file="breaker-$name-unsigned.apk"\n' not in text or 'sha256sum "$file" > SHA256SUMS' not in text:
        found.append("does not make the two release files by their names")
    if '"$tools/zipalign" -c -p 4 "$apk"\n' not in text:
        found.append("does not check the alignment as a server does")
    if (re.search(r"^\s*cache:|actions/cache|setup-gradle", text, re.MULTILINE)
            or "./gradlew --no-daemon --no-build-cache " not in text):
        found.append("builds the release from a cache")
    if len(re.findall(r"uses: actions/checkout@", text)) != text.count(CHECKOUT_WITHOUT_TOKEN):
        found.append("leaves the token in the checkout")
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
        self.assertFires('"$tools/zipalign" -c -p 4 "$apk"',
                         '"$tools/apksigner" sign --ks-pass file:p "$apk"', "signs the APK")

    def test_rule_fires_on_a_keystore(self):
        self.assertFires('"$tools/zipalign" -c -p 4 "$apk"', 'cp release.jks "$apk.jks"', "names a keystore")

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
                         "does not run the APK check with no key asset expected")

    def test_rule_fires_when_a_key_asset_is_not_refused(self):
        self.assertFires(" --expect-no-keys", "", "does not run the APK check with no key asset expected")

    def test_rule_fires_on_a_build_with_a_key_list(self):
        self.assertFires("-PbreakerServerStampsKey=true", '-PbreakerUpdateKeysFile="$RUNNER_TEMP/keys.txt"',
                         "does not build without an update key")

    def test_rule_fires_on_one_more_permission_of_the_publishing_job(self):
        self.assertFires("      actions: read\n", "      actions: read\n      packages: read\n",
                         "the publishing job does not have exactly its two permissions")

    def test_rule_fires_on_write_access_of_the_building_job(self):
        self.assertFires("    timeout-minutes: 90\n",
                         "    timeout-minutes: 90\n    permissions:\n      contents: write\n",
                         "asks for write access")

    def test_rule_fires_when_the_token_reaches_the_build(self):
        self.assertFires("          TAG: ${{ github.ref_name }}\n        run: python3",
                         "          TAG: ${{ github.ref_name }}\n          GH_TOKEN: ${{ github.token }}\n        run: python3",
                         "hands the token to the build")

    def test_rule_fires_when_the_publishing_job_does_not_wait_for_the_build(self):
        self.assertFires("    needs: release-apk\n", "", "publishes without the checked build of an app tag")

    def test_rule_fires_when_any_ref_is_published(self):
        self.assertFires(" && startsWith(github.ref, 'refs/tags/app-v')", "",
                         "publishes without the checked build of an app tag")

    def test_rule_fires_when_a_failed_build_is_published(self):
        self.assertFires(" && startsWith(github.ref, 'refs/tags/app-v')",
                         " && startsWith(github.ref, 'refs/tags/app-v') && always()",
                         "publishes without the checked build of an app tag")

    def test_rule_fires_on_an_overwriting_upload(self):
        self.assertFires('gh release upload "$tag"', 'gh release upload --clobber "$tag"',
                         "replaces a published file")

    def test_rule_fires_on_another_asset_name(self):
        self.assertFires('file="breaker-$name-unsigned.apk"', 'file="breaker-$name.apk"',
                         "does not make the two release files by their names")

    def test_rule_fires_on_another_glob(self):
        self.assertFires("set -- " + UNSIGNED_GLOB, "set -- android/app/build/outputs/apk/release/*.apk",
                         "does not use build-apk.sh's unsigned APK glob")

    def test_rule_fires_on_an_alignment_check_without_pages(self):
        self.assertFires('"$tools/zipalign" -c -p 4 "$apk"', '"$tools/zipalign" -c 4 "$apk"',
                         "does not check the alignment as a server does")

    def test_rule_fires_on_a_restored_cache(self):
        self.assertFires('          java-version: "25"\n', '          java-version: "25"\n          cache: gradle\n',
                         "builds the release from a cache")

    def test_rule_fires_on_the_build_cache(self):
        self.assertFires(" --no-build-cache", "", "builds the release from a cache")

    def test_rule_fires_when_the_checkout_keeps_the_token(self):
        self.assertFires("persist-credentials: false", "persist-credentials: true",
                         "leaves the token in the checkout")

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


GH_STUB = r"""#!/bin/sh
printf '%s\n' "$*" >> "$STUB_DIR/calls"
case "$1 $2" in
    "api repos/owner/repo/commits/tags/app-v1.0.0.0")
        [ -f "$STUB_DIR/tag-commit" ] || { echo "HTTP 422" >&2; exit 1; }
        cat "$STUB_DIR/tag-commit" ;;
    "release view")
        if [ -f "$STUB_DIR/view-error" ]; then cat "$STUB_DIR/view-error" >&2; exit 1; fi
        case "$*" in *isDraft*) cat "$STUB_DIR/draft" ;; esac
        ls "$STUB_DIR/assets" ;;
    "release download")
        names=""
        while [ $# -gt 0 ]; do
            case "$1" in --dir) to="$2" ;; --pattern) names="$names $2" ;; esac
            shift
        done
        mkdir -p "$to"
        for name in $names; do cp "$STUB_DIR/assets/$name" "$to/" || exit 1; done ;;
esac
"""


class PublishStepTest(unittest.TestCase):
    """The shell text of the publishing step, run with a stub gh on PATH."""

    APK = "breaker-1.0.0.0-unsigned.apk"
    COMMIT = "a" * 40

    def setUp(self):
        self.root = tempfile.mkdtemp(prefix="publish-")
        self.addCleanup(shutil.rmtree, self.root, True)
        self.assets = os.path.join(self.root, "assets")
        self.files = os.path.join(self.root, "release")
        for folder in (self.assets, self.files, os.path.join(self.root, "bin")):
            os.mkdir(folder)
        stub = os.path.join(self.root, "bin", "gh")
        self.write(stub, GH_STUB)
        os.chmod(stub, 0o755)
        self.write(os.path.join(self.root, "tag-commit"), self.COMMIT + "\n")
        self.write(os.path.join(self.root, "draft"), "false\n")
        self.write(os.path.join(self.files, self.APK), "an apk")
        with open(os.path.join(self.files, "SHA256SUMS"), "w") as fh:
            subprocess.run(["sha256sum", self.APK], cwd=self.files, stdout=fh, check=True, timeout=30)
        self.script = run_block(read(WORKFLOW), "Publish the two release files")

    def write(self, path, text):
        with open(path, "w", encoding="utf-8") as fh:
            fh.write(text)

    def publish(self):
        self.assertTrue(self.script.strip(), "the publishing step is not in the workflow")
        env = dict(os.environ, STUB_DIR=self.root, RUNNER_TEMP=self.root, GITHUB_REF_NAME="app-v1.0.0.0",
                   GH_REPO="owner/repo", GITHUB_SHA=self.COMMIT,
                   PATH=os.path.join(self.root, "bin") + os.pathsep + os.environ["PATH"])
        return subprocess.run(["bash", "-e", "-c", self.script], env=env, cwd=self.root,
                              capture_output=True, text=True, timeout=60)

    def writes(self):
        """The gh calls that change the release."""
        path = os.path.join(self.root, "calls")
        if not os.path.exists(path):
            return []
        with open(path, encoding="utf-8") as fh:
            calls = fh.read().splitlines()
        return [c for c in calls if not c.startswith(("api ", "release view", "release download"))]

    def publish_these_files_first(self):
        for name in (self.APK, "SHA256SUMS"):
            shutil.copy(os.path.join(self.files, name), self.assets)

    def test_a_tag_without_a_release_gets_one_with_the_two_files(self):
        self.write(os.path.join(self.root, "view-error"), "release not found\n")
        r = self.publish()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(len(self.writes()), 1)
        self.assertTrue(self.writes()[0].startswith(
            "release create app-v1.0.0.0 %s SHA256SUMS --verify-tag " % self.APK), self.writes())

    def test_a_release_without_the_files_gets_them(self):
        self.write(os.path.join(self.assets, "notes.txt"), "x")
        r = self.publish()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.writes(), ["release upload app-v1.0.0.0 %s SHA256SUMS" % self.APK])

    def test_a_second_run_with_the_same_files_changes_nothing(self):
        self.publish_these_files_first()
        r = self.publish()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.writes(), [])

    def test_a_second_run_with_other_files_fails_and_changes_nothing(self):
        self.publish_these_files_first()
        self.write(os.path.join(self.assets, "SHA256SUMS"), "0  %s\n" % self.APK)
        r = self.publish()
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("a published file is never replaced", r.stdout)
        self.assertEqual(self.writes(), [])

    def test_a_release_with_one_of_the_two_files_fails_and_changes_nothing(self):
        for name in (self.APK, "SHA256SUMS"):
            with self.subTest(only=name):
                self.assets_only(name)
                r = self.publish()
                self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
                self.assertIn("holds only one of the two files", r.stdout)
                self.assertEqual(self.writes(), [])

    def assets_only(self, name):
        for other in os.listdir(self.assets):
            os.unlink(os.path.join(self.assets, other))
        shutil.copy(os.path.join(self.files, name), self.assets)

    def test_a_draft_release_fails_and_changes_nothing(self):
        self.write(os.path.join(self.root, "draft"), "true\n")
        for held in ("no file", "both files"):
            with self.subTest(held=held):
                if held == "both files":
                    self.publish_these_files_first()
                r = self.publish()
                self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
                self.assertIn("the release of this tag is a draft", r.stdout)
                self.assertEqual(self.writes(), [])

    def test_a_tag_on_another_commit_fails_and_changes_nothing(self):
        for release in ("without the files", "none"):
            with self.subTest(release=release):
                self.write(os.path.join(self.root, "tag-commit"), "b" * 40 + "\n")
                if release == "none":
                    self.write(os.path.join(self.root, "view-error"), "release not found\n")
                r = self.publish()
                self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
                self.assertIn("the tag does not point to the commit of this run", r.stdout)
                self.assertEqual(self.writes(), [])

    def test_a_tag_whose_commit_cannot_be_read_fails_and_changes_nothing(self):
        os.unlink(os.path.join(self.root, "tag-commit"))
        r = self.publish()
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("the commit of the tag could not be read", r.stdout)
        self.assertEqual(self.writes(), [])

    def test_a_published_apk_that_does_not_match_its_sum_fails(self):
        for held in ("other bytes", ""):
            with self.subTest(held=held):
                self.publish_these_files_first()
                self.write(os.path.join(self.assets, self.APK), held)
                r = self.publish()
                self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
                self.assertIn("the published APK does not match its checksum", r.stdout)
                self.assertNotIn("nothing to publish", r.stdout)
                self.assertEqual(self.writes(), [])

    def test_a_listed_file_that_cannot_be_downloaded_fails(self):
        self.publish_these_files_first()
        os.unlink(os.path.join(self.assets, self.APK))
        os.symlink("nowhere", os.path.join(self.assets, self.APK))
        r = self.publish()
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("the published files could not be downloaded", r.stdout)
        self.assertEqual(self.writes(), [])

    def test_a_question_that_fails_is_not_read_as_no_release(self):
        self.write(os.path.join(self.root, "view-error"), "HTTP 502\n")
        r = self.publish()
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertEqual(self.writes(), [])

    def test_a_damaged_apk_or_a_third_file_is_not_published(self):
        self.write(os.path.join(self.root, "view-error"), "release not found\n")
        self.write(os.path.join(self.files, "extra.txt"), "x")
        self.assertEqual(self.publish().returncode, 1)
        os.unlink(os.path.join(self.files, "extra.txt"))
        self.write(os.path.join(self.files, self.APK), "another apk")
        self.assertEqual(self.publish().returncode, 1)
        self.assertEqual(self.writes(), [])


CHECKLIST = os.path.join(ROOT, "docs", "10-release-checklist.md")

# What docs/10 must keep naming: each release script in runbook order, the tag
# form, the first release's numbers (ADR-011), the unsigned-release warning and the
# smoke test. Dropping one of these from the checklist is a lost step.
CHECKLIST_STEPS = [
    "build-apk.sh", "sign-apk.sh", "write-manifest.sh", "serve-release.sh",
]
CHECKLIST_MENTIONS = [
    "app-vA.B.C.D", "versionCode = 100", 'versionName = "1.0.0.0"',
    "release_check.py version", "Never add a signed APK, a keystore or an update key",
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
        mutated = self.text.replace("Never add a signed APK, a keystore or an update key", "fine to ship")
        self.assertIn("the checklist does not mention Never add a signed APK, a keystore or an update key",
                      checklist_problems(mutated))


if __name__ == "__main__":
    unittest.main()
