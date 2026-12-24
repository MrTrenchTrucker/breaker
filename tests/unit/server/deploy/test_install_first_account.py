"""The line of scripts/install.sh that asks for the first account.

The first account made on a server becomes the admin, so whoever installs a server has
to open its address at once. install.sh says so twice on stdout: as soon as the vpn-bind
check has passed, and as the very last line of every run that leaves the stack up with
that check passed, also when the app could not be published. The real install.sh runs
through the fixtures of test_install.py and, for the publish step, test_publish_own.py.
They are held as objects: a subclass would run their tests again.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p test_install_first_account.py
"""
import json
import os
import re
import shutil
import subprocess
import unittest

import test_install
import test_publish_own as own

FIRST = "install: open %s now and make the first account; it becomes the admin"
SECOND = "install: if this server has no account yet, open %s now and make the first one; it becomes the admin"
PHONES = "install: the phones and the browser must use exactly this address: "
ADDRESS = "http://10.8.0.5:8080"
NO_DATA = {"STUB_HAS_DATA_RC": "3"}
# A name of the code in any spelling.
CODE_NAME = re.compile(r"install[ _-]?code", re.IGNORECASE)
LEFT_OVER = "left-over-text-" * 3


def snapshot(path):
    """What a run could change about PATH: the kind and mode, the mtime and the content."""
    info = os.lstat(str(path))
    if path.is_symlink():
        content = os.readlink(str(path))
    elif path.is_dir():
        content = sorted((entry.name, snapshot(entry)) for entry in path.iterdir())
    else:
        content = path.read_bytes()
    return info.st_mode, info.st_mtime_ns, content


class FirstAccountLineTest(unittest.TestCase):

    def stack(self):
        base = test_install.InstallTest("run_default")
        base.setUp()
        self.addCleanup(base.tearDown)
        return base

    def wiring(self):
        held = own.InstallWiringTest("go")
        self.addCleanup(held.doCleanups)
        held.setUp()
        return held

    def argv(self, base, *more):
        return ["--remote", test_install.REMOTE, "--env-file", str(base.env_file),
                "--staging", str(base.staging)] + list(more)

    def merged(self, base, argv, extra):
        """One more run with stderr and stdout in one pipe, as a terminal shows them."""
        shutil.rmtree(str(base.staging), ignore_errors=True)
        return subprocess.run(["sh", "-eu", str(base.install)] + argv, stdout=subprocess.PIPE,
                              stderr=subprocess.STDOUT, text=True, env=dict(base.env, **extra),
                              cwd=str(base.tmp), timeout=60)

    def told(self, out, line, after=PHONES):
        """LINE stands twice: right after the vpn-bind step and its AFTER line, and last."""
        lines = out.splitlines()
        self.assertEqual([at for at in lines if "becomes the admin" in at], [line, line], out)
        self.assertEqual(lines[-1], line, out)
        early = lines.index(line)
        self.assertLess(early, len(lines) - 1, out)
        if after is None:
            self.assertEqual(lines[early - 1], "install: vpn-bind", out)
        else:
            self.assertEqual(lines[early - 2], "install: vpn-bind", out)
            self.assertTrue(lines[early - 1].startswith(after), out)

    def done(self, r, line, after=PHONES):
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.told(r.stdout, line, after)
        lines = r.stdout.splitlines()
        self.assertEqual(lines[-2], "install: ok", r.stdout)
        self.assertEqual(lines.count("install: ok"), 1, r.stdout)
        self.assertNotIn("becomes the admin", r.stderr)

    # The runs of this file write to a pipe, so a line for a terminal alone fails them all.

    def test_a_first_install_ends_with_the_address_to_open(self):
        base = self.stack()
        r = base.run_default(extra=NO_DATA)
        self.done(r, FIRST % ADDRESS)
        # The start makes the database: asked again after it, every first install would read as one over data.
        asked = [at for at, line in enumerate(base.log_lines()) if " --has-data " in line]
        self.assertEqual(len(asked), 1, base.log_text())
        self.assertLess(asked[0], base.index_of(" up -d "), base.log_text())

    def test_no_volume_at_all_is_a_first_install(self):
        base = self.stack()
        base.write_mounts(pairs=(), names=[])
        self.done(base.run_default(), FIRST % ADDRESS)

    def test_over_a_database_the_line_says_if(self):
        r = self.stack().run_default()
        self.done(r, SECOND % ADDRESS)
        self.assertNotIn(FIRST % ADDRESS, r.stdout)

    def test_the_address_is_the_one_of_the_phones_line(self):
        public = "https://breaker.example:8443"
        for name, bind, kept, args, wanted in (
                ("bind", None, None, (), ADDRESS),
                ("ipv6 bind", "fd00::5", None, (), "http://[fd00::5]:8080"),
                ("env file", None, public, (), public),
                ("option", None, None, ("--public-url", public + "/"), public)):
            with self.subTest(name=name):
                base = self.stack()
                if bind:
                    base.write_env(overrides={"BREAKER_BIND_ADDR": bind})
                    base.write_listeners("[%s]" % bind)
                if kept:
                    with base.env_file.open("a", encoding="utf-8") as handle:
                        handle.write("BREAKER_PUBLIC_URL=%s\n" % kept)
                r = base.run_default(args=self.argv(base, *args), extra=NO_DATA)
                self.done(r, FIRST % wanted)
                self.assertEqual([at[len(PHONES):] for at in r.stdout.splitlines() if at.startswith(PHONES)],
                                 [wanted])

    def test_with_a_given_apk_the_address_is_that_of_the_release(self):
        public = "https://breaker.example"
        for name, bind, kept, args, extra, line, wanted in (
                ("apk alone", None, None, (), NO_DATA, FIRST, ADDRESS),
                ("ipv6 bind", "fd00::5", None, (), NO_DATA, FIRST, "http://[fd00::5]:8080"),
                ("option", None, None, ("--public-url", public), NO_DATA, FIRST, public),
                ("env file", None, public, (), NO_DATA, FIRST, ADDRESS),
                ("over a database", None, None, (), {}, SECOND, ADDRESS)):
            with self.subTest(name=name):
                base = self.stack()
                apk, sig, releases = base._publish_inputs()
                if bind:
                    base.write_env(overrides={"BREAKER_BIND_ADDR": bind})
                    base.write_listeners("[%s]" % bind)
                if kept:
                    with base.env_file.open("a", encoding="utf-8") as handle:
                        handle.write("BREAKER_PUBLIC_URL=%s\n" % kept)
                r = base.run_default(args=self.argv(base, *base._publish_args(apk, sig), *args), extra=extra)
                self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
                served = json.loads((releases / "current" / "latest.json").read_text(encoding="utf-8"))
                origin = served["apk_url"].split("/releases/")[0]
                self.assertEqual(origin, wanted)
                self.done(r, line % origin, after=None)

    def test_after_a_failed_publish_the_line_is_the_last_of_both_streams(self):
        def failed(r, line, after=PHONES):
            self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
            self.assertNotIn("install: ok", r.stdout)
            self.assertIn("deploy: the app release could not be published\n", r.stderr)
            self.assertNotIn("becomes the admin", r.stderr)
            self.told(r.stdout, line, after)

        for name, extra, line in (
                ("own release", {"STUB_HAS_DATA_RC": "3", "OWN_FETCH_RC": "1"}, FIRST % ADDRESS),
                ("stop over data", {"STUB_HAS_DATA_RC": "0"}, SECOND % ADDRESS)):
            with self.subTest(name=name):
                held = self.wiring()
                failed(held.go(own.GITHUB, **extra), line)
                argv = self.argv(held.base)
                argv[1] = own.GITHUB
                r = self.merged(held.base, argv, dict(held.own.env, **extra))
                self.assertEqual(r.returncode, 1, r.stdout)
                self.assertIn("deploy: the app release could not be published\n", r.stdout)
                self.assertEqual(r.stdout.splitlines()[-1], line, r.stdout)
        for name, extra, line in (("given apk", NO_DATA, FIRST % ADDRESS),
                                  ("given apk over a database", {}, SECOND % ADDRESS)):
            with self.subTest(name=name):
                base = self.stack()
                apk, sig, _ = base._publish_inputs()
                argv = self.argv(base, "--apk", str(apk), "--apk-signature", str(sig),
                                 "--version-name", "1.2.3", "--version-code", "5")
                failed(base.run_default(args=argv, extra=extra), line, after=None)
                r = self.merged(base, argv, extra)
                self.assertEqual(r.returncode, 1, r.stdout)
                self.assertIn("deploy: the app release could not be published\n", r.stdout)
                self.assertEqual(r.stdout.splitlines()[-1], line, r.stdout)

    def test_no_line_when_the_stack_is_not_proven(self):
        for name, extra, listener, said in (
                ("swap", {"STUB_DOCKER_UP_RC": "1"}, None, "swap failed"),
                ("health", {"STUB_CURL_RC": "1"}, None, "health check failed"),
                ("web state", {"BREAKER_WEB_STATE_FILE": "/nonexistent/folder/state"}, None,
                 "the web update state file could not be written"),
                ("exposed port", {}, "8.8.8.8", "port exposed: "),
                ("port not listening", {}, "", "vpn-bind failed")):
            with self.subTest(name=name):
                base = self.stack()
                if listener is not None:
                    base.write_listeners(listener)
                if listener == "":
                    base.listeners.write_text("", encoding="utf-8")
                r = base.run_default(extra=dict(NO_DATA, **extra))
                self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
                self.assertIn(said, r.stderr)
                self.assertIn(" up -d ", base.log_text())
                self.assertNotIn("becomes the admin", r.stdout + r.stderr)

    def test_a_code_file_in_the_data_folder_is_left_alone(self):
        def plain(path, mode):
            path.write_text(LEFT_OVER + "\n", encoding="utf-8")
            os.chmod(str(path), mode)

        def link(path):
            plain(path.with_name("elsewhere"), 0o600)
            os.symlink("elsewhere", str(path))

        def folder(path):
            path.mkdir()
            plain(path / "inside", 0o600)

        setting = "BREAKER_SYNC_API_INSTALL_CODE_FILE=/data/" + LEFT_OVER
        for name, make in (("owner only", lambda path: plain(path, 0o600)),
                           ("open to all", lambda path: plain(path, 0o644)),
                           ("link", link), ("folder", folder)):
            with self.subTest(name=name):
                base = self.stack()
                sync = base.tmp / "vol-sync"
                whisper = base.tmp / "vol-whisper"
                sync.mkdir()
                whisper.mkdir()
                base.write_mounts(pairs=(("breaker_breaker_sync_api_data", str(sync)),
                                         ("breaker_breaker_whisper_data", str(whisper))))
                make(sync / "install-code")
                with base.env_file.open("a", encoding="utf-8") as handle:
                    handle.write(setting + "\n")
                before = snapshot(sync)
                r = base.run_default(extra=NO_DATA)
                self.done(r, FIRST % ADDRESS)
                self.assertEqual(snapshot(sync), before)
                self.assertIn(setting, base.env_file.read_text(encoding="utf-8").splitlines())
                log = base.log_lines()
                for text in (r.stdout, r.stderr, "\n".join(log)):
                    self.assertNotIn(LEFT_OVER, text)
                    self.assertIsNone(CODE_NAME.search(text), text)
                asked = [at for at, line in enumerate(log) if "volume inspect" in line and "_data" in line]
                self.assertEqual(len(asked), 2, log)
                self.assertLess(max(asked), base.index_of(" up -d "), log)

    def test_no_deploy_script_names_a_code(self):
        for planted in ("install code", "Install-Code", "INSTALL_CODE_FILE", "installCode"):
            self.assertIsNotNone(CODE_NAME.search(planted), planted)
        scripts = sorted(path for path in own.SCRIPTS.iterdir() if path.is_file())
        names = [path.name for path in scripts]
        for name in ("install.sh", "update.sh", "rollback.sh", "deploy-common.sh", "prove_account_e2e.py"):
            self.assertIn(name, names)
        for path in scripts + [test_install.COMPOSE, test_install.ENV_EXAMPLE]:
            with self.subTest(file=path.name):
                text = path.read_text(encoding="utf-8")
                self.assertIsNone(CODE_NAME.search(text))
                # update.sh and rollback.sh do not speak of the first account: only install.sh asks for it.
                if path.name != "install.sh":
                    self.assertNotIn("becomes the admin", text)


if __name__ == "__main__":
    unittest.main()
