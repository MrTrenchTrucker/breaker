"""install.sh over existing data makes no release keys unless it is told to.

A server restored from a backup has its database but not its release keys: they are in
the owner's own copy. New keys would shut out every phone that has the app, so
install.sh stops before the signer image and the keys. update.sh has no such stop, so no
end of install.sh over such data may send the owner there. The real install.sh and
update.sh run through the fixtures of test_publish_own.py; server-keys.sh,
fetch-release-apk.sh and docker are its stubs.

Run: python3 -m pytest tests/unit/server/deploy/test_install_over_data_keys.py
"""
import fcntl
import os
import subprocess
import unittest

import test_publish_own as own

DATA = {"STUB_HAS_DATA_RC": "0"}
NO_DATA = {"STUB_HAS_DATA_RC": "3"}
STOP = ("deploy: this server has data, but no release keys at %s; when an app of this server is on a phone, "
        "put your backup copy of the folder back. New keys make every such phone install the app again; to make "
        "them, or when no phone has the app yet, run this again with --new-app-keys\n")
FAILED = "deploy: the app release could not be published\n"
END = FAILED + ("install: the server is running; no app is published until the release keys are back, or install.sh "
                "runs again with --new-app-keys\n")
MISSING = ("deploy: this server has data, but no release keys at %s; when an app of this server is on a phone, put your "
           "backup copy of the folder back before update.sh runs, because update.sh makes new keys when it publishes an "
           "app\n")
OTHER_END = FAILED + ("install: the server is running, and an app that is served stays; run update.sh again to publish "
                      "the app\n")


class Base(unittest.TestCase):
    wiring = None

    def setUp(self):
        self.w = self.wiring("go")
        self.addCleanup(self.w.doCleanups)
        self.w.setUp()
        self.own = self.w.own
        self.keys = self.w.base.key_file.parent / "release-keys"

    def go(self, remote=own.GITHUB, args=(), **extra):
        self.own.log.write_text("", encoding="utf-8")
        return self.w.go(remote, args=args, **extra)

    def link_without_its_folder(self):
        """The link `current` is there, its release folder is not; returns what the run says."""
        os.symlink("releases/1.0.0.0-100", str(self.own.site / "current"))
        return ("the manifest that is served cannot be read: %s/current/latest.json; make the link %s/current name a "
                "whole folder below %s/releases, or, when there is none, move the link aside, and run this again"
                % ((self.own.site,) * 3))

    def ok(self, r):
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertNotIn("this server has data", r.stderr)
        self.assertIn("%s: ok" % self.w.word, r.stdout)

    def published(self, r, code=100):
        self.ok(r)
        self.assertTrue(self.keys.is_dir())
        self.assertEqual(self.own.manifest()["version_code"], code)

    def signer_builds(self):
        text = self.own.log.read_text(encoding="utf-8") + self.w.base.log_text()
        return [line for line in text.splitlines() if line.startswith("docker build ") and "apk-signer" in line]


class InstallOverDataTest(Base):
    wiring = own.InstallWiringTest

    def failed(self, r, sentence, end):
        """A failure with SENTENCE as the reason; END holds the last lines."""
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertTrue(r.stderr.endswith("deploy: " + sentence + "\n" + end), r.stderr)
        self.assertNotIn("this server has data", r.stderr)
        self.assertEqual("update.sh" in r.stderr, end == OTHER_END)

    def stopped(self, r):
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertEqual(r.stderr.count(STOP % self.keys), 1, r.stderr)
        self.assertTrue(r.stderr.endswith(STOP % self.keys + END), r.stderr)
        # update.sh would make the keys that the stop prevents
        self.assertNotIn("update.sh", r.stderr)
        self.assertEqual(self.own.calls(), ["volume", "fetch-release-apk"])
        self.assertEqual(self.signer_builds(), [])
        self.assertFalse(os.path.lexists(str(self.keys)))
        self.assertEqual(own.snapshot(self.own.site), {})

    def test_data_without_keys_stops_before_the_image_and_the_keys(self):
        r = self.go(OWN_IMAGE_RC="1", **DATA)
        self.stopped(r)
        # The stack runs, and the run goes on to its own last lines (END, in stopped()).
        self.assertIn(" up -d ", self.w.base.log_text())
        self.assertNotIn(" stop", self.w.base.log_text())
        self.assertNotIn("install: ok", r.stdout)

    def test_a_run_without_a_backup_stops_as_well(self):
        self.stopped(self.go(args=["--no-backup"], **DATA))

    def test_a_second_run_stops_again(self):
        self.stopped(self.go(**DATA))
        self.stopped(self.go(**DATA))

    def test_the_option_makes_the_keys_and_serves_the_app(self):
        self.stopped(self.go(**DATA))
        r = self.go(args=["--new-app-keys"], **DATA)
        self.published(r)
        self.assertNotIn("changed nothing", r.stderr)

    def test_a_key_folder_that_is_there_is_used(self):
        made = subprocess.run(["sh", str(self.w.base.run_dir / "server-keys.sh"), "--dir", str(self.keys)],
                              env=dict(os.environ, **self.own.env), capture_output=True, text=True, timeout=30)
        self.assertEqual(made.stdout, "made\n", made.stderr)
        before = own.snapshot(self.keys)
        self.published(self.go(**DATA))
        self.assertEqual(own.snapshot(self.keys), before)

    def test_a_name_that_is_taken_is_left_to_the_key_script(self):
        os.symlink("nowhere", str(self.keys))
        self.failed(self.go(OWN_KEYS_RC="1", **DATA), "the release keys of this server could not be used", OTHER_END)

    def test_a_first_install_makes_the_keys(self):
        r = self.go(**NO_DATA)
        self.published(r)
        self.assertNotIn("backup copy of the folder", r.stderr)

    def test_the_question_about_data_is_asked_before_the_swap(self):
        # The swap makes the database of a first install, so an answer after it is always yes.
        asked = self.w.base.bin / "python3-asked"
        os.rename(str(self.w.base.bin / "python3"), str(asked))
        own.write(self.w.base.bin / "python3", '#!/bin/sh\ncase " $* " in *" --has-data "*)\n'
                  '    if grep -q " up -d " "$STUB_LOG"; then exit 0; else exit 3; fi ;;\nesac\n'
                  'exec "%s" "$@"\n' % asked)
        self.published(self.go())
        self.assertIn(" up -d ", self.w.base.log_text())

    def test_a_first_install_without_any_volume_makes_the_keys(self):
        self.w.base.write_mounts(pairs=())
        self.published(self.go(**DATA))

    def test_a_run_that_publishes_no_app_is_no_failure(self):
        env_file = self.w.base.env_file
        plain = env_file.read_text(encoding="utf-8")
        for name, line, remote, extra, told in (
                ("none", "BREAKER_APP_RELEASE_BASE=none\n", own.GITHUB, {}, False),
                ("no address", "", "/srv/git/breaker.git", {}, True),
                ("no release", "", own.GITHUB, {"OWN_FETCH_RC": "4"}, True)):
            for data in (DATA, NO_DATA):
                with self.subTest(name=name, data=data):
                    env_file.write_text(plain + line, encoding="utf-8")
                    r = self.go(remote, **dict(extra, **data))
                    self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
                    self.assertIn("install: ok", r.stdout)
                    said = [text for text in r.stderr.splitlines(True) if text.startswith("deploy: ")]
                    self.assertTrue(said[0].startswith("deploy: no app is published: "), said)
                    # with none update.sh makes no keys, so there is nothing to put back first
                    self.assertEqual(said[1:], [MISSING % self.keys] if told and data is DATA else [])
                    self.assertFalse(os.path.lexists(str(self.keys)))

    def test_with_the_option_a_run_without_a_release_tells_nothing_more(self):
        r = self.go(args=["--new-app-keys"], OWN_FETCH_RC="4", **DATA)
        self.ok(r)
        self.assertIn("deploy: --new-app-keys changed nothing: ", r.stderr)

    def test_with_the_key_folder_a_run_without_a_release_tells_nothing_more(self):
        self.keys.mkdir(mode=0o700)
        self.ok(self.go(OWN_FETCH_RC="4", **DATA))

    def test_no_failure_over_data_without_keys_sends_the_owner_to_the_update(self):
        fetch = "the app release could not be fetched and checked"
        for name, sentence, extra in (("release", fetch, {"OWN_FETCH_RC": "1"}),
                                      ("volume", "the release volume could not be read", {"OWN_SITE": ""})):
            with self.subTest(name=name):
                self.failed(self.go(**dict(extra, **DATA)), sentence, END)
                self.assertFalse(os.path.lexists(str(self.keys)))
        self.w.gradle.write_text("no version\n", encoding="utf-8")
        self.failed(self.go(**DATA), "the app version cannot be read from the checkout", END)

    def test_a_link_without_its_release_folder_does_not_send_the_owner_to_the_update(self):
        said = self.link_without_its_folder()
        self.failed(self.go(**DATA), said, END)
        self.assertFalse(os.path.lexists(str(self.keys)))
        # with the key folder there an update makes no new keys, so the advice stays
        self.keys.mkdir(mode=0o700)
        self.failed(self.go(**DATA), said, OTHER_END)

    def test_a_lock_that_is_held_does_not_send_the_owner_to_the_update(self):
        folder = os.open(str(self.own.site), os.O_RDONLY)
        self.addCleanup(os.close, folder)
        fcntl.flock(folder, fcntl.LOCK_EX | fcntl.LOCK_NB)
        said = "another run is publishing the app; run this again when it has ended"
        self.failed(self.go(**DATA), said, END)
        self.failed(self.go(**NO_DATA), said, OTHER_END)

    def test_a_failure_of_another_kind_keeps_the_advice_to_update(self):
        fetch = "the app release could not be fetched and checked"
        self.failed(self.go(OWN_FETCH_RC="1", **NO_DATA), fetch, OTHER_END)
        self.failed(self.go(args=["--new-app-keys"], OWN_FETCH_RC="1", **DATA), fetch, OTHER_END)
        self.keys.mkdir(mode=0o700)
        self.failed(self.go(OWN_FETCH_RC="1", **DATA), fetch, OTHER_END)

    def test_a_served_app_keeps_its_own_rules(self):
        self.published(self.go(**NO_DATA))
        self.keys.rename(self.keys.with_name("lost"))
        r = self.go(**DATA)
        self.ok(r)
        self.assertIn("is the release that is served; nothing to publish", r.stdout)
        self.w.next_version()
        r = self.go(**DATA)
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("deploy: an app is served, but this server has no release keys at ", r.stderr)
        self.assertTrue(r.stderr.endswith(OTHER_END), r.stderr)
        self.assertNotIn("this server has data", r.stderr)

    def test_a_word_in_the_environment_changes_nothing(self):
        self.stopped(self.go(APP_KEYS_NEED_OPTION="0", **DATA))
        self.stopped(self.go(NEW_APP_KEYS="1", **DATA))
        self.published(self.go(APP_KEYS_NEED_OPTION="1", **NO_DATA))


class UpdateOverDataTest(Base):
    wiring = own.UpdateWiringTest

    def test_an_update_over_data_without_keys_makes_them(self):
        self.assertTrue(self.w.base.sync_db.is_file())
        for number, extra in enumerate(({}, {"APP_KEYS_NEED_OPTION": "1"})):
            with self.subTest(extra=extra):
                if number:
                    self.keys.rename(self.keys.with_name("aside"))
                    (self.own.site / "current").rename(self.own.site / "aside")
                    self.w.next_version()
                self.assertFalse(self.keys.exists())
                r = self.go(OWN_FETCH_RC="4", **extra)
                self.ok(r)
                self.assertNotIn("release keys", r.stderr)
                self.published(self.go(**extra), 100 + number)

    def test_an_update_names_itself_after_a_link_without_its_release_folder(self):
        said = self.link_without_its_folder()
        r = self.go()
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertTrue(r.stderr.endswith("deploy: " + said + "\n" + OTHER_END.replace("install: ", "update: ")), r.stderr)
        self.assertFalse(os.path.lexists(str(self.keys)))


del Base

if __name__ == "__main__":
    unittest.main()
