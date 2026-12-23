"""deploy_app_release_base: an address of the owner reaches no argument list.

An argument list can be read by every local user, and the environment of a
process by the same user, so a value that can hold a password goes to a
command on its stdin. Every command the function can start is a stand-in here
that records its arguments and its environment and then runs the real one.
Nothing leaves the host.

Run: python3 -m pytest tests/unit/server/deploy/test_release_base_arguments.py
"""
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[4]
COMMON = Path(os.environ.get("DEPLOY_COMMON_SRC") or
              REPO_ROOT / "server" / "modules" / "deploy" / "scripts" / "deploy-common.sh")

DOWNLOADS = "https://github.com/owner/repo/releases/download"
# Assembled, so that no line of this file looks like a sign-in address.
PLANTED = "planted-value"
SIGN_IN = "https://user:" + PLANTED + "@"

COMMANDS = ("python3", "sed", "tail", "awk", "grep", "cut", "tr", "cat", "head", "env")
RECORDER = """#!/bin/sh
{ printf 'call %s\\n' "$0"; printf '%s\\n' "$@"; "$REAL_ENV"; } >> "$RECORD"
exec "@REAL@" "$@"
"""
DRIVER = """set -eu
SCRIPT_DIR=${1%/*}; ENV_FILE=$2
. "$1"
if deploy_app_release_base "$3"; then echo "rc 0"; else echo "rc $?"; fi
"""


class ReleaseBaseArgumentsTest(unittest.TestCase):

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="release-base-test-"))
        self.addCleanup(shutil.rmtree, str(self.tmp), True)
        self.record = self.tmp / "record"
        self.env_file = self.tmp / "stack.env"
        self.bin = self.tmp / "bin"
        self.bin.mkdir()
        for name in COMMANDS:
            real = shutil.which(name)
            if real:
                stub = self.bin / name
                stub.write_text(RECORDER.replace("@REAL@", real), encoding="utf-8")
                os.chmod(str(stub), 0o755)

    def base(self, line, remote):
        """(stdout lines, stderr, record) of one call; LINE is the env file value or None."""
        text = "BREAKER_TRAINING=off\n"
        if line is not None:
            text += "BREAKER_APP_RELEASE_BASE=%s\n" % line
        self.env_file.write_text(text, encoding="utf-8")
        self.record.write_text("", encoding="utf-8")
        env = {"PATH": str(self.bin) + os.pathsep + os.environ["PATH"], "LC_ALL": "C",
               "RECORD": str(self.record), "REAL_ENV": shutil.which("env")}
        r = subprocess.run(["sh", "-c", DRIVER, "driver", str(COMMON), str(self.env_file), remote],
                           capture_output=True, text=True, env=env, timeout=30)
        self.assertEqual(r.returncode, 0, r.stderr)
        return r.stdout.splitlines(), r.stderr, self.record.read_text(encoding="utf-8")

    def assert_unrecorded(self, record):
        self.assertIn("call %s\n" % (self.bin / "python3"), record, "the stand-in did not run")
        self.assertNotIn(PLANTED, record)

    def test_a_remote_with_a_sign_in_part_is_in_no_argument_and_no_environment(self):
        out, err, record = self.base(None, SIGN_IN + "github.com/owner/repo.git")
        self.assertEqual((out, err), ([DOWNLOADS, "rc 0"], ""))
        self.assert_unrecorded(record)

    def test_a_refused_env_line_is_in_no_argument_and_no_environment(self):
        out, err, record = self.base(SIGN_IN + "files.example/app", "https://github.com/owner/repo")
        self.assertEqual((out, err), (["rc 1"], ""))
        self.assert_unrecorded(record)

    def test_an_accepted_env_line_is_in_no_argument_and_no_environment(self):
        out, err, record = self.base("https://files.example/%s/" % PLANTED, "https://github.com/owner/repo")
        self.assertEqual((out, err), (["https://files.example/" + PLANTED, "rc 0"], ""))
        self.assert_unrecorded(record)

    def test_the_two_values_stay_apart(self):
        # The env line is one line, so a line break belongs to the remote and
        # makes it an address of no known form.
        for line, remote, want in (
                (None, "https://github.com/owner/repo", [DOWNLOADS, "rc 0"]),
                (None, "git@github.com:owner/repo.git", [DOWNLOADS, "rc 0"]),
                ("", "https://github.com/owner/repo", [DOWNLOADS, "rc 0"]),
                (None, "/srv/git/repo.git", ["rc 0"]),
                (None, "", ["rc 0"]),
                ("https://files.example/app\r", "", ["rc 1"]),
                ("http://files.example/app", "", ["http://files.example/app", "rc 0"]),
                (None, "https://github.com/owner/repo\nhttps://github.com/other/name", ["rc 0"]),
                (None, "https://github.com/owner/repo\n", ["rc 0"]),
                (None, "\nhttps://github.com/owner/repo", ["rc 0"])):
            with self.subTest(line=line, remote=remote):
                self.assertEqual(self.base(line, remote)[0], want)


if __name__ == "__main__":
    unittest.main()
