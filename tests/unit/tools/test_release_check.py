"""Tests for tools/release_check.py: the release build's version and APK checks.

The checker is what the release-build workflow (.github/workflows/release-build.yml)
runs, so every rule here must be seen to fire: each test plants one fault in an
otherwise good input (a temp copy of the build file, a synthetic APK made with
zipfile, a canned `aapt2 dump badging` text) and asserts the checker names it.
A good input that passes is the control for each group.

The checker under test is tools/release_check.py unless the environment variable
RELEASE_CHECK_PATH names a copy (used to run mutants of the checker on a copy,
never on the production file).

Run: python3 -m unittest discover -s tests/unit/tools -p 'test_release_check.py'
"""
import base64
import importlib.util
import io
import os
import struct
import subprocess
import sys
import tempfile
import unittest
import warnings
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(HERE)))
CHECKER = os.environ.get("RELEASE_CHECK_PATH") or os.path.join(ROOT, "tools", "release_check.py")

spec = importlib.util.spec_from_file_location("release_check_under_test", CHECKER)
release_check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(release_check)

# The two version lines as android/app/build.gradle.kts writes them, around
# enough of the real file's shape (comments, other literals) to matter.
BUILD_FILE = """\
android {
    namespace = "dev.breaker.dictation"
    defaultConfig {
        applicationId = "dev.breaker.dictation"
        // The release numbers are set when a release is cut.
        versionCode = %(code)s
        versionName = "%(name)s"
        ndk { abiFilters += "arm64-v8a" }
    }
}
"""

KEY = base64.b64encode(bytes(range(32))).decode("ascii")


def build_file(code="2", name="0.0.0.1", extra=""):
    return BUILD_FILE % {"code": code, "name": name} + extra


def badging(package="dev.breaker.dictation", code="2", name="0.0.0.1",
            native="'arm64-v8a'", debuggable=False):
    lines = [
        "package: name='%s' versionCode='%s' versionName='%s' platformBuildVersionName='16'"
        % (package, code, name),
        "sdkVersion:'30'",
        "targetSdkVersion:'36'",
        "application: label='Breaker' icon='res/mipmap/ic_launcher.png'",
    ]
    if debuggable:
        lines.append("application-debuggable")
    if native is not None:
        lines.append("native-code: %s" % native)
    return "\n".join(lines) + "\n"


def make_apk(path, entries=None, keys=KEY + "\n", misalign=None, sig_block=False,
             off_page=None, twice=None):
    """A synthetic APK: stored entries 4-byte aligned and stored .so files on a
    page (as zipalign -p leaves them) unless named in `misalign`, or in
    `off_page` for 4 bytes alone; the entry named in `twice` is written a second
    time; optionally an APK Signing Block before the central directory."""
    if entries is None:
        entries = {
            "AndroidManifest.xml": b"manifest",
            "classes.dex": b"dex" * 10,
            "resources.arsc": b"arsc" * 7,
            "lib/arm64-v8a/libsherpa.so": b"\x7fELF" + b"\0" * 60,
        }
    entries = dict(entries)
    if keys is not None:
        entries["assets/update_keys.txt"] = keys.encode("ascii")
    misalign, off_page = set(misalign or ()), set(off_page or ())
    listed = list(entries.items()) + ([(twice, entries[twice])] if twice else [])
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as zf, warnings.catch_warnings():
        warnings.simplefilter("ignore")   # zipfile warns about a name that is there twice
        for name, data in listed:
            info = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_STORED
            header = 30 + len(name.encode("utf-8"))
            # bytes needed after the name so the data starts on its boundary
            boundary = 4096 if name.endswith(".so") and name not in off_page else 4
            need = (-(buf.tell() + header)) % boundary
            if name in misalign:
                length = 4 + (need + 1) % 4   # never a multiple that lands on the boundary
            else:
                length = need if need == 0 or need >= 4 else need + boundary
            if length:
                # one extra field: 2-byte id, 2-byte size, then padding bytes
                info.extra = struct.pack("<HH", 0xD935, length - 4) + b"\0" * (length - 4)
            zf.writestr(info, data)
    raw = buf.getvalue()
    if sig_block:
        eocd = raw.rfind(b"PK\x05\x06")
        cd_offset = struct.unpack("<I", raw[eocd + 16:eocd + 20])[0]
        block = struct.pack("<Q", 24) + struct.pack("<Q", 24) + b"APK Sig Block 42"
        raw = (raw[:cd_offset] + block + raw[cd_offset:eocd + 16]
               + struct.pack("<I", cd_offset + len(block)) + raw[eocd + 20:])
    with open(path, "wb") as fh:
        fh.write(raw)


class VersionCheckTest(unittest.TestCase):
    def problems(self, tag, text):
        return release_check.version_problems(tag, text)

    def assertNamed(self, problems, sentence):
        self.assertTrue(any(sentence in p for p in problems),
                        "expected a problem naming %r, got %r" % (sentence, problems))

    def test_control_a_matching_tag_passes(self):
        self.assertEqual(self.problems("app-v0.0.0.1", build_file()), [])

    def test_control_a_later_tag_passes(self):
        self.assertEqual(self.problems("app-v1.20.3.400", build_file("17", "1.20.3.400")), [])

    def test_a_tag_that_differs_from_the_version_name_fails(self):
        self.assertNamed(self.problems("app-v0.0.0.2", build_file()),
                         "the tag app-v0.0.0.2 does not match versionName 0.0.0.1")

    def test_a_tag_without_the_app_prefix_fails(self):
        self.assertNamed(self.problems("v0.0.0.1", build_file()),
                         "the tag is not app-vA.B.C.D")

    def test_a_three_part_tag_fails(self):
        self.assertNamed(self.problems("app-v0.0.1", build_file("2", "0.0.1")),
                         "the tag is not app-vA.B.C.D")

    def test_a_debug_version_name_fails(self):
        self.assertNamed(self.problems("app-v0.1.0-debug", build_file("1", "0.1.0-debug")),
                         "the tag is not app-vA.B.C.D")

    def test_the_debug_placeholder_name_fails_on_its_own(self):
        self.assertNamed(release_check.literal_problems(build_file("2", "0.1.0-debug")),
                         "versionName 0.1.0-debug is not four numeric parts A.B.C.D")

    def test_version_code_one_fails(self):
        self.assertNamed(self.problems("app-v0.0.0.1", build_file("1")),
                         "versionCode 1 is below 2")

    def test_a_second_version_code_fails(self):
        text = build_file(extra="android { defaultConfig { versionCode = 3 } }\n")
        self.assertNamed(self.problems("app-v0.0.0.1", text),
                         "versionCode is not assigned a whole number exactly once")

    def test_a_computed_version_code_fails(self):
        self.assertNamed(self.problems("app-v0.0.0.1", build_file("1 + 1")),
                         "versionCode is not assigned a whole number exactly once")

    def test_a_second_version_name_fails(self):
        text = build_file(extra='val x = 1\nandroid { defaultConfig { versionName = "0.0.0.9" } }\n')
        self.assertNamed(self.problems("app-v0.0.0.1", text),
                         "versionName is not assigned a plain text exactly once")

    def test_a_version_word_in_a_comment_is_not_counted(self):
        text = build_file(extra="// versionCode = 9 and versionName = \"9\" in a comment\n"
                                "/* versionCode = 8 */\n")
        self.assertEqual(self.problems("app-v0.0.0.1", text), [])

    def test_the_real_build_file_reads(self):
        """The real file's literals read (the debug placeholder today): the
        parser is not only right on the fixtures."""
        with open(os.path.join(ROOT, "android", "app", "build.gradle.kts"), encoding="utf-8") as fh:
            code, name = release_check.read_literals(fh.read())
        self.assertIsInstance(code, int)
        self.assertTrue(name)


class ApkCheckTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.apk = os.path.join(self.tmp.name, "app-release-unsigned.apk")

    def problems(self, text=None, badge=None, expect_keys=True, **apk):
        make_apk(self.apk, **apk)
        return release_check.apk_problems(
            self.apk, badge if badge is not None else badging(),
            text if text is not None else build_file(), expect_keys)

    def assertNamed(self, problems, sentence):
        self.assertTrue(any(sentence in p for p in problems),
                        "expected a problem naming %r, got %r" % (sentence, problems))

    def test_control_a_good_unsigned_apk_passes(self):
        self.assertEqual(self.problems(), [])

    def test_control_no_key_expected_and_none_present_passes(self):
        self.assertEqual(self.problems(keys=None, expect_keys=False), [])

    def test_a_wrong_package_fails(self):
        self.assertNamed(self.problems(badge=badging(package="com.edib.openwhispr")),
                         "package is com.edib.openwhispr, expected dev.breaker.dictation")

    def test_a_version_code_that_differs_from_the_build_file_fails(self):
        self.assertNamed(self.problems(badge=badging(code="3")),
                         "the APK's versionCode 3 is not the build file's 2")

    def test_a_version_name_that_differs_from_the_build_file_fails(self):
        self.assertNamed(self.problems(badge=badging(name="0.0.0.2")),
                         "the APK's versionName 0.0.0.2 is not the build file's 0.0.0.1")

    def test_a_debuggable_apk_fails(self):
        self.assertNamed(self.problems(badge=badging(debuggable=True)),
                         "the APK is debuggable")

    def test_badging_without_a_package_line_fails(self):
        self.assertNamed(self.problems(badge="sdkVersion:'30'\n"),
                         "the badging has no package line")

    def test_a_second_abi_in_the_badging_fails(self):
        self.assertNamed(self.problems(badge=badging(native="'arm64-v8a' 'x86_64'")),
                         "native code is 'arm64-v8a' 'x86_64', expected only arm64-v8a")

    def test_a_second_abi_folder_in_the_apk_fails(self):
        entries = {"AndroidManifest.xml": b"m", "lib/arm64-v8a/a.so": b"x",
                   "lib/armeabi-v7a/a.so": b"y"}
        self.assertNamed(self.problems(entries=entries),
                         "the APK carries native code for armeabi-v7a")

    def test_a_missing_key_asset_fails_when_keys_are_expected(self):
        self.assertNamed(self.problems(keys=None),
                         "assets/update_keys.txt is missing")

    def test_a_key_asset_present_when_none_is_expected_fails(self):
        self.assertNamed(self.problems(expect_keys=False),
                         "assets/update_keys.txt is present, but no key file was given")

    def test_a_key_asset_fails_the_no_key_check(self):
        make_apk(self.apk)
        self.assertNamed(release_check.apk_problems(self.apk, badging(), build_file(), False, expect_no_keys=True),
                         "assets/update_keys.txt is present, but the release APK holds no update key")

    def test_control_no_key_asset_passes_the_no_key_check(self):
        make_apk(self.apk, keys=None)
        self.assertEqual(release_check.apk_problems(
            self.apk, badging(), build_file(), False, expect_no_keys=True), [])

    def test_a_bad_key_line_fails(self):
        self.assertNamed(self.problems(keys=KEY + "\nnot-a-key\n"),
                         "assets/update_keys.txt has a line that is not a base64 key of 32 bytes")

    def test_a_jar_signature_fails(self):
        entries = {"AndroidManifest.xml": b"m", "lib/arm64-v8a/a.so": b"x",
                   "META-INF/CERT.RSA": b"sig", "META-INF/CERT.SF": b"sf"}
        self.assertNamed(self.problems(entries=entries),
                         "the APK has a v1 (JAR) signature file META-INF/CERT.RSA")

    def test_an_apk_signing_block_fails(self):
        self.assertNamed(self.problems(sig_block=True),
                         "the APK has an APK Signing Block")

    def test_a_misaligned_stored_entry_fails(self):
        self.assertNamed(self.problems(misalign={"resources.arsc"}),
                         "stored entry resources.arsc is not 4-byte aligned")

    def test_a_stored_library_off_its_page_fails(self):
        name = "lib/arm64-v8a/libsherpa.so"
        self.assertEqual(self.problems(off_page={name}), ["stored library %s is not on a 4096-byte page" % name])

    def test_a_name_that_is_there_twice_fails(self):
        self.assertEqual(self.problems(twice="classes.dex"), ["the APK holds the name classes.dex twice"])

    def test_a_file_that_is_not_a_zip_fails(self):
        with open(self.apk, "wb") as fh:
            fh.write(b"not a zip at all")
        problems = release_check.apk_problems(self.apk, badging(), build_file(), True)
        self.assertNamed(problems, "the APK is not a readable zip")


class CommandLineTest(unittest.TestCase):
    """The workflow calls the script, so the exit codes and the printed
    sentences are part of the contract."""

    def run_checker(self, *args):
        return subprocess.run([sys.executable, CHECKER, *args], capture_output=True, text=True)

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.build = os.path.join(self.tmp.name, "build.gradle.kts")
        with open(self.build, "w", encoding="utf-8") as fh:
            fh.write(build_file())

    def test_version_ok_exits_0(self):
        r = self.run_checker("version", "--tag", "app-v0.0.0.1", "--build-file", self.build)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("version ok: 0.0.0.1 (versionCode 2)", r.stdout)

    def test_version_mismatch_exits_1_and_names_it(self):
        r = self.run_checker("version", "--tag", "app-v0.0.0.9", "--build-file", self.build)
        self.assertEqual(r.returncode, 1)
        self.assertIn("does not match versionName 0.0.0.1", r.stderr)

    def test_apk_ok_and_fault_exit_codes(self):
        apk = os.path.join(self.tmp.name, "a.apk")
        badge = os.path.join(self.tmp.name, "badging.txt")
        make_apk(apk)
        with open(badge, "w", encoding="utf-8") as fh:
            fh.write(badging())
        r = self.run_checker("apk", "--apk", apk, "--badging", badge,
                             "--build-file", self.build, "--expect-keys")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("apk ok", r.stdout)
        with open(badge, "w", encoding="utf-8") as fh:
            fh.write(badging(debuggable=True))
        r = self.run_checker("apk", "--apk", apk, "--badging", badge,
                             "--build-file", self.build, "--expect-keys")
        self.assertEqual(r.returncode, 1)
        self.assertIn("the APK is debuggable", r.stderr)

    def test_the_no_key_option_passes_without_and_fails_with_the_key_asset(self):
        apk = os.path.join(self.tmp.name, "a.apk")
        badge = os.path.join(self.tmp.name, "badging.txt")
        with open(badge, "w", encoding="utf-8") as fh:
            fh.write(badging())
        args = ("apk", "--apk", apk, "--badging", badge, "--build-file", self.build, "--expect-no-keys")
        make_apk(apk, keys=None)
        r = self.run_checker(*args)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn(", no update key", r.stdout)
        make_apk(apk)
        r = self.run_checker(*args)
        self.assertEqual(r.returncode, 1, r.stderr)
        self.assertIn("the release APK holds no update key", r.stderr)
        r = self.run_checker(*args, "--expect-keys")
        self.assertEqual(r.returncode, 2)

    def test_a_missing_argument_is_a_usage_error(self):
        r = self.run_checker("version", "--tag", "app-v0.0.0.1")
        self.assertEqual(r.returncode, 2)


if __name__ == "__main__":
    unittest.main()
