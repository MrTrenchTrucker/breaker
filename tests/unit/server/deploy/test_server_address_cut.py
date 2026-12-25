"""A publish step that breaks off: what the server hands out, and what the next run puts right.

The way of test_server_address_publish.py. Stand-ins count every command that changes the
release volume. At the one that is set, the run stops: that command and all after it do nothing, so
the volume stays as a kill or a power cut at this point leaves it. No process is killed for that. A
second way lets one command fail and the others go on. For signals a stand-in sends one signal to
the shells of its own run. Whether the bytes outlive a real power cut is not shown.

Run: python3 -B -m pytest tests/unit/server/deploy/test_server_address_cut.py
"""
import fcntl
import hashlib
import json
import os
import re
import shutil
import unittest
import unittest.mock

import test_signing_chain as chain
from test_publish_own import DRIVER, write
from test_server_address_publish import BIND, FIRST, KEPT, NAME, SECOND, AddressCase
from test_server_address_stamp import address_of

PUBLIC = BIND + "BREAKER_PUBLIC_URL=%s\n" % SECOND
NONE = "BREAKER_APP_RELEASE_BASE=none\n"
NOBODY = "BREAKER_APP_RELEASE_BASE=http://127.0.0.1:1\n"
OLD, NEW, NEXT = ("1.0.0.0", FIRST), ("1.0.0.0", SECOND), ("1.0.0.1", FIRST)
HEALED = "deploy: the app that is served had lost its release folder; it is back as releases/%s\n" % NAME
STOPS = """#!/bin/sh
[ ! -e "@CUT@/stopped" ] || exit 1
"""
NOT_SERVED = ("deploy: no app is served now: the folder of the served app is releases/%s and did not get its name back; "
              "run this again" % KEPT)
COUNTS = """case "$*" in *"$CHAIN_SITE"*)
    printf '%s\\n' "@NAME@ $*" >> "@CUT@/steps"
    if [ "$(wc -l < "@CUT@/steps")" -eq "$(cat "@CUT@/at")" ]; then
        [ -e "@CUT@/once" ] || : > "@CUT@/stopped"
        echo "a set reason" >&2
        exit 1
    fi ;;
esac
"""
RUNS = 'exec "@REAL@" "$@"\n'
# Does the call, then sends the signal to the shell that made it and to the shell of the whole run.
SIGNALS = """#!/bin/sh
case "$*" in @PATTERN@)
    "@REAL@" "$@" || exit 1
    kill -@SIGNAL@ "$MAIN"
    [ "$PPID" = "$MAIN" ] || kill -@SIGNAL@ "$PPID"
    exit 0 ;;
esac
"""
AGAIN_STEPS = [
    "rm -rf -- releases/.tmp-again", "mkdir releases/.tmp-again",
    "mkdir -p releases/.tmp-again/releases", "mkdir releases/.tmp-again/releases/.tmp-" + NAME,
    "cp breaker-1.0.0.0.apk releases/.tmp-again/releases/.tmp-%s/breaker.apk" % NAME,
    "cp latest.json releases/.tmp-again/releases/.tmp-%s/latest.json" % NAME,
    "mv -T releases/.tmp-again/releases/.tmp-%s releases/.tmp-again/releases/%s" % (NAME, NAME),
    "ln -s releases/%s releases/.tmp-again/.current.new" % NAME,
    "mv -T releases/.tmp-again/.current.new releases/.tmp-again/current",
    "sync -- " + " ".join("releases/.tmp-again/releases/%s%s" % (NAME, name)
                          for name in ("", "/breaker.apk", "/breaker.apk.sha256", "/latest.json")),
    "ln -sfn releases/%s .served.aside" % KEPT,
    "mv -T releases/%s releases/%s" % (NAME, KEPT),
    "mv -T releases/.tmp-again/releases/%s releases/%s" % (NAME, NAME),
    "rm -f -- .served.aside", "rm -rf -- releases/.tmp-again"]
BETWEEN = AGAIN_STEPS[12]


class CutTest(AddressCase):

    def setUp(self):
        super().setUp()
        self.cuts = self.c.tmp / "cuts"
        self.cuts.mkdir()
        self.bin = self.c.tmp / "bin"
        self.count = 0
        for name in ("rm", "mkdir", "cp", "mv", "ln", "sync"):
            self.stand_in(name, STOPS + COUNTS + RUNS)
        for name in ("chmod", "python3"):
            self.stand_in(name, STOPS + RUNS)
        self.at(0)
        self.ok()

    def stand_in(self, name, text):
        write(self.bin / name, text.replace("@NAME@", name).replace("@REAL@", shutil.which(name))
              .replace("@CUT@", str(self.cuts)))

    def at(self, number, once=False):
        """The next run stops at its step NUMBER, or only that step fails; 0 is a run as it is."""
        for name in ("steps", "stopped", "once"):
            if (self.cuts / name).exists():
                self.count += 1
                (self.cuts / name).rename(self.cuts / ("%s.%d" % (name, self.count)))
        (self.cuts / "steps").touch()
        (self.cuts / "at").write_text("%d\n" % number, encoding="ascii")
        if once:
            (self.cuts / "once").touch()

    def on(self, site):
        """From here on the server has a copy of the volume SITE."""
        self.count += 1
        self.site = self.c.site = self.c.home / ("site%d" % self.count)
        shutil.copytree(str(site), str(self.site), symlinks=True)

    def steps(self):
        """The commands of the last run, without paths and process numbers."""
        text = (self.cuts / "steps").read_text(encoding="utf-8").replace("%s/" % self.site, "")
        text = re.sub(r"(\.tmp-[0-9.]+-[0-9]+|\.current\.new)\.[0-9]+", r"\1", text)
        return [" ".join(os.path.basename(word) if word.startswith("/") else word for word in line.split(" "))
                for line in text.splitlines()]

    def state(self):
        """What a phone gets: version and address of the whole app, or what is wrong."""
        try:
            doc = json.loads((self.site / "current" / "latest.json").read_text(encoding="utf-8"))
        except FileNotFoundError:
            return "nothing"
        apk = self.site / "releases" / doc["apk_url"].split("/releases/")[1]
        if not apk.exists():
            return "no app"
        if hashlib.sha256(apk.read_bytes()).hexdigest() != doc["sha256"]:
            return "another app"
        return doc["version"], address_of(apk).decode()

    def cut_everywhere(self, base=None):
        """Stops a run from the state of now at each of its steps; gives the step, the volume and the output."""
        start = self.site
        for number in range(1, 40):
            self.on(start)
            self.at(number)
            r = self.run_it()
            if not (self.cuts / "stopped").exists():
                self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
                return
            step, site = self.steps()[-1], self.site
            self.at(0)
            yield step, site, r
        self.fail("a run without an end")

    # -- a run that stops ---------------------------------------------------------

    def test_the_same_version_cut_at_each_step_is_right_after_the_next_run(self):
        self.env(PUBLIC)
        seen = []
        for step, site, r in self.cut_everywhere():
            seen.append((step, self.state()))
            for run, base in (("no release address", NONE), ("no network", NOBODY)):
                with self.subTest(before=step, run=run):
                    self.on(site)
                    self.env(PUBLIC, base)
                    err = self.ok()[1]
                    self.assertIn(self.state(), (OLD, NEW))
                    self.served(SECOND, self.state()[1])
                    self.assertEqual(err.count(HEALED), 1 if seen[-1][1] == "nothing" else 0)
            with self.subTest(before=step, run="the address set back"):
                self.on(site)
                self.env(BIND)
                self.ok()
                self.served(FIRST, FIRST)
            with self.subTest(before=step, run="the same again"):
                self.on(site)
                self.env(PUBLIC)
                self.ok()
                self.served(SECOND, SECOND)
            with self.subTest(before=step, run="the one that stops"):
                self.assertEqual(r.returncode, 0 if seen[-1][1] == NEW else 1, r.stderr)
                self.assertEqual([line for line in r.stderr.splitlines() if "no app is served" in line],
                                 [NOT_SERVED] if seen[-1][1] == "nothing" else [])
            self.env(PUBLIC)
        self.assertEqual(seen, [(step, OLD) for step in AGAIN_STEPS[:12]] + [(BETWEEN, "nothing")]
                         + [(step, NEW) for step in AGAIN_STEPS[13:]])

    def test_a_higher_version_cut_at_each_step_never_takes_the_served_app_away(self):
        self.c.release("1.0.0.1", "101")
        seen = []
        for step, site, _ in self.cut_everywhere():
            seen.append((step.split(" ")[0], self.state()))
            with self.subTest(before=step):
                for base, want in ((NONE, OLD), (None, NEXT)):
                    self.on(site)
                    self.env(BIND, base)
                    self.ok()
                    self.assertEqual(self.state(), want)
        self.assertEqual(seen, [(name, OLD) for name in ("mkdir", "mkdir", "cp", "cp", "mv", "ln", "mv")])

    def test_a_first_app_cut_at_each_step_is_served_after_the_next_run(self):
        self.c.fresh("two")
        self.site = self.c.site
        seen = []
        for step, site, _ in self.cut_everywhere():
            seen.append((step.split(" ")[0], self.state()))
            with self.subTest(before=step):
                for base, want in ((NONE, "nothing"), (None, OLD)):
                    self.on(site)
                    self.env(BIND, base)
                    self.ok()
                    self.assertEqual(self.state(), want)
        self.assertEqual(seen, [(name, "nothing") for name in ("mkdir", "mkdir", "cp", "cp", "mv", "ln", "mv")])

    def test_a_link_to_a_kept_folder_is_put_right_and_a_cut_there_as_well(self):
        self.env(PUBLIC)
        self.ok()
        done = self.site
        for taken, wrong in ((True, ["another app", "another app", "no app", "nothing"]), (False, ["no app", "no app", "nothing"])):
            self.on(done)
            (self.site / "current").rename(self.c.tmp / ("link%d" % self.count))
            os.symlink("releases/" + KEPT, str(self.site / "current"))
            if not taken:
                (self.site / "releases" / NAME).rename(self.c.tmp / "gone")
            self.env(PUBLIC, NONE)
            seen = []
            for step, site, r in self.cut_everywhere():
                seen.append(self.state())
                self.assertIn("phones cannot download it; run this again\n", r.stderr)
                with self.subTest(taken=taken, before=step):
                    self.on(site)
                    self.assertIn(HEALED, self.ok()[1])
                    self.served(SECOND, FIRST)
                    self.assertEqual(self.folders(), [KEPT.replace("100.1", "100.2"), NAME] if taken else [NAME])
            self.assertEqual(seen, wrong)

    def test_a_lost_folder_comes_back_but_not_while_another_run_publishes(self):
        (self.site / "releases" / NAME).rename(self.site / "releases" / KEPT)
        os.symlink("releases/" + KEPT, str(self.site / ".served.aside"))
        self.env(BIND, NONE)
        folder = os.open(str(self.site), os.O_RDONLY)
        try:
            fcntl.flock(folder, fcntl.LOCK_EX)
            self.ok()
            self.assertEqual(self.state(), "nothing")
        finally:
            os.close(folder)
        self.at(1)
        self.assertIn("phones cannot download it; run this again\n", self.run_it().stderr)
        self.assertEqual((self.steps(), self.state()), (["mv -T releases/%s releases/%s" % (KEPT, NAME)], "nothing"))
        self.at(0)
        self.assertEqual(self.ok()[1].count(HEALED), 1)
        self.assertEqual(self.state(), OLD)

    # -- a command that fails, and a signal -------------------------------------------

    def test_a_failure_at_each_step_leaves_the_old_app_served_under_its_name(self):
        start = self.site
        self.env(PUBLIC)
        for number, step in enumerate(AGAIN_STEPS, 1):
            with self.subTest(fails=step):
                self.on(start)
                self.at(number, once=True)
                r = self.run_it()
                self.assertEqual(self.steps()[number - 1], step)
                if number > 13:  # served; only the tidying up is left
                    self.assertEqual((r.returncode, self.state()), (0, NEW), r.stderr)
                    continue
                self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
                self.assertEqual(r.stderr.count("a set reason\n"), 1, r.stderr)
                self.assertEqual(r.stderr.count("deploy: the release could not be served\n"), 1, r.stderr)
                self.served(SECOND, FIRST)
                self.assertEqual(self.folders(), [NAME])
                self.assertEqual(sorted(path.name for path in self.site.iterdir()), ["current", "releases"])

    def test_a_signal_at_the_worst_moment_never_takes_the_app_away(self):
        start = self.site
        for what, name, pattern, version, public, want in (
                ("the copy", "cp", "*/breaker.apk", "1.0.0.0 100", PUBLIC, OLD),
                ("between the renames", "mv", '*/%s" "*/.unfinished-*' % NAME, "1.0.0.0 100", PUBLIC, NEW),
                ("a higher version goes live", "mv", '*/.current.new.*" "*/current', "1.0.0.1 101", BIND, NEXT)):
            for signal in ("INT", "HUP", "TERM"):
                with self.subTest(what=what, signal=signal):
                    self.on(start)
                    self.c.release(*version.split(" "))
                    self.env(public)
                    self.stand_in(name, SIGNALS.replace("@PATTERN@", pattern).replace("@SIGNAL@", signal) + RUNS)
                    self.run_it("export MAIN=$$\n")
                    self.stand_in(name, STOPS + COUNTS + RUNS)
                    self.assertEqual(self.state(), want)

    def test_a_signal_while_an_app_given_by_hand_goes_live_does_not_take_it_away(self):
        shutil.copy(str(self.site / "current" / "breaker.apk"), str(self.c.tmp / "hand.apk"))
        doc = json.loads((self.site / "current" / "latest.json").read_text(encoding="utf-8"))
        (self.c.tmp / "hand.sig").write_text(doc["signature"] + "\n", encoding="utf-8")
        given = "export MAIN=$$\n" + DRIVER.replace(
            'deploy_publish_own "$@"', 'deploy_publish_release "%s/hand.apk" "%s/hand.sig" 1.0.0.0 100 10.8.0.5 8080' % ((self.c.tmp,) * 2))
        for signal in ("INT", "HUP", "TERM"):
            with self.subTest(signal=signal):
                self.c.fresh(signal)
                self.site = self.c.site
                self.stand_in("mv", SIGNALS.replace("@PATTERN@", '*/.current.new.*" "*/current').replace("@SIGNAL@", signal) + RUNS)
                with unittest.mock.patch.object(chain, "DRIVER", given):
                    self.c.publish()
                self.assertEqual(self.state(), OLD)


if __name__ == "__main__":
    unittest.main()
