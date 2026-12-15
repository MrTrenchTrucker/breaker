#!/usr/bin/env python3
"""tools/sherpa-asr/Dockerfile recipe guards.

The sherpa-asr recipe builds the ASR-only sherpa-onnx AAR for Android.
This test reads the recipe as text and verifies the pins that make it
reproducible and auditable. A guard only counts a line that Docker would
run: comment lines are dropped before any check, and each check must sit
in the same RUN instruction as the download or clone it protects.

Guards (each a small function returning a problem string or None):
- G1: the first FROM is exactly ubuntu:24.04 pinned by digest, AS builder
- G2: the NDK download keeps its sha256 ARG and a live sha256sum -c check in the RUN that downloads it
- G3: the command-line tools download keeps its sha256 ARG and a live sha256sum -c check in the RUN that downloads it
- G4: the onnxruntime download keeps its sha256 ARG and a live sha256sum -c check in the RUN that downloads it
- G5: the sherpa-onnx commit ARG, and a live git rev-parse HEAD comparison that exits 1, in the RUN that clones it
- G6: the platform download keeps its sha256 ARG and a live sha256sum -c check in the RUN that downloads it
- G7: the build-tools download keeps its sha256 ARG and a live sha256sum -c check in the RUN that downloads it
- G8: the recipe installs no SDK packages via sdkmanager; the packages are vendored as checked downloads
- G9: the Gradle distribution hash ARG and the printf that writes distributionSha256Sum sit before the gradlew RUN
- G10: the verification-metadata.xml COPY sits before the gradlew RUN

Each guard has failing samples: an edited copy of the recipe that breaks one
property (the ARG gone, the check gone, the check commented out, the check
turned into a no-op, the check moved to another RUN), and the guard must
return a problem. The real file produces none.

Run: python3 -m unittest discover -s tests/unit/tools -t tests/unit/tools -p test_sherpa_asr_recipe.py
"""

import os
import re
import unittest

REPO_ROOT = os.path.dirname(
    os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
)
RECIPE_REL = "tools/sherpa-asr/Dockerfile"


def _recipe_text():
    path = os.path.join(REPO_ROOT, RECIPE_REL)
    with open(path, encoding="utf-8") as handle:
        return handle.read()


# Expected pinned values (the base digest was read from the registry on 2026-12-14; the checksums are the ones the recipe carries)
EXPECTED_FROM = "ubuntu:24.04@sha256:534baea6a22c03a63003dbc8dbe78fe34bc0d7e595d9a9dc9834884ff530eb55 AS builder"
NDK_SHA256_ARG = "NDK_ZIP_SHA256=601246087a682d1944e1e16dd85bc6e49560fe8b6d61255be2829178c8ed15d9"
CMDLINE_SHA256_ARG = "CMDLINE_TOOLS_SHA256=0877a1d048fe4a24efe2eff536ca4223f7adeb58648bb81909d33c446918cfa8"
ONNXRUNTIME_SHA256_ARG = "ONNXRUNTIME_ZIP_SHA256=01518867f78241138b6aa25925802e843a4fa9085af8d303d49e35bbb52aff4d"
SHERPA_COMMIT_ARG = "SHERPA_ONNX_COMMIT=11afbd009a7f8c08f4bcf2fc1b265d0df4670fbf"
PLATFORM_SHA256_ARG = "PLATFORM_ZIP_SHA256=16fdb74c55e59ae3ef52def135aec713508467bd56d7dabcd8c9be31fa8b20f3"
BUILDTOOLS_SHA256_ARG = "BUILDTOOLS_ZIP_SHA256=e858c4b60069d0431051b225d384413b1643e1289b00a4825aed347f25bd510f"
# The Gradle distribution hash, written into gradle-wrapper.properties by the printf RUN below.
GRADLE_DISTRIBUTION_SHA256_ARG = "GRADLE_DISTRIBUTION_SHA256=9631d53cf3e74bfa726893aee1f8994fee4e060c401335946dba2156f440f24c"
GRADLE_ARG_LINE = "ARG " + GRADLE_DISTRIBUTION_SHA256_ARG
GRADLE_PRINTF_RUN = "RUN printf 'distributionSha256Sum=%s\\n' \"${GRADLE_DISTRIBUTION_SHA256}\" >> gradle/wrapper/gradle-wrapper.properties"
GRADLE_METADATA_COPY = "COPY verification-metadata.xml /src/android/SherpaOnnxAar/gradle/verification-metadata.xml"
GRADLEW_RUN = "RUN ./gradlew :sherpa_onnx:assembleRelease --no-daemon"

# The checking command of each download, and the command that starts that download.
NDK_CHECK = 'echo "${NDK_ZIP_SHA256}  /tmp/ndk.zip" | sha256sum -c -'
NDK_DOWNLOAD = "curl -fL -o /tmp/ndk.zip"
CMDLINE_CHECK = 'echo "${CMDLINE_TOOLS_SHA256}  /tmp/cmdline-tools.zip" | sha256sum -c -'
CMDLINE_DOWNLOAD = "curl -fL -o /tmp/cmdline-tools.zip"
ONNXRUNTIME_CHECK = 'echo "${ONNXRUNTIME_ZIP_SHA256}  /tmp/onnxruntime-android.zip" | sha256sum -c -'
ONNXRUNTIME_DOWNLOAD = "curl -fL -o /tmp/onnxruntime-android.zip"
PLATFORM_CHECK = 'echo "${PLATFORM_ZIP_SHA256}  /tmp/platform-34.zip" | sha256sum -c -'
PLATFORM_DOWNLOAD = "curl -fL -o /tmp/platform-34.zip"
BUILDTOOLS_CHECK = 'echo "${BUILDTOOLS_ZIP_SHA256}  /tmp/build-tools-34.zip" | sha256sum -c -'
BUILDTOOLS_DOWNLOAD = "curl -fL -o /tmp/build-tools-34.zip"
# The commit check: clone, resolve HEAD, compare with the pinned commit, exit 1 on a difference.
SHERPA_CLONE = "git clone"
SHERPA_ACTUAL = 'actual="$(git rev-parse HEAD)"'
SHERPA_IF = '&& if [ "$actual" != "${SHERPA_ONNX_COMMIT}" ]; then'
SHERPA_EXIT = "exit 1;"
# The sdkmanager package install the recipe must NOT carry; the packages are vendored.
SDKMANAGER_LICENSES_RUN = "RUN yes | sdkmanager --licenses >/dev/null"
SDKMANAGER_PACKAGE_INSTALL = 'sdkmanager "platforms;android-34" "build-tools;34.0.0"'


# --- reading the recipe the way Docker does ---------------------------------

def _live_lines(text):
    """The recipe's lines without comment lines (a first non-blank character of #)."""
    return [line for line in text.split("\n") if not line.lstrip().startswith("#")]


def _run_blocks(text):
    """Every RUN instruction as one string: the RUN line plus its backslash-continued lines, comments dropped."""
    blocks = []
    current = None
    for line in _live_lines(text):
        if current is not None:
            current.append(line)
            if not line.rstrip().endswith("\\"):
                blocks.append("\n".join(current))
                current = None
        elif line.startswith("RUN "):
            if line.rstrip().endswith("\\"):
                current = [line]
            else:
                blocks.append(line)
    if current:
        blocks.append("\n".join(current))
    return blocks


def _arg_present(text, arg):
    return any(line.strip() == "ARG " + arg for line in _live_lines(text))


# --- guards ---------------------------------------------------------------

def _from_problem(text):
    """G1: FROM must be exactly the pinned base with digest."""
    if not re.search(r'(?m)^FROM %s[ \t]*$' % re.escape(EXPECTED_FROM), text):
        return "sherpa-asr: FROM must be the pinned base '%s'" % EXPECTED_FROM
    return None


def _download_problem(text, label, arg, download, check):
    """The sha256 ARG is live, and one live RUN instruction holds both the download and its check."""
    if not _arg_present(text, arg):
        return "sherpa-asr: %s sha256 ARG missing or changed" % label
    for block in _run_blocks(text):
        if download in block and check in block:
            return None
    return "sherpa-asr: %s sha256sum check is not live in the RUN that downloads it" % label


def _ndk_problem(text):
    """G2: NDK."""
    return _download_problem(text, "NDK", NDK_SHA256_ARG, NDK_DOWNLOAD, NDK_CHECK)


def _cmdline_problem(text):
    """G3: command-line tools."""
    return _download_problem(text, "command-line tools", CMDLINE_SHA256_ARG, CMDLINE_DOWNLOAD, CMDLINE_CHECK)


def _onnxruntime_problem(text):
    """G4: onnxruntime."""
    return _download_problem(text, "onnxruntime", ONNXRUNTIME_SHA256_ARG, ONNXRUNTIME_DOWNLOAD, ONNXRUNTIME_CHECK)


def _sherpa_commit_problem(text):
    """G5: the commit ARG is live, and the RUN that clones holds the resolve, the comparison and an exit 1 after it."""
    if not _arg_present(text, SHERPA_COMMIT_ARG):
        return "sherpa-asr: sherpa-onnx commit ARG missing or changed"
    for block in _run_blocks(text):
        if SHERPA_CLONE not in block or SHERPA_ACTUAL not in block:
            continue
        at = block.find(SHERPA_IF)
        if at >= 0 and 0 < block.find(SHERPA_EXIT, at) - at < 300:
            return None
    return "sherpa-asr: the clone's HEAD comparison with the pinned commit, with an exit 1, is not live"


def _platform_problem(text):
    """G6: platform."""
    return _download_problem(text, "platform", PLATFORM_SHA256_ARG, PLATFORM_DOWNLOAD, PLATFORM_CHECK)


def _buildtools_problem(text):
    """G7: build-tools."""
    return _download_problem(text, "build-tools", BUILDTOOLS_SHA256_ARG, BUILDTOOLS_DOWNLOAD, BUILDTOOLS_CHECK)


def _sdkmanager_install_problem(text):
    """G8: the recipe installs no SDK packages via sdkmanager; they are vendored."""
    for line in _live_lines(text):
        if 'sdkmanager "platforms' in line or 'sdkmanager "build-tools' in line:
            return "sherpa-asr: the recipe installs SDK packages via sdkmanager; they must be vendored as checked downloads"
    return None


def _gradle_distribution_problem(text):
    """G9: the Gradle distribution hash ARG and the printf that writes it sit before the gradlew RUN."""
    live = _live_lines(text)
    if not any(line.strip() == GRADLE_ARG_LINE for line in live):
        return "sherpa-asr: GRADLE_DISTRIBUTION_SHA256 ARG missing or changed"
    printf_hits = [line for line in live if line.strip() == GRADLE_PRINTF_RUN]
    if len(printf_hits) != 1:
        return "sherpa-asr: the distributionSha256Sum printf RUN is missing, duplicated, or changed"
    gradlew_idx = next((i for i, line in enumerate(live) if line.strip() == GRADLEW_RUN), None)
    if gradlew_idx is None:
        return "sherpa-asr: the gradlew RUN is missing"
    arg_idx = next(i for i, line in enumerate(live) if line.strip() == GRADLE_ARG_LINE)
    printf_idx = next(i for i, line in enumerate(live) if line.strip() == GRADLE_PRINTF_RUN)
    if arg_idx > gradlew_idx:
        return "sherpa-asr: the GRADLE_DISTRIBUTION_SHA256 ARG sits after the gradlew RUN"
    if printf_idx > gradlew_idx:
        return "sherpa-asr: the distributionSha256Sum printf RUN sits after the gradlew RUN"
    return None


def _gradle_metadata_copy_problem(text):
    """G10: the verification-metadata.xml COPY sits before the gradlew RUN."""
    live = _live_lines(text)
    copy_hits = [line for line in live if line.strip() == GRADLE_METADATA_COPY]
    if len(copy_hits) != 1:
        return "sherpa-asr: the verification-metadata.xml COPY is missing, duplicated, or changed"
    gradlew_idx = next((i for i, line in enumerate(live) if line.strip() == GRADLEW_RUN), None)
    if gradlew_idx is None:
        return "sherpa-asr: the gradlew RUN is missing"
    copy_idx = next(i for i, line in enumerate(live) if line.strip() == GRADLE_METADATA_COPY)
    if copy_idx > gradlew_idx:
        return "sherpa-asr: the verification-metadata.xml COPY sits after the gradlew RUN"
    return None


ALL_GUARDS = (
    _from_problem,
    _ndk_problem,
    _cmdline_problem,
    _onnxruntime_problem,
    _sherpa_commit_problem,
    _platform_problem,
    _buildtools_problem,
    _sdkmanager_install_problem,
    _gradle_distribution_problem,
    _gradle_metadata_copy_problem,
)


def _all_problems(text):
    problems = []
    for guard in ALL_GUARDS:
        message = guard(text)
        if message:
            problems.append(message)
    return problems


# --- tests ----------------------------------------------------------------

class SherpaAsrRecipeRealFile(unittest.TestCase):
    """The real recipe file passes all guards."""

    def test_real_recipe_is_clean(self):
        problems = _all_problems(_recipe_text())
        self.assertEqual([], problems, "real recipe: %r" % (problems,))


class SherpaAsrRecipeReader(unittest.TestCase):
    """The helpers read the recipe as Docker does."""

    def test_a_comment_line_inside_a_run_is_dropped_and_the_run_continues(self):
        text = "RUN a \\\n    # && hidden \\\n    && b\nRUN c\n"
        self.assertEqual(["RUN a \\\n    && b", "RUN c"], _run_blocks(text))

    def test_the_real_recipe_has_a_run_that_downloads_and_checks_each_file(self):
        blocks = _run_blocks(_recipe_text())
        for download, check in ((NDK_DOWNLOAD, NDK_CHECK), (CMDLINE_DOWNLOAD, CMDLINE_CHECK),
                                (ONNXRUNTIME_DOWNLOAD, ONNXRUNTIME_CHECK)):
            self.assertEqual(1, sum(1 for b in blocks if download in b and check in b), download)


class SherpaAsrRecipeFailingSamples(unittest.TestCase):
    """Each guard catches each way its property can be lost."""

    def _mutate(self, old, new):
        real = _recipe_text()
        self.assertEqual(1, real.count(old), "the edit must match exactly once: " + old)
        return real.replace(old, new, 1)

    def _comment_out(self, needle):
        """The real recipe with the one line holding [needle] turned into a comment line."""
        lines = _recipe_text().split("\n")
        hits = [i for i, line in enumerate(lines) if needle in line]
        self.assertEqual(1, len(hits), "the line must be unique: " + needle)
        indent = lines[hits[0]][: len(lines[hits[0]]) - len(lines[hits[0]].lstrip())]
        lines[hits[0]] = indent + "# " + lines[hits[0]].lstrip()
        return "\n".join(lines)

    def _fails(self, guard, sample):
        self.assertIsNotNone(guard(sample))
        self.assertIn(guard(sample), _all_problems(sample))

    def _move_line_after(self, needle, anchor):
        """The real recipe with the one line holding [needle] moved to just after the line holding [anchor]."""
        lines = _recipe_text().split("\n")
        hits = [i for i, line in enumerate(lines) if needle in line]
        self.assertEqual(1, len(hits), "the line must be unique: " + needle)
        line = lines.pop(hits[0])
        anchor_hits = [i for i, l in enumerate(lines) if anchor in l]
        self.assertEqual(1, len(anchor_hits), "the anchor must be unique: " + anchor)
        lines.insert(anchor_hits[0] + 1, line)
        return "\n".join(lines)

    # G1
    def test_from_digest_dropped_fails(self):
        self._fails(_from_problem, self._mutate("FROM %s" % EXPECTED_FROM, "FROM ubuntu:24.04 AS builder"))

    def test_from_digest_changed_fails(self):
        changed = EXPECTED_FROM.replace("530eb55", "530eb56")
        self._fails(_from_problem, self._mutate("FROM %s" % EXPECTED_FROM, "FROM %s" % changed))

    # G2 to G4: the three downloads
    def _download_cases(self, guard, arg, check):
        self._fails(guard, self._mutate("ARG %s\n" % arg, ""))
        self._fails(guard, self._comment_out("ARG " + arg))
        self._fails(guard, self._mutate(check, 'echo "SKIPPED"'))
        self._fails(guard, self._mutate(check, check.replace("| sha256sum -c -", "| cat")))
        self._fails(guard, self._comment_out(check))

    def test_ndk_loses_its_check_in_every_way(self):
        self._download_cases(_ndk_problem, NDK_SHA256_ARG, NDK_CHECK)

    def test_cmdline_loses_its_check_in_every_way(self):
        self._download_cases(_cmdline_problem, CMDLINE_SHA256_ARG, CMDLINE_CHECK)

    def test_onnxruntime_loses_its_check_in_every_way(self):
        self._download_cases(_onnxruntime_problem, ONNXRUNTIME_SHA256_ARG, ONNXRUNTIME_CHECK)

    # G6 and G7: the two vendored SDK downloads
    def test_platform_loses_its_check_in_every_way(self):
        self._download_cases(_platform_problem, PLATFORM_SHA256_ARG, PLATFORM_CHECK)

    def test_buildtools_loses_its_check_in_every_way(self):
        self._download_cases(_buildtools_problem, BUILDTOOLS_SHA256_ARG, BUILDTOOLS_CHECK)

    # G8: the sdkmanager install
    def test_real_recipe_has_no_sdkmanager_install(self):
        self.assertIsNone(_sdkmanager_install_problem(_recipe_text()))
        sample = self._mutate(SDKMANAGER_LICENSES_RUN, SDKMANAGER_LICENSES_RUN + " && " + SDKMANAGER_PACKAGE_INSTALL)
        self._fails(_sdkmanager_install_problem, sample)

    def test_a_check_moved_to_another_run_does_not_count(self):
        real = _recipe_text()
        line = [l for l in real.split("\n") if NDK_CHECK in l][0]
        sample = real.replace(line, "    && true \\", 1) + "\nRUN " + NDK_CHECK + "\n"
        self._fails(_ndk_problem, sample)

    # G5: the commit check
    def test_sherpa_commit_arg_removed_fails(self):
        self._fails(_sherpa_commit_problem, self._mutate("ARG %s\n" % SHERPA_COMMIT_ARG, ""))

    def test_sherpa_exit_commented_out_fails(self):
        self._fails(_sherpa_commit_problem, self._comment_out("exit 1; \\"))

    def test_sherpa_exit_turned_into_true_fails(self):
        self._fails(_sherpa_commit_problem, self._mutate("exit 1; \\", "true; \\"))

    def test_sherpa_comparison_commented_out_fails(self):
        self._fails(_sherpa_commit_problem, self._comment_out(SHERPA_IF))

    def test_sherpa_comparison_made_always_true_fails(self):
        self._fails(_sherpa_commit_problem, self._mutate('"$actual" != "${SHERPA_ONNX_COMMIT}"', '"$actual" == "${SHERPA_ONNX_COMMIT}"'))

    def test_sherpa_resolve_commented_out_fails(self):
        self._fails(_sherpa_commit_problem, self._comment_out(SHERPA_ACTUAL))

    # G9: the Gradle distribution hash
    def test_real_recipe_gradle_distribution_pins_are_in_order(self):
        self.assertIsNone(_gradle_distribution_problem(_recipe_text()))

    def test_gradle_distribution_arg_dropped_fails(self):
        self._fails(_gradle_distribution_problem, self._mutate(GRADLE_ARG_LINE + "\n", ""))

    def test_gradle_distribution_arg_one_digit_changed_fails(self):
        changed = GRADLE_DISTRIBUTION_SHA256_ARG[:-1] + "0"
        self._fails(_gradle_distribution_problem, self._mutate(GRADLE_ARG_LINE, "ARG " + changed))

    def test_gradle_printf_run_dropped_fails(self):
        self._fails(_gradle_distribution_problem, self._mutate(GRADLE_PRINTF_RUN + "\n", ""))

    def test_gradle_printf_run_commented_out_fails(self):
        self._fails(_gradle_distribution_problem, self._comment_out("distributionSha256Sum="))

    def test_gradle_printf_moved_after_gradlew_fails(self):
        self._fails(_gradle_distribution_problem, self._move_line_after(GRADLE_PRINTF_RUN, GRADLEW_RUN))

    # G10: the verification-metadata COPY
    def test_real_recipe_gradle_metadata_copy_is_in_order(self):
        self.assertIsNone(_gradle_metadata_copy_problem(_recipe_text()))

    def test_gradle_metadata_copy_dropped_fails(self):
        self._fails(_gradle_metadata_copy_problem, self._mutate(GRADLE_METADATA_COPY + "\n", ""))

    def test_gradle_metadata_copy_moved_after_gradlew_fails(self):
        self._fails(_gradle_metadata_copy_problem, self._move_line_after(GRADLE_METADATA_COPY, GRADLEW_RUN))

    def test_gradle_metadata_copy_points_at_another_path_fails(self):
        self._fails(_gradle_metadata_copy_problem, self._mutate(GRADLE_METADATA_COPY, "COPY verification-metadata.xml /src/android/SherpaOnnxAar/gradle/other.xml"))


if __name__ == "__main__":
    unittest.main()
