"""The work folder of deploy_publish_own: gone after a success, kept after a failure.

It holds up to two copies of the app, so a folder per run would fill the disk; after a
failure it is what the owner looks into. Through the fixture of test_publish_own.py.
The one removal is the product's own, below the temporary folder of a test.

Run: python3 -m pytest tests/unit/server/deploy/test_publish_work_folder.py
"""
import os
import shutil
import subprocess
import unittest

import test_publish_own as own

KEPT = "deploy: the work of this run is kept in %s; it holds copies of the app and no key\n"
FAILING = "#!/bin/sh\nexit 1\n"


class PublishWorkFolderTest(unittest.TestCase):

    def setUp(self):
        self.p = own.PublishOwnTest("publish")
        self.addCleanup(self.p.doCleanups)
        self.p.setUp()
        self.hold = self.p.stage.parent
        self.keys = self.p.key_host.parent / "release-keys"

    def beside(self):
        return sorted(path for path in self.hold.iterdir() if path != self.p.stage)

    def script(self, name, text):
        """TEXT in the place of the script NAME; the fixture's entry can be a link."""
        own.write(self.p.run_dir / "new.sh", text)
        os.replace(str(self.p.run_dir / "new.sh"), str(self.p.run_dir / name))

    def fetch_ends(self, code):
        """The question before the first step is answered with yes, the download ends with CODE."""
        probe = 'case " $* " in *" --probe "*) exit 0 ;; esac\n'
        self.assertEqual(own.STUB_FETCH.count(probe), 1)
        self.script("fetch-release-apk.sh", own.STUB_FETCH.replace(probe, probe + "exit %d\n" % code))

    # -- after a success --------------------------------------------------------

    def test_nothing_is_left_after_a_success(self):
        for name, code in (("1.0.0.0", "100"), ("1.0.0.1", "101")):
            with self.subTest(name=name):
                self.p.set_version(name, code)
                r = self.p.publish()
                self.p.ok(r)
                self.assertEqual(self.p.said(r), ["deploy: app %s (%s) is published" % (name, code)])
                self.assertEqual(self.p.own.manifest()["version_code"], int(code))
                self.assertEqual(self.beside(), [])
                self.assertEqual(list(self.p.scratch.iterdir()), [])
                self.assertNotIn("breaker-publish", r.stdout + r.stderr)

    def test_a_release_that_is_gone_at_the_download_leaves_nothing(self):
        self.fetch_ends(4)
        r = self.p.publish()
        self.p.ok(r)
        self.assertIn("deploy: no app is published: the app release app-v1.0.0.0", r.stderr)
        self.assertEqual(self.p.own.calls()[-1], "fetch-release-apk")
        self.assertEqual(self.beside(), [])
        self.assertNotIn("breaker-publish", r.stdout + r.stderr)

    def test_everything_beside_the_folder_stays(self):
        earlier = self.hold / "breaker-publish.Ab12Cd"
        (earlier / "signed").mkdir(parents=True)
        (earlier / "signed" / "app.apk").write_text("earlier", encoding="utf-8")
        (self.hold / "breaker-publish.").mkdir()
        (self.hold / "breaker-publish.note12").write_text("a file", encoding="utf-8")
        (self.hold / "other").write_text("a file", encoding="utf-8")
        before = own.snapshot(self.hold)
        self.p.ok(self.p.publish())
        self.assertEqual(self.p.own.manifest()["version_code"], 100)
        self.assertEqual(own.snapshot(self.hold), before)

    # -- a removal that does not work --------------------------------------------

    def test_a_removal_that_fails_is_a_note_and_no_failure(self):
        asked = self.p.tmp / "asked"
        own.write(self.p.bin / "rm", '#!/bin/sh\ncase "$*" in\n    "-rf -- "*/breaker-publish.??????)\n'
                  '        printf \'%%s\\n\' "$@" > "%s"; echo "rm: a set reason" >&2; exit 1 ;;\nesac\nexec %s "$@"\n'
                  % (asked, shutil.which("rm")))
        r = self.p.publish()
        self.p.ok(r)
        self.assertEqual(self.p.said(r), ["deploy: app 1.0.0.0 (100) is published"])
        left = self.beside()
        self.assertEqual(len(left), 1, left)
        self.assertEqual(asked.read_text(encoding="utf-8").splitlines(), ["-rf", "--", str(left[0])])
        said = [line for line in r.stderr.splitlines() if "keep a copy of the folder" not in line]
        self.assertEqual(said, ["deploy: the work folder of this run could not be removed: %s; it holds copies of the "
                                "app and no key, and may be deleted" % left[0]])

    def test_a_link_in_the_place_of_the_folder_is_not_followed(self):
        other = self.p.tmp / "other-place"
        other.mkdir()
        (other / "file").write_text("stays", encoding="utf-8")
        real = own.SCRIPTS / "serve-release.sh"
        self.script("serve-release.sh", '#!/bin/sh\nsh "%s" "$@" || exit 1\nfor a in "$@"; do last=$a; done\n'
                    'work=${last%%/*}\nmv "$work" "$work.moved" && ln -s "%s" "$work"\n' % (real, other))
        r = self.p.publish()
        self.p.ok(r)
        self.assertEqual((other / "file").read_text(encoding="utf-8"), "stays")
        self.assertEqual(r.stderr.count("deploy: the work folder of this run could not be removed: "), 1, r.stderr)
        self.assertEqual(len(self.beside()), 2)

    def remove_alone(self, folder, closed=False):
        """deploy_publish_work_remove for FOLDER, with an rm that records and removes nothing."""
        bin_dir = self.p.tmp / "stand-in"
        asked = self.p.tmp / "asked-alone"
        if not bin_dir.exists():
            bin_dir.mkdir()
            own.write(bin_dir / "rm", '#!/bin/sh\nprintf \'%%s\\n\' "$*" >> "%s"\nexit 1\n' % asked)
        asked.write_text("", encoding="utf-8")
        r = subprocess.run(
            ["sh", "-uc", 'SCRIPT_DIR=$1; . "$1/deploy-common.sh"; _dpo_work=$2; deploy_publish_work_remove'
             + (" 2>&-" if closed else ""), "sh", str(own.SCRIPTS), folder],
            capture_output=True, text=True, timeout=30,
            env=dict(os.environ, PATH=str(bin_dir) + os.pathsep + os.environ["PATH"]))
        return r, asked.read_text(encoding="utf-8")

    def test_the_removal_takes_no_other_name(self):
        folder = self.hold / "breaker-publish.Ab12Cd"
        folder.mkdir()
        for name in ("", "/", ".", str(self.hold), str(folder) + "/", str(folder) + "/..", str(self.hold) + "/stage"):
            with self.subTest(name=name):
                r, asked = self.remove_alone(name)
                self.assertEqual((r.returncode, asked), (0, ""), r.stderr)
                self.assertIn("deploy: the work folder of this run could not be removed: %s; " % name, r.stderr)
        # the stand-in is the rm that is asked: the right name reaches it
        self.assertEqual(self.remove_alone(str(folder))[1], "-rf -- %s\n" % folder)

    def test_a_note_that_cannot_be_written_is_no_failure(self):
        folder = self.hold / "breaker-publish.Ab12Cd"
        folder.mkdir()
        r, asked = self.remove_alone(str(folder), closed=True)
        self.assertEqual(asked, "-rf -- %s\n" % folder)
        self.assertEqual((r.returncode, r.stderr), (0, ""))

    # -- after a failure ----------------------------------------------------------

    def kept(self, sentence, names, **extra):
        r = self.p.publish(**extra)
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("deploy: %s\n" % sentence, r.stderr)
        made = self.beside()
        self.assertEqual(len(made), 1, made)
        self.assertRegex(made[0].name, r"^breaker-publish\.[A-Za-z0-9]{6}$")
        self.assertEqual(made[0].stat().st_mode & 0o777, 0o700)
        self.assertEqual(r.stderr.count(KEPT % made[0]), 1, r.stderr)
        self.assertEqual(r.stderr.count("the work of this run is kept in"), 1)
        files = [path for path in made[0].rglob("*") if path.is_file()]
        self.assertEqual({path.name for path in files}, set(names))
        secrets = [(self.keys / name).read_bytes() for name in ("manifest.key", "keystore.p12", "keystore.pass")]
        for path in files:
            data = path.read_bytes()
            self.assertEqual([secret in data for secret in secrets], [False] * 3, path.name)
        return made[0]

    def test_kept_after_a_failed_download(self):
        self.fetch_ends(1)
        self.kept("the app release could not be fetched and checked", [])

    def test_kept_after_a_failed_signature(self):
        self.kept("the app could not be signed", ["breaker-1.0.0.0-unsigned.apk"], OWN_SIGN_RC="1")

    def test_kept_when_the_app_is_too_large(self):
        own.write(self.p.bin / "wc", '#!/bin/sh\n[ "$1" = -c ] && { echo 268435457; exit 0; }\nexec %s "$@"\n'
                  % shutil.which("wc"))
        self.kept("the signed app is larger than a phone downloads (268435456 bytes)",
                  ["breaker-1.0.0.0-unsigned.apk", "breaker-1.0.0.0.apk"])

    def test_kept_after_a_failed_manifest(self):
        self.script("write-manifest.sh", FAILING)
        self.kept("the update manifest could not be written",
                  ["breaker-1.0.0.0-unsigned.apk", "breaker-1.0.0.0.apk", "notes.txt"])

    def test_kept_when_the_release_cannot_be_served(self):
        self.script("serve-release.sh", FAILING)
        self.kept("the release could not be served",
                  ["breaker-1.0.0.0-unsigned.apk", "breaker-1.0.0.0.apk", "notes.txt", "latest.json"])

    def test_kept_when_the_signers_cannot_be_compared(self):
        self.p.ok(self.p.publish())
        for path in self.beside():
            path.rename(self.p.tmp / path.name)
        self.p.set_version("1.0.0.1", "101")
        self.kept("the signer of the app that is served and of the new one could not be compared",
                  ["breaker-1.0.0.1-unsigned.apk", "breaker-1.0.0.1.apk"], OWN_CERT_RC="1")

    def test_the_next_run_leaves_the_folder_of_a_failed_one(self):
        first = self.kept("the app could not be signed", ["breaker-1.0.0.0-unsigned.apk"], OWN_SIGN_RC="1")
        before = own.snapshot(first)
        self.p.ok(self.p.publish())
        self.assertEqual(self.beside(), [first])
        self.assertEqual(own.snapshot(first), before)

    def test_a_failure_before_the_folder_names_none(self):
        r = self.p.publish(OWN_KEYS_RC="1")
        self.assertEqual(r.returncode, 1)
        self.assertEqual(self.beside(), [])
        self.assertNotIn("the work of this run", r.stderr)


if __name__ == "__main__":
    unittest.main()
