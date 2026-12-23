"""The whole way of an app release on a server, with the real scripts.

deploy_publish_own runs server-keys.sh, fetch-release-apk.sh, sign-apk.sh,
write-manifest.sh and serve-release.sh as they are. signer_stub.py stands in
for docker and does the work of keytool, zipalign and apksigner. A small http
server on 127.0.0.1 holds the release files. Every key is made at run time.
Shown: an install, an update to a higher version, a run that is cut short after
each step and run again, and no secret in an argument.

Run: python3 -m pytest tests/unit/server/deploy/test_signing_chain.py
"""
import base64
import functools
import hashlib
import http.server
import io
import json
import os
import shutil
import subprocess
import tempfile
import threading
import unittest
import zipfile
from pathlib import Path

import signer_stub
from test_publish_own import DRIVER, GRADLE, IMAGE, SCRIPTS, write
from test_signer_stub import make_apk

STEPS = ("server-keys.sh", "fetch-release-apk.sh", "sign-apk.sh", "write-manifest.sh", "serve-release.sh")
RECORDED = ("python3", "openssl", "cat", "cp", "mv", "tr", "grep", "stat", "chmod", "sha256sum", "wc", "head")

NEXT = """#!/bin/sh
[ "$1 $2" = "volume inspect" ] || exit 9
printf '%s\\n' "$CHAIN_SITE"
"""
# Runs the real script; when the file CUT_<name> names is there, ends the whole run after it.
CUTTER = """#!/bin/sh
rc=0
sh "@REAL@" "$@" || rc=$?
# the question before the first step is no step
case " $* " in *" --probe "*) exit "$rc" ;; esac
if [ -e "$CHAIN_CUT/@NAME@" ]; then mv "$CHAIN_CUT/@NAME@" "$CHAIN_CUT/@NAME@.done"; kill -KILL 0; fi
exit "$rc"
"""
CUT_BEFORE = """#!/bin/sh
if [ -e "$CHAIN_CUT/@NAME@" ]; then mv "$CHAIN_CUT/@NAME@" "$CHAIN_CUT/@NAME@.done"; kill -KILL 0; fi
exec "@REAL@" "$@"
"""
RECORDER = """#!/bin/sh
printf '%s\\n' "$@" >> "$CHAIN_ARGS"
exec "@REAL@" "$@"
"""


class Quiet(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *_):
        pass


class SigningChainTest(unittest.TestCase):

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="signing-chain-test-"))
        self.addCleanup(shutil.rmtree, str(self.tmp), True)
        for name in ("run", "bin", "rec", "www", "scratch", "cut"):
            (self.tmp / name).mkdir()
        self.args = self.tmp / "args"
        self.args.write_text("", encoding="utf-8")
        for path in SCRIPTS.iterdir():
            if path.is_file() and path.name not in STEPS:
                os.symlink(str(path), str(self.tmp / "run" / path.name))
        for name in STEPS:
            write(self.tmp / "run" / name,
                  CUTTER.replace("@REAL@", str(SCRIPTS / name)).replace("@NAME@", name))
        signer_stub.install(str(self.tmp / "bin"))
        write(self.tmp / "next.sh", NEXT)
        for name in RECORDED:
            write(self.tmp / "bin" / name, RECORDER.replace("@REAL@", shutil.which(name)))
        write(self.tmp / "bin" / "ln", CUT_BEFORE.replace("@REAL@", shutil.which("ln")).replace("@NAME@", "ln"))
        server = http.server.ThreadingHTTPServer(
            ("127.0.0.1", 0), functools.partial(Quiet, directory=str(self.tmp / "www")))
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        threading.Thread(target=server.serve_forever, kwargs={"poll_interval": 0.05}, daemon=True).start()
        self.env_file = self.tmp / "stack.env"
        self.env_file.write_text("BREAKER_APP_RELEASE_BASE=http://127.0.0.1:%d\n" % server.server_address[1],
                                 encoding="utf-8")
        self.fresh("one")

    def fresh(self, name):
        """A server of its own: no keys, nothing served."""
        self.home = self.tmp / name
        (self.home / "secrets").mkdir(parents=True)
        os.chmod(str(self.home / "secrets"), 0o700)
        self.site = self.home / "site"
        self.site.mkdir()
        self.keys = self.home / "secrets" / "release-keys"
        self.stage = self.home / "hold" / "stage"
        recipe = self.stage / "server" / "modules" / "deploy" / "images" / "apk-signer"
        recipe.mkdir(parents=True)
        shutil.copy(str(SCRIPTS.parent / "images" / "apk-signer" / "Dockerfile"), str(recipe / "Dockerfile"))
        (self.stage / "android" / "app").mkdir(parents=True)
        self.release("1.0.0.0", "100")

    def release(self, version, code):
        """The pulled tree has this version, and its app release is there."""
        (self.stage / "android" / "app" / "build.gradle.kts").write_text(GRADLE % (code, version), encoding="utf-8")
        folder = self.tmp / "www" / ("app-v" + version)
        folder.mkdir(exist_ok=True)
        apk = make_apk(aligned=True, extra=(("assets/version", version.encode()),))
        name = "breaker-%s-unsigned.apk" % version
        (folder / name).write_bytes(apk)
        (folder / "SHA256SUMS").write_text("%s  %s\n" % (hashlib.sha256(apk).hexdigest(), name), encoding="ascii")

    def publish(self):
        env = {"PATH": str(self.tmp / "bin") + os.pathsep + os.environ["PATH"], "LC_ALL": "C",
               "TMPDIR": str(self.tmp / "scratch"), "SIGNER_STUB_REC": str(self.tmp / "rec"),
               "SIGNER_STUB_NEXT": str(self.tmp / "next.sh"), "CHAIN_SITE": str(self.site),
               "CHAIN_CUT": str(self.tmp / "cut"), "CHAIN_ARGS": str(self.args),
               "PYTHONDONTWRITEBYTECODE": "1"}
        return subprocess.run(
            ["sh", "-c", DRIVER, "driver", str(self.tmp / "run"), str(self.env_file), "/srv/git/breaker.git",
             str(self.stage), str(self.home / "secrets" / "sync-api-service-key"), "10.8.0.5", "8080"],
            stdin=subprocess.DEVNULL, capture_output=True, text=True, env=env, timeout=90, start_new_session=True)

    def ok(self, r):
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        return r

    def served(self, version, code):
        """Checks the whole release that is served and returns the signer of its APK."""
        self.assertEqual(os.readlink(str(self.site / "current")), "releases/%s-%s" % (version, code))
        doc = json.loads((self.site / "current" / "latest.json").read_text(encoding="utf-8"))
        apk = (self.site / "current" / "breaker.apk").read_bytes()
        self.assertEqual((doc["version"], doc["version_code"]), (version, int(code)))
        self.assertEqual(doc["apk_url"], "http://10.8.0.5:8080/releases/%s-%s/breaker.apk" % (version, code))
        self.assertEqual(doc["sha256"], hashlib.sha256(apk).hexdigest())
        with zipfile.ZipFile(io.BytesIO(apk)) as z:
            self.assertEqual(z.read("assets/update_keys.txt"), (self.keys / "update_keys.txt").read_bytes())
            self.assertEqual(z.read("assets/version"), version.encode())
        want = subprocess.run(
            ["sh", str(SCRIPTS / "sign-manifest.sh"), "--key-file", str(self.keys / "manifest.key"),
             "--version", version, "--sha256", doc["sha256"]],
            capture_output=True, text=True, timeout=30, check=True).stdout.strip()
        self.assertEqual(doc["signature"], want)
        return signer_stub.signer_of(apk)

    def key_bytes(self):
        return {path.name: path.read_bytes() for path in self.keys.iterdir()}

    def test_an_install_then_an_update_with_the_same_keys(self):
        r = self.ok(self.publish())
        self.assertIn("deploy: app 1.0.0.0 (100) is published\n", r.stdout)
        self.assertIn("make a backup copy of this folder", r.stderr)
        signer = self.served("1.0.0.0", "100")
        keys = self.key_bytes()
        self.assertEqual([c["step"] for c in signer_stub.records(str(self.tmp / "rec")) if c["step"]], [
            "inspect", "build", "keytool-genkeypair", "keytool-list", "zipalign", "zipalign-c",
            "apksigner-sign", "apksigner-verify"])
        self.assertIn("nothing to publish", self.ok(self.publish()).stdout)
        self.release("1.0.0.1", "101")
        r = self.ok(self.publish())
        self.assertNotIn("backup copy", r.stderr)
        self.assertEqual(self.served("1.0.0.1", "101"), signer)
        self.assertEqual(self.key_bytes(), keys)
        self.assertTrue((self.site / "releases" / "1.0.0.0-100" / "breaker.apk").is_file())

    def test_a_run_cut_short_after_any_step_and_run_again_ends_well(self):
        for step in STEPS + ("ln",):
            with self.subTest(step=step):
                self.fresh("cut-" + step)
                (self.tmp / "cut" / step).write_text("", encoding="utf-8")
                self.assertEqual(self.publish().returncode, -9)
                self.assertFalse((self.tmp / "cut" / step).exists(), "the run went on past this step")
                keys = self.key_bytes()
                self.assertEqual(os.path.lexists(str(self.site / "current")), step == "serve-release.sh")
                r = self.ok(self.publish())
                self.served("1.0.0.0", "100")
                self.assertEqual(self.key_bytes(), keys, "the second run made other keys")
                self.assertEqual("releases/.unfinished-1.0.0.0-100.1" in r.stderr, step == "ln")

    def test_a_key_set_of_another_server_does_not_sign_the_next_app(self):
        self.ok(self.publish())
        right, home, site, stage = self.keys, self.home, self.site, self.stage
        signer = self.served("1.0.0.0", "100")
        self.fresh("two")
        self.ok(self.publish())
        other = self.keys
        self.home, self.site, self.stage, self.keys = home, site, stage, right
        self.release("1.0.0.1", "101")
        aside = right.with_name("right")
        right.rename(aside)
        for names, sentence in ((None, "is not signed with the release keys at "),
                                (("keystore.p12", "keystore.pass"), "is not signed with keystore.p12 at ")):
            with self.subTest(names=names):
                shutil.copytree(str(other if names is None else aside), str(right))
                for name in names or ():
                    shutil.copy2(str(other / name), str(right / name))
                r = self.publish()
                self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
                self.assertIn(sentence, r.stderr)
                self.assertEqual(os.readlink(str(self.site / "current")), "releases/1.0.0.0-100")
                right.rename(right.with_name("tried-%s" % (names is None)))
        aside.rename(right)
        self.ok(self.publish())
        self.assertEqual(self.served("1.0.0.1", "101"), signer)

    def test_no_secret_is_in_an_argument(self):
        self.ok(self.publish())
        calls = signer_stub.records(str(self.tmp / "rec"))
        self.assertTrue(calls)
        self.assertEqual([c["password_seen"] for c in calls], [[]] * len(calls))
        # bytes: an argument need not be text
        said = self.args.read_bytes() + "\n".join(" ".join(c["argv"]) for c in calls).encode("utf-8")
        self.assertIn(b"manifest.key", said, "nothing is recorded")
        secrets = [(self.keys / "keystore.pass").read_bytes().strip()]
        lines = [line for line in (self.keys / "manifest.key").read_bytes().splitlines()
                 if not line.startswith(b"-----")]
        secrets += lines + [base64.b64decode(b"".join(lines))[-32:]]
        self.assertEqual([secret in said for secret in secrets], [False] * len(secrets))


if __name__ == "__main__":
    unittest.main()
