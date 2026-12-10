"""Pins for the training service's native SQLite library: the launcher flags and the image recipe.

The service's SQLite driver would unpack its native library into /tmp, which the hardened
container mounts noexec. So the library is extracted at image build, loaded from
/opt/breaker/training/native, and the flags that point the driver there are written out in the
build file (the launcher's DEFAULT_JVM_OPTS) and not left to an operator's environment.

Every test READS a file; nothing is built or run here. Each file can be replaced by a scratch
copy through its environment variable, so a mutant copy shows a test goes red without editing
the real file:
  TRAINING_GRADLE_SRC        server/modules/training/build.gradle.kts
  TRAINING_START_SCRIPT_SRC  the Gradle installDist launcher (bin/training)
  TRAINING_DOCKERFILE_SRC    server/modules/deploy/images/training/Dockerfile

Run: TMPDIR=/var/tmp python3 -B -m pytest -p no:cacheprovider tests/unit/server/deploy/test_training_image_recipe.py
"""
import os
import re
import unittest

ROOT = os.path.normpath(os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    '..', '..', '..', '..',
))
GRADLE_REL = 'server/modules/training/build.gradle.kts'
START_REL = 'server/modules/training/build/install/training/bin/training'
LIB_PATH_FLAG = '-Dorg.sqlite.lib.path=/opt/breaker/training/native'
LIB_NAME_FLAG = '-Dorg.sqlite.lib.name=libsqlitejdbc.so'
NATIVE_ACCESS_FLAG = '--enable-native-access=ALL-UNNAMED'
REQUIRED_FLAGS = [LIB_PATH_FLAG, LIB_NAME_FLAG, NATIVE_ACCESS_FLAG]


def _path(env_name, rel):
    return os.environ.get(env_name) or os.path.join(ROOT, rel)


def _read(env_name, rel):
    with open(_path(env_name, rel), encoding='utf-8') as handle:
        return handle.read()


def default_jvm_args(gradle_text):
    """The string elements of the applicationDefaultJvmArgs listOf(...) literal in the
    application block, or None when the block or the literal is missing, the literal is
    repeated, or it holds anything other than string literals and commas."""
    block_start = gradle_text.find('application {')
    if block_start < 0:
        return None
    block_end = gradle_text.find('\n}', block_start)
    if block_end < 0:
        return None
    block = gradle_text[block_start:block_end]
    found = re.findall(r'applicationDefaultJvmArgs\s*=\s*listOf\(([^()]*)\)', block)
    if len(found) != 1:
        return None
    body = found[0]
    if re.sub(r'"[^"]*"|[\s,]', '', body):
        return None
    return re.findall(r'"([^"]*)"', body)


def check_start_script(text):
    """Problems with a Gradle start script's DEFAULT_JVM_OPTS assignment: one problem per
    required flag it does not hold, or one problem when the assignment is absent or repeated.
    Only the quoted tokens of that assignment count; a flag in a comment or in another variable
    does not."""
    lines = [line for line in text.splitlines() if line.startswith('DEFAULT_JVM_OPTS=')]
    if len(lines) != 1:
        return ['DEFAULT_JVM_OPTS assignment absent or repeated (%d lines)' % len(lines)]
    tokens = re.findall(r'"([^"]*)"', lines[0].partition('=')[2])
    return ['missing ' + flag for flag in REQUIRED_FLAGS if flag not in tokens]


class GradleDefaultJvmArgs(unittest.TestCase):
    """The flags sit in DEFAULT_JVM_OPTS through applicationDefaultJvmArgs, so an operator's
    JAVA_OPTS adds to them and does not replace them."""

    def setUp(self):
        self.text = _read('TRAINING_GRADLE_SRC', GRADLE_REL)

    def test_the_application_default_jvm_args_are_exactly_the_three_flags(self):  # ARM: gradle-args
        self.assertEqual(REQUIRED_FLAGS, default_jvm_args(self.text))


class StartScriptFlagCheck(unittest.TestCase):
    """check_start_script on planted launcher text: a good line and three bad ones."""

    GOOD = ('DEFAULT_JVM_OPTS=\'"' + LIB_PATH_FLAG + '" "' + LIB_NAME_FLAG + '" "'
            + NATIVE_ACCESS_FLAG + '"\'\n')

    def test_a_launcher_with_all_three_flags_has_no_problem(self):
        self.assertEqual([], check_start_script(self.GOOD))

    def test_a_launcher_without_native_access_is_refused(self):
        bad = self.GOOD.replace(' "' + NATIVE_ACCESS_FLAG + '"', '')
        self.assertEqual(['missing ' + NATIVE_ACCESS_FLAG], check_start_script(bad))

    def test_a_launcher_with_a_tmp_library_path_is_refused(self):
        bad = self.GOOD.replace(LIB_PATH_FLAG, '-Dorg.sqlite.lib.path=/tmp/native')
        self.assertEqual(['missing ' + LIB_PATH_FLAG], check_start_script(bad))

    def test_flags_only_in_a_comment_and_another_variable_are_refused(self):
        bad = ('# "' + LIB_PATH_FLAG + '" "' + LIB_NAME_FLAG + '" "' + NATIVE_ACCESS_FLAG + '"\n'
               'JAVA_OPTS=\'"' + LIB_NAME_FLAG + '"\'\n'
               'DEFAULT_JVM_OPTS=\'"-Xmx64m"\'\n')
        self.assertEqual(['missing ' + flag for flag in REQUIRED_FLAGS], check_start_script(bad))


START_SRC = _path('TRAINING_START_SCRIPT_SRC', START_REL)


@unittest.skipUnless(
    os.path.exists(START_SRC),
    'the Gradle installDist output is not built on this host '
    '(run ./gradlew :server:modules:training:installDist first)')
class RealStartScript(unittest.TestCase):
    """The generated launcher of the real build, when the build output exists."""

    def test_the_generated_launcher_carries_the_three_flags(self):
        with open(START_SRC, encoding='utf-8') as handle:
            self.assertEqual([], check_start_script(handle.read()))


DOCKERFILE_REL = 'server/modules/deploy/images/training/Dockerfile'
BASE_DIGEST = '9d77fb5aea608a432ba5d27f56955e785b8f7f2f646672f702d1c662d4de556c'
BASE_REF = 'eclipse-temurin:25-jre@sha256:' + BASE_DIGEST
ENTRY = 'org/sqlite/native/Linux/x86_64/libsqlitejdbc.so'
ELF_MAGIC = '7f454c46'
NATIVE_EXT_REGEX = r'\.(so|dylib|dll|jnilib)(\.[0-9]+)*$'
NATIVE_COPY = ('COPY --from=native --chown=root:root /stage/native/libsqlitejdbc.so '
               '/opt/breaker/training/native/libsqlitejdbc.so')


def from_lines(text):
    """(base reference, stage name or None, offset) for each FROM instruction."""
    return [(m.group(1), m.group(2), m.start()) for m in re.finditer(
        r'^FROM[ \t]+(\S+)(?:[ \t]+AS[ \t]+(\S+))?[ \t]*$', text, re.M | re.I)]


def block_after(text, opener):
    """The text from `opener` to the next `fi`, or None when the opener is absent."""
    found = re.search(re.escape(opener) + r'(.*?)\s+fi\b', text, re.S)
    return found.group(1) if found else None


class RecipeStages(unittest.TestCase):
    """Two stages, one pinned base: the native stage extracts, the final stage copies one file."""

    def setUp(self):
        self.text = _read('TRAINING_DOCKERFILE_SRC', DOCKERFILE_REL)
        self.froms = from_lines(self.text)
        self.native = self.text[self.froms[0][2]:self.froms[1][2]] if len(self.froms) == 2 else ''
        self.final = self.text[self.froms[-1][2]:] if self.froms else ''

    def test_two_from_lines_name_the_same_pinned_base(self):
        self.assertEqual(2, len(self.froms), self.froms)
        self.assertEqual(BASE_REF, self.froms[0][0])
        self.assertEqual(BASE_REF, self.froms[1][0])

    def test_the_native_stage_is_named_native_and_the_final_stage_is_not(self):
        self.assertEqual(2, len(self.froms), self.froms)
        self.assertEqual('native', self.froms[0][1])
        self.assertIsNone(self.froms[1][1])

    def test_the_final_stage_stays_as_breaker(self):
        users = re.findall(r'^USER[ \t]+(\S+)', self.final, re.M)
        self.assertTrue(users, 'no USER in the final stage')
        self.assertEqual('breaker', users[-1])


class UnzipIsNativeStageOnly(unittest.TestCase):
    """unzip is installed in the native stage and nowhere in the final image."""

    def setUp(self):
        self.text = _read('TRAINING_DOCKERFILE_SRC', DOCKERFILE_REL)
        froms = from_lines(self.text)
        self.native = self.text[froms[0][2]:froms[1][2]] if len(froms) == 2 else ''
        self.final = self.text[froms[-1][2]:] if froms else ''

    def test_unzip_is_installed_in_the_native_stage(self):
        self.assertIn('apt-get install -y --no-install-recommends unzip', self.native)

    def test_no_unzip_appears_after_the_final_from(self):
        self.assertIsNone(re.search(r'\bunzip\b', self.final))


class NativeExtraction(unittest.TestCase):
    """The native stage's checks, read from the recipe text."""

    def setUp(self):
        self.text = _read('TRAINING_DOCKERFILE_SRC', DOCKERFILE_REL)
        froms = from_lines(self.text)
        self.native = self.text[froms[0][2]:froms[1][2]] if len(froms) == 2 else ''

    def test_the_jar_scan_is_by_extension_with_the_pinned_regex(self):
        self.assertIn("grep -Eq '" + NATIVE_EXT_REGEX + "'", self.native)

    def test_the_folder_test_is_not_used(self):
        self.assertNotIn("'/native/'", self.text)

    def test_exactly_one_native_jar_or_the_build_fails(self):
        block = block_after(self.native, 'if [ "$native_count" -ne 1 ]; then')
        self.assertIsNotNone(block, 'no native-jar count check')
        self.assertIn('exit 1', block)

    def test_the_native_jar_must_be_sqlite_jdbc(self):
        self.assertIn('case "$(basename "$native_jar")" in sqlite-jdbc-*) ;; *)', self.native)
        self.assertIn('exit 1;; esac', self.native)

    def test_exactly_one_sqlite_jdbc_jar_or_the_build_fails(self):
        block = block_after(self.native, 'if [ "$sqlite_count" -ne 1 ]; then')
        self.assertIsNotNone(block, 'no sqlite-jdbc count check')
        self.assertIn('exit 1', block)

    def test_the_entry_path_is_the_x86_64_library_and_the_target_is_fixed(self):
        self.assertIn('entry="' + ENTRY + '"', self.native)
        self.assertIn('/stage/native/libsqlitejdbc.so', self.native)

    def test_the_elf_magic_check_fails_the_build(self):
        block = block_after(self.native, 'if [ "$magic" != "' + ELF_MAGIC + '" ]; then')
        self.assertIsNotNone(block, 'no ELF magic check')
        self.assertIn('exit 1', block)
        self.assertIn('od -An -tx1 -N4', self.native)

    def test_the_identity_check_takes_two_separate_digests(self):
        self.assertIn('sha256sum /stage/native/libsqlitejdbc.so', self.native)
        self.assertIn('unzip -p "$native_jar" "$entry" | sha256sum', self.native)

    def test_the_identity_check_fails_on_difference_or_empty(self):
        block = block_after(self.native, 'if [ -z "$extracted_sha" ]')
        self.assertIsNotNone(block, 'no identity check')
        self.assertIn('"$extracted_sha" != "$entry_sha"', block)
        self.assertIn('exit 1', block)

    def test_the_modes_and_owner_of_the_extracted_file(self):
        self.assertIn('chmod 0755 /stage/native;', self.native)
        self.assertIn('chmod 0644 /stage/native/libsqlitejdbc.so;', self.native)
        self.assertIn('chown root:root /stage/native /stage/native/libsqlitejdbc.so', self.native)


class FinalStageCopy(unittest.TestCase):
    """The final image takes exactly one file from the native stage, after the installDist tree."""

    def setUp(self):
        self.text = _read('TRAINING_DOCKERFILE_SRC', DOCKERFILE_REL)
        froms = from_lines(self.text)
        self.final = self.text[froms[-1][2]:] if froms else ''

    def test_only_the_one_library_is_copied_from_the_native_stage(self):
        copies = re.findall(r'^COPY[ \t]+--from=native.*$', self.text, re.M)
        self.assertEqual([NATIVE_COPY], copies)

    def test_the_library_copy_follows_the_launcher_chmod(self):
        at_copy = self.final.find('COPY --from=native')
        at_launcher = self.final.find('chmod 0755 /opt/breaker/training/bin/training')
        self.assertTrue(0 < at_launcher < at_copy, (at_launcher, at_copy))

    def test_the_native_directory_and_file_modes_in_the_final_stage(self):
        self.assertIn('chmod 0755 /opt/breaker/training/native', self.final)
        self.assertIn('chmod 0644 /opt/breaker/training/native/libsqlitejdbc.so', self.final)
        self.assertIn('chown -R root:root /opt/breaker/training/native', self.final)


class RecipeHasNoHardCodedDigest(unittest.TestCase):
    """The only 64-hex digest in the recipe is the pinned base image's."""

    def test_the_only_sha256_hex_is_the_base_digest(self):
        text = _read('TRAINING_DOCKERFILE_SRC', DOCKERFILE_REL)
        self.assertEqual(set([BASE_DIGEST]), set(re.findall(r'[0-9a-f]{64}', text)))


if __name__ == '__main__':
    unittest.main()
