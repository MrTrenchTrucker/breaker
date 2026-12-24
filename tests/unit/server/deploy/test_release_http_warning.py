"""One warning line when a server fetches the app release over plain http.

fetch-release-apk.sh takes the release from an http or an https address. Over http it says
on stderr that the APK could be swapped on the way, once the APK is in place, and goes on.
The question before the fetch (--probe) and a refusal say nothing of it, so a run of install
or update shows the line once. A small http server on 127.0.0.1, inside the test, holds the
release files, and a stub stands in for docker. The https case has a stand-in for the
download helper that asks the same local server. The two texts of the owner hold the
sentence, and say that it is not about the phones.

Run: python3 -m pytest tests/unit/server/deploy/test_release_http_warning.py
"""
import os
import re
import subprocess
import unittest
import unittest.mock
from pathlib import Path

import test_fetch_release_apk as fetched
import test_signing_chain as chain

ROOT = Path(__file__).resolve().parents[4]
ENV_EXAMPLE = ROOT / "server" / "modules" / "deploy" / ".env.example"
SIDELOAD = ROOT / "docs" / "06-sideload-and-install.md"

SENTENCE = ("The app release is fetched over plain http; anyone on the network path could swap it "
            "before this server signs it. Use an https address to prevent that.")
PHONES = ("This is about the server's own fetch of the release and not about the way the phones "
          "download the app, which can be http.")

HTTPS_BASE = "https://release.example/rel"
# Runs the real helper with the address of the local server in place of the https one, and
# notes the address it is given.
STAND_IN = """import os, sys
with open(%(asked)r, "a") as fh:
    fh.write(" ".join(sys.argv[1:]) + "\\n")
args = [text.replace(%(https)r, %(http)r) for text in sys.argv[1:]]
os.execv(sys.executable, [sys.executable, "-I", %(helper)r] + args)
"""
# Something else takes the final name while the signer image runs.
TAKES_THE_NAME = """#!/bin/sh
"%s" "$@" || exit $?
: > "%s"
"""


class FetchTest(fetched.FetchCase):

    def test_over_http_the_apk_is_there_and_the_line_is_said_once(self):
        res = self.run_script()
        self.assertEqual((res.returncode, res.stdout), (0, self.target() + "\n"))
        self.assertTrue(os.path.isfile(self.target()))
        self.assertEqual(res.stderr, SENTENCE + "\n")

    def test_over_https_nothing_is_said(self):
        folder = os.path.join(self.root, "scripts")
        os.mkdir(folder)
        script = os.path.join(folder, "fetch-release-apk.sh")
        os.symlink(fetched.SCRIPT, script)
        asked = os.path.join(self.root, "asked")
        with open(os.path.join(folder, "fetch-release-apk.py"), "w") as fh:
            fh.write(STAND_IN % {"asked": asked, "https": HTTPS_BASE, "http": self.base, "helper": fetched.HELPER})
        with unittest.mock.patch.object(fetched, "SCRIPT", script):
            res = self.run_script(release_base=HTTPS_BASE)
        self.assertEqual((res.returncode, res.stdout, res.stderr), (0, self.target() + "\n", ""))
        self.assertTrue(os.path.isfile(self.target()))
        with open(asked) as fh:
            self.assertIn("fetch --url %s/%s " % (HTTPS_BASE, fetched.TAG), fh.read())

    def test_a_refusal_over_http_has_its_own_line_only(self):
        good = self.sums(self.apk)
        missing = "the release or one of its two files is not there"
        for what, apk, sums, mode, reason, code in (
                ("missing", None, good, "", missing, 4),
                ("checksum", self.apk + b"x", good, "", "the checksum does not match", 1),
                ("alignment", self.apk, good, "align-fails", "the alignment failed", 1),
                ("alignment check", self.apk, good, "check-fails", "the alignment check failed", 1)):
            with self.subTest(what=what):
                self.publish(apk or self.apk, sums)
                if apk is None:
                    del self.server.answers[self.url(fetched.NAME)]
                self.refused(self.run_script(mode), reason, code)

    def test_a_refusal_of_the_final_name_has_its_own_line_only(self):
        stub = os.path.join(self.root, "takes-the-name")
        with open(stub, "w") as fh:
            fh.write(TAKES_THE_NAME % (self.stub, self.target()))
        os.chmod(stub, 0o755)
        res = self.run_script(docker_bin=stub)
        self.assertEqual((res.returncode, res.stdout, res.stderr),
                         (1, "", "fetch-release-apk.sh: refused: the output file exists\n"))


class ProbeTest(fetched.FetchCase):

    def test_the_question_over_http_prints_nothing(self):
        res = subprocess.run(
            ["sh", fetched.SCRIPT, "--tag", fetched.TAG, "--release-base", self.base, "--probe"],
            env={"PATH": "/usr/bin:/bin"}, capture_output=True, text=True, timeout=60)
        self.assertEqual((res.returncode, res.stdout, res.stderr), (0, "", ""))
        self.assertEqual(len(self.server.asked), 2)


class PublishTest(unittest.TestCase):
    """The publish step of install and update, with the real fetch-release-apk.sh over http."""

    def setUp(self):
        self.chain = chain.SigningChainTest("ok")
        self.addCleanup(self.chain.doCleanups)
        self.chain.setUp()

    def test_a_run_that_publishes_says_the_line_once(self):
        r = self.chain.ok(self.chain.publish())
        self.assertIn("deploy: app 1.0.0.0 (100) is published\n", r.stdout)
        self.chain.served("1.0.0.0", "100")
        self.assertEqual(r.stderr.splitlines().count(SENTENCE), 1, r.stderr)
        self.assertEqual((r.stdout + r.stderr).count("plain http"), 1, r.stdout + r.stderr)

    def test_a_release_that_is_not_there_brings_no_line(self):
        folder = self.chain.tmp / "www" / "app-v1.0.0.0"
        folder.rename(folder.with_name("aside"))
        r = self.chain.ok(self.chain.publish())
        self.assertIn("is not at the release address", r.stdout + r.stderr)
        self.assertNotIn("plain http", r.stdout + r.stderr)


def flat(path):
    """The text with single spaces, and without the comment signs of an env file."""
    text = path.read_text(encoding="utf-8")
    if path == ENV_EXAMPLE:
        text = re.sub(r"(?m)^# ?", "", text)
    return re.sub(r"\s+", " ", text)


def problem(text, wanted):
    found = text.count(wanted)
    return None if found == 1 else "the text must be there once (found %d): %s" % (found, wanted)


class TextsTest(unittest.TestCase):

    def test_both_texts_hold_the_sentence_and_the_half_about_the_phones(self):
        for path in (ENV_EXAMPLE, SIDELOAD):
            for wanted in (SENTENCE, PHONES):
                with self.subTest(file=path.name, text=wanted):
                    self.assertIsNone(problem(flat(path), wanted))

    def test_a_changed_or_removed_text_is_rejected(self):
        for path in (ENV_EXAMPLE, SIDELOAD):
            for wanted, part, wrong in ((SENTENCE, "could swap", "cannot swap"),
                                        (PHONES, "and not about", "and about")):
                text = flat(path)
                for sample in (text.replace(wanted, wanted.replace(part, wrong, 1), 1),
                               text.replace(wanted, "", 1)):
                    with self.subTest(file=path.name, text=wanted):
                        self.assertNotEqual(sample, text, "the sample edit did not apply")
                        self.assertIsNotNone(problem(sample, wanted))


if __name__ == "__main__":
    unittest.main()
