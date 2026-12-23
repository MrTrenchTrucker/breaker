"""Unit tests for the owner rule on the folders above the staging folder, and
for the rule that --staging is an absolute path.

A folder above the staging folder can be renamed by its owner, so its owner
must be root or the running user. The tests drive the REAL deploy-common.sh,
install.sh, update.sh and rollback.sh. No test can change an owner, so a stub
`stat` answers `-c '%a %u'` for the paths listed in a table file and hands
every other call to the real binary. The git stub records its calls and fails,
so a run that gets as far as the pull is visible and ends there.

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_staging_owner.py'
"""
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[4]
SCRIPTS = REPO_ROOT / "server" / "modules" / "deploy" / "scripts"
COMMON = SCRIPTS / "deploy-common.sh"
SCRIPT_NAMES = ("install.sh", "update.sh", "rollback.sh")

FAKE_STAT = """#!/bin/sh
for a; do last=$a; done
case " $* " in
    *" -c %a %u "*)
        while IFS='|' read -r path answer; do
            if [ "$last" = "$path" ]; then
                [ "$answer" = fail ] && exit 1
                printf '%s\\n' "$answer"
                exit 0
            fi
        done < "$STUB_STAT_TABLE"
        ;;
esac
exec "$STUB_REAL_STAT" "$@"
"""

STUB_GIT = """#!/bin/sh
printf 'git %s\\n' "$*" >> "$STUB_LOG"
exit 1
"""

STUB_DOCKER = """#!/bin/sh
case "$*" in
    "compose version") echo "Docker Compose version v2.38.1" ;;
esac
exit 0
"""

STUB_JAVA = """#!/bin/sh
echo 'openjdk version "25.0.1"' >&2
"""


def refusal(folder):
    return ("deploy: --staging lies in or under a folder owned by another user: %s; "
            "pick a folder owned by the running user or leave --staging out\n" % folder)


def default_refusal(folder):
    return ("deploy: the default staging folder lies in or under a folder owned by another "
            "user: %s; give --staging with a folder owned by the running user\n" % folder)


DOTDOT_REFUSAL = ("deploy: --staging must not have a .. part in its path; "
                  "give the path without it\n")


class StagingOwnerCase(unittest.TestCase):
    def setUp(self):
        self._td = tempfile.TemporaryDirectory()
        self.tmp = Path(self._td.name).resolve()
        os.chmod(str(self.tmp), 0o700)
        self.bin = self.tmp / "bin"
        self.bin.mkdir()
        for name, text in (("stat", FAKE_STAT), ("git", STUB_GIT), ("docker", STUB_DOCKER),
                           ("java", STUB_JAVA)):
            (self.bin / name).write_text(text, encoding="utf-8")
            os.chmod(str(self.bin / name), 0o755)
        self.table = self.tmp / "stat-table"
        self.table.write_text("", encoding="utf-8")
        self.log = self.tmp / "git.log"
        self.log.write_text("", encoding="utf-8")
        self.env = {name: value for name, value in os.environ.items()
                    if not name.startswith("BREAKER_")}
        self.env.update({
            "PATH": "%s:%s" % (self.bin, os.environ.get("PATH", "")),
            "JAVA_HOME": "",
            "STUB_REAL_STAT": str(shutil.which("stat")),
            "STUB_STAT_TABLE": str(self.table),
            "STUB_LOG": str(self.log),
            "BREAKER_STAGING_BASE": str(self.tmp),
        })
        self.stranger = os.getuid() + 1

    def tearDown(self):
        self._td.cleanup()

    def make_dir(self, *parts, mode=0o755):
        path = self.tmp.joinpath(*parts)
        path.mkdir()
        os.chmod(str(path), mode)
        return path

    def answer(self, path, text):
        with self.table.open("a", encoding="utf-8") as table:
            table.write("%s|%s\n" % (path, text))

    def call(self, function, path, running_uid=None, given=""):
        """Run a helper of the real file; running_uid replaces its uid read and
        given is the second argument, the value of --staging."""
        override = ""
        if running_uid is not None:
            override = "deploy_running_uid() { echo %d; }; " % running_uid
        return subprocess.run(
            ["sh", "-c", '. "$1"; %s%s "$2" "$3"' % (override, function), "sh",
             str(COMMON), str(path), str(given)],
            env=self.env, capture_output=True, text=True, timeout=30)

    def run_script(self, name, staging=None, first=("sh",)):
        """Run a script; staging None leaves --staging out, first starts it."""
        option = [] if staging is None else ["--staging", str(staging)]
        return subprocess.run(
            [*first, str(SCRIPTS / name), "--remote", "https://example.invalid/breaker.git",
             "--tag", "v1.0.0", "--env-file", str(self.tmp / "stack.env"), *option],
            env=self.env, cwd=str(self.tmp), capture_output=True, text=True, timeout=60)

    def git_calls(self):
        return self.log.read_text(encoding="utf-8")


class AncestorOwnerTest(StagingOwnerCase):
    def setUp(self):
        super().setUp()
        self.above = self.make_dir("above")
        self.parent = self.make_dir("above", "run", mode=0o700)

    def test_a_folder_of_another_user_above_is_refused_whatever_its_mode(self):
        for mode in ("700", "755", "1777", "0"):
            with self.subTest(mode=mode):
                self.table.write_text("", encoding="utf-8")
                self.answer(self.above, "%s %d" % (mode, self.stranger))
                self.assertEqual(self.call("deploy_ancestors_ok", self.parent).returncode, 1)
                self.assertEqual(self.call("deploy_dir_writable", self.parent).returncode, 1)

    def test_a_folder_of_another_user_far_above_is_refused(self):
        self.answer(self.tmp, "755 %d" % self.stranger)
        self.assertEqual(self.call("deploy_ancestors_ok", self.parent).returncode, 1)

    def test_folders_of_root_and_of_the_running_user_above_are_accepted(self):
        for owner in (0, os.getuid()):
            with self.subTest(owner=owner):
                self.table.write_text("", encoding="utf-8")
                self.answer(self.above, "755 %d" % owner)
                self.assertEqual(self.call("deploy_ancestors_ok", self.parent).returncode, 0)
                self.assertEqual(self.call("deploy_dir_writable", self.parent).returncode, 0)

    def test_a_sticky_shared_folder_of_root_above_is_accepted(self):
        self.answer(self.above, "1777 0")
        self.assertEqual(self.call("deploy_ancestors_ok", self.parent).returncode, 0)

    def test_an_open_folder_of_root_above_is_refused(self):
        self.answer(self.above, "777 0")
        self.assertEqual(self.call("deploy_ancestors_ok", self.parent).returncode, 1)

    def test_a_stat_that_fails_or_gives_no_full_answer_is_refused(self):
        for text in ("fail", "", "0", "755", "755 ", " 0", "? ?"):
            with self.subTest(answer=text):
                self.table.write_text("", encoding="utf-8")
                self.answer(self.above, text)
                self.assertEqual(self.call("deploy_ancestors_ok", self.parent).returncode, 1)

    def test_a_running_uid_that_cannot_be_read_is_refused(self):
        for path in [self.above] + list(self.above.parents):
            self.answer(path, "755 0")
        r = subprocess.run(
            ["sh", "-c", '. "$1"; deploy_running_uid() { return 1; }; deploy_ancestors_ok "$2"',
             "sh", str(COMMON), str(self.parent)],
            env=self.env, capture_output=True, text=True, timeout=30)
        self.assertEqual(r.returncode, 1, r.stderr)

    def test_root_is_refused_below_the_home_of_a_normal_user(self):
        for path in [self.above] + list(self.above.parents):
            self.answer(path, "755 0")
        self.answer(self.parent, "700 %d" % self.stranger)
        self.assertEqual(self.call("deploy_staging_above_ok", self.parent / "x", 0).returncode, 1,
                         "the parent has a normal user as its owner")
        self.assertEqual(self.call("deploy_staging_above_ok", self.above / "x", 0).returncode, 0,
                         "every folder there has root as its owner")


class AboveCheckTest(StagingOwnerCase):
    """deploy_staging_above_ok: the check that runs before the parent exists."""

    def test_the_message_names_the_folder_and_says_what_to_do(self):
        above = self.make_dir("above")
        self.answer(above, "755 %d" % self.stranger)
        for parent in (above, above / "run", above / "deep" / "run"):
            with self.subTest(parent=parent):
                r = self.call("deploy_staging_above_ok", parent, given=parent / "stage")
                self.assertEqual((r.returncode, r.stdout, r.stderr), (1, "", refusal(above)))
                r = self.call("deploy_staging_above_ok", parent)
                self.assertEqual((r.returncode, r.stdout, r.stderr),
                                 (1, "", default_refusal(above)))

    def test_a_dotdot_part_is_refused_and_a_name_with_dots_is_not(self):
        above = self.make_dir("above")
        for tail in ("..", "../above", "absent/../../above", "../above/", "absent/.."):
            with self.subTest(tail=tail):
                parent = "%s/%s" % (above, tail)
                r = self.call("deploy_staging_above_ok", parent, given=parent + "/stage")
                self.assertEqual((r.returncode, r.stdout, r.stderr), (1, "", DOTDOT_REFUSAL))
        for tail in ("..run", "run..", "...", "."):
            with self.subTest(tail=tail):
                parent = "%s/%s" % (above, tail)
                r = self.call("deploy_staging_above_ok", parent, given=parent + "/stage")
                self.assertEqual((r.returncode, r.stdout, r.stderr), (0, "", ""))

    def test_an_open_folder_above_gets_the_general_message(self):
        above = self.make_dir("above", mode=0o777)
        r = self.call("deploy_staging_above_ok", above / "run")
        self.assertEqual((r.returncode, r.stdout, r.stderr),
                         (1, "", "deploy: STAGING_PARENT is not a writable directory\n"))

    def test_an_own_folder_present_or_absent_passes_in_silence(self):
        above = self.make_dir("above")
        for parent in (above, above / "run", above / "deep" / "run", "/", ""):
            with self.subTest(parent=parent):
                r = self.call("deploy_staging_above_ok", parent)
                self.assertEqual((r.returncode, r.stdout, r.stderr), (0, "", ""))

    def test_the_default_staging_folder_passes(self):
        base = self.make_dir("base", mode=0o1777)
        self.answer(base, "1777 0")
        self.env["BREAKER_STAGING_BASE"] = str(base)
        r = self.call("deploy_staging_default", "")
        self.assertEqual(r.returncode, 0, r.stderr)
        parent = Path(r.stdout.strip()).parent
        r = self.call("deploy_staging_above_ok", parent)
        self.assertEqual((r.returncode, r.stdout, r.stderr), (0, "", ""))
        self.assertEqual(self.call("deploy_dir_writable", parent).returncode, 0)


class ScriptStagingTest(StagingOwnerCase):
    def test_a_folder_of_another_user_above_stops_each_script_before_the_pull(self):
        for name in SCRIPT_NAMES:
            with self.subTest(script=name):
                above = self.make_dir("above-" + name)
                self.answer(above, "755 %d" % self.stranger)
                r = self.run_script(name, above / "run" / "stage")
                self.assertEqual(r.returncode, 1, r.stderr)
                self.assertEqual(r.stderr, refusal(above))
                self.assertEqual(self.git_calls(), "")
                self.assertEqual(list(above.iterdir()), [], "nothing may be made in that folder")

    def test_a_dotdot_part_cannot_hide_a_folder_of_another_user(self):
        for name in SCRIPT_NAMES:
            with self.subTest(script=name):
                above = self.make_dir("above-" + name)
                self.answer(above, "755 %d" % self.stranger)
                absent = self.tmp / ("absent-" + name)
                r = self.run_script(name, "%s/../%s/run/stage" % (absent, above.name))
                self.assertEqual(r.returncode, 1, r.stderr)
                self.assertEqual(r.stderr, DOTDOT_REFUSAL)
                self.assertEqual(self.git_calls(), "")
                self.assertEqual(list(above.iterdir()), [], "nothing may be made in that folder")
                self.assertFalse(absent.exists())

    def test_a_refused_default_folder_asks_for_the_option(self):
        for name in SCRIPT_NAMES:
            with self.subTest(script=name):
                base = self.make_dir("base-" + name)
                self.answer(base, "755 %d" % self.stranger)
                self.env["BREAKER_STAGING_BASE"] = str(base)
                r = self.run_script(name)
                self.assertEqual(r.returncode, 1, r.stderr)
                self.assertEqual(r.stderr, default_refusal(base))
                self.assertEqual(self.git_calls(), "")

    def test_a_refused_run_removes_no_file_of_that_folder(self):
        # exec keeps the pid, so the file has the name of the run's own record.
        plant = 'printf keep > "$0/update-schema-before.$$"; exec sh "$@"'
        for name in SCRIPT_NAMES:
            with self.subTest(script=name):
                above = self.make_dir("above-" + name)
                self.answer(above, "755 %d" % self.stranger)
                r = self.run_script(name, above / "stage", first=("sh", "-c", plant, str(above)))
                self.assertEqual(r.stderr, refusal(above))
                self.assertEqual([p.read_text(encoding="utf-8") for p in above.iterdir()], ["keep"])

    def test_an_open_folder_above_stops_each_script_before_the_parent_is_made(self):
        for name in SCRIPT_NAMES:
            with self.subTest(script=name):
                above = self.make_dir("open-" + name, mode=0o777)
                r = self.run_script(name, above / "run" / "stage")
                self.assertEqual(r.returncode, 1, r.stderr)
                self.assertIn("STAGING_PARENT", r.stderr)
                self.assertEqual(self.git_calls(), "")
                self.assertEqual(list(above.iterdir()), [])

    def test_a_folder_of_root_above_lets_each_script_reach_the_pull(self):
        for name in SCRIPT_NAMES:
            with self.subTest(script=name):
                self.log.write_text("", encoding="utf-8")
                above = self.make_dir("fine-" + name)
                self.answer(above, "755 0")
                r = self.run_script(name, above / "run" / "stage")
                self.assertIn("ls-remote", self.git_calls(), r.stderr)
                self.assertTrue((above / "run").is_dir())

    def test_a_relative_staging_is_a_usage_error_in_each_script(self):
        os.symlink(str(self.make_dir("target", mode=0o700)), str(self.tmp / "link"))
        for name in SCRIPT_NAMES:
            for staging in ("stage", "./stage", "../stage", "link/sub/stage", "-x", ""):
                with self.subTest(script=name, staging=staging):
                    r = self.run_script(name, staging)
                    self.assertEqual(r.returncode, 2, r.stderr)
                    self.assertEqual(r.stdout, "")
                    self.assertEqual(
                        r.stderr, name + ": --staging must be an absolute path (it starts with /)\n")
                    self.assertEqual(self.git_calls(), "")
        self.assertEqual(list((self.tmp / "target").iterdir()), [])

    def test_a_staging_that_dirname_reads_as_an_option_creates_nothing(self):
        # dirname answers these two with a text and success, not with a folder.
        for name in SCRIPT_NAMES:
            for staging in ("--help", "--version"):
                with self.subTest(script=name, staging=staging):
                    before = sorted(self.tmp.rglob("*"))
                    r = self.run_script(name, staging)
                    self.assertEqual(sorted(self.tmp.rglob("*")), before)
                    self.assertEqual((r.returncode, r.stdout, r.stderr), (
                        2, "", name + ": --staging must be an absolute path (it starts with /)\n"))
                    self.assertEqual(self.git_calls(), "")


if __name__ == "__main__":
    unittest.main()
