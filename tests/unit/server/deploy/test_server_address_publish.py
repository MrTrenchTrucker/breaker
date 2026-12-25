"""The same app version published again when the server address in the served app is not right.

The way of test_signing_chain.py: the real deploy_publish_own with the real scripts, a stand-in
for docker that does the work of the signing tools, and a local http server with the release.
Shown: when the app is published again and when not. What a failure or a run that is cut short
leaves is shown in test_server_address_cut.py. No real signature is made.

Run: python3 -B -m pytest tests/unit/server/deploy/test_server_address_publish.py
"""
import hashlib
import json
import os
import shutil
import subprocess
import unittest
import unittest.mock

import signer_stub
import test_signing_chain as chain
from test_publish_own import DRIVER, snapshot, write
from test_server_address_stamp import address_of

BIND = "BREAKER_BIND_ADDR=10.8.0.5\nBREAKER_PROXY_PORT=8080\n"
FIRST = "http://10.8.0.5:8080"
SECOND = "https://breaker.example"
NAME = "1.0.0.0-100"
KEPT = ".unfinished-1.0.0.0-100.1"
AGAIN = ("deploy: app 1.0.0.0 (100) is served with no server address in it, or with an old one: the same version is "
         "published again from the app release, also in the place of an app that was given with --apk")
DONE = "deploy: app 1.0.0.0 (100) is published"
NOTHING = "deploy: app 1.0.0.0 (100) is the release that is served; nothing to publish"
MOVED = "deploy: the app that is served has a new address: " + SECOND
STILL = "deploy: the app that is served still holds no server address, or an old one; "


class AddressCase(unittest.TestCase):
    """One server that serves nothing yet, with the real scripts and the bind address in its env file."""

    def setUp(self):
        self.c = chain.SigningChainTest("ok")
        self.addCleanup(self.c.doCleanups)
        self.c.setUp()
        self.base = self.c.env_file.read_text(encoding="utf-8")
        self.site = self.c.site
        self.env(BIND)

    def env(self, text, base=None):
        self.c.env_file.write_text((self.base if base is None else base) + text, encoding="utf-8")

    def ok(self, before=""):
        """A run without a failure; its stdout without the driver's own line, and its stderr."""
        r = self.run_it(before)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        return r.stdout.splitlines()[:-1], r.stderr

    def run_it(self, before=""):
        with unittest.mock.patch.object(chain, "DRIVER", before + DRIVER):
            return self.c.publish()

    def served(self, base, held, folder=NAME):
        """The whole app that is served: link, manifest, bytes, signatures, address. Its bytes."""
        self.assertEqual(os.readlink(str(self.site / "current")), "releases/" + folder)
        apk = (self.site / "current" / "breaker.apk").read_bytes()
        doc = json.loads((self.site / "current" / "latest.json").read_text(encoding="utf-8"))
        self.assertEqual((doc["version"], doc["version_code"], doc["sha256"]),
                         ("1.0.0.0", 100, hashlib.sha256(apk).hexdigest()))
        self.assertEqual(doc["apk_url"], "%s/releases/%s/breaker.apk" % (base, NAME))
        want = subprocess.run(["sh", str(chain.SCRIPTS / "sign-manifest.sh"), "--key-file", str(self.c.keys / "manifest.key"),
                               "--version", "1.0.0.0", "--sha256", doc["sha256"]],
                              capture_output=True, text=True, timeout=30, check=True).stdout.strip()
        self.assertEqual(doc["signature"], want)
        self.assertEqual(address_of(self.site / "current" / "breaker.apk"), held and held.encode())
        self.assertRegex(signer_stub.signer_of(apk), "^[0-9a-f]{64}$")
        return apk

    def folders(self):
        return sorted(path.name for path in (self.site / "releases").iterdir())


class AddressPublishTest(AddressCase):

    def test_the_signed_and_served_app_holds_the_address(self):
        self.assertEqual(self.ok()[0], [DONE])
        self.served(FIRST, FIRST)

    def test_a_changed_public_address_signs_and_serves_the_same_version_again(self):
        self.ok()
        old = self.served(FIRST, FIRST)
        self.env(BIND + "BREAKER_PUBLIC_URL=%s\n" % SECOND)
        out, err = self.ok()
        self.assertEqual(out, [MOVED, AGAIN, DONE])
        new = self.served(SECOND, SECOND)
        self.assertEqual(signer_stub.signer_of(new), signer_stub.signer_of(old))
        self.assertEqual(self.folders(), [KEPT, NAME])
        self.assertEqual((self.site / "releases" / KEPT / "breaker.apk").read_bytes(), old)
        self.assertIn("deploy: the release folder with the old app is kept as releases/%s\n" % KEPT, err)
        self.assertEqual(sorted(path.name for path in self.site.iterdir()), ["current", "releases"])
        self.assertEqual([path.name for path in self.c.stage.parent.iterdir()], ["stage"])
        before = snapshot(self.site)
        self.assertEqual(self.ok(), ([NOTHING], ""))
        self.assertEqual(snapshot(self.site), before)

    def test_the_same_address_publishes_nothing(self):
        self.ok()
        before, calls = snapshot(self.site), len(signer_stub.records(str(self.c.tmp / "rec")))
        self.assertEqual(self.ok(), ([NOTHING], ""))
        self.assertEqual(snapshot(self.site), before)
        steps = [call["step"] for call in signer_stub.records(str(self.c.tmp / "rec"))[calls:]]
        self.assertEqual([step for step in steps if step], [])

    def test_an_app_given_by_hand_without_an_address_is_replaced_and_one_line_says_so_first(self):
        self.env("BREAKER_BIND_ADDR=127.0.0.1\nBREAKER_PROXY_PORT=8080\n")
        self.ok()
        hand = self.c.tmp / "hand.apk"
        hand.write_bytes(self.served("http://10.8.0.5:8080", None))
        doc = json.loads((self.site / "current" / "latest.json").read_text(encoding="utf-8"))
        (self.c.tmp / "hand.sig").write_text(doc["signature"] + "\n", encoding="utf-8")
        (self.site / "current").rename(self.c.tmp / "current-aside")
        (self.site / "releases").rename(self.c.tmp / "releases-aside")
        given = DRIVER.replace('deploy_publish_own "$@"', 'deploy_publish_release "%s" "%s" 1.0.0.0 100 10.8.0.5 8080'
                               % (hand, self.c.tmp / "hand.sig"))
        with unittest.mock.patch.object(chain, "DRIVER", given):
            r = self.c.publish()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.served(FIRST, None), hand.read_bytes())
        self.env(BIND)
        self.assertEqual(self.ok()[0], [AGAIN, DONE])
        self.served(FIRST, FIRST)

    def test_an_app_of_other_keys_and_one_that_cannot_be_read_stay(self):
        self.ok()
        self.env(BIND + "BREAKER_PUBLIC_URL=%s\n" % SECOND)
        self.c.keys.rename(self.c.keys.with_name("aside"))
        before = snapshot(self.site)
        out, err = self.ok()
        self.assertEqual((out[0], len(out), err), (NOTHING, 2, ""))
        self.assertEqual(snapshot(self.site), before)
        self.c.keys.with_name("aside").rename(self.c.keys)
        (self.site / "current" / "breaker.apk").write_bytes(b"PK\x03\x04 cut short")
        self.assertEqual(self.ok(), ([NOTHING, MOVED], "deploy: the app that is served cannot be read, so the server "
                                     "address in it is not checked; it stays\n"))
        self.assertEqual(self.folders(), [NAME])

    def test_a_release_that_cannot_be_fetched_is_one_line_and_no_failure(self):
        self.ok()
        old = self.served(FIRST, FIRST)
        sums = self.c.tmp / "www" / "app-v1.0.0.0" / "SHA256SUMS"
        good = sums.read_text(encoding="ascii")
        for number, (what, base) in enumerate((("none", "BREAKER_APP_RELEASE_BASE=none\n"), ("no address", ""),
                                               ("no network", "BREAKER_APP_RELEASE_BASE=http://127.0.0.1:1\n"),
                                               ("not there", None), ("checksum", None))):
            with self.subTest(what=what):
                public = "https://b%d.example" % number
                self.env(BIND + "BREAKER_PUBLIC_URL=%s\n" % public, base)
                sums.write_text("0" * 64 + good[64:], encoding="ascii")
                if what == "not there":
                    sums.rename(sums.with_name("aside"))
                err = self.ok()[1]
                self.assertEqual(err.count(STILL), 1, err)
                self.assertEqual(err.count("deploy: no new app is published: "), 1, err)
                self.assertEqual(self.served(public, FIRST), old)
                self.assertEqual(self.folders(), [NAME])

    def test_a_checkout_of_another_version_never_takes_the_place_of_the_served_app(self):
        self.ok()
        old = self.served(FIRST, FIRST)
        self.env(BIND + "BREAKER_PUBLIC_URL=%s\n" % SECOND)
        self.c.release("0.9.0.0", "90")
        self.assertEqual(self.ok()[1].count(STILL), 1)
        self.assertEqual(self.served(SECOND, FIRST), old)
        # the code of the served app under another name is not the same version
        self.c.release("0.9.0.0", "100")
        self.assertEqual(self.ok(), ([NOTHING.replace("1.0.0.0", "0.9.0.0")], ""))
        self.assertEqual(self.served(SECOND, FIRST), old)

    def test_the_keys_of_the_phones_never_change_with_the_same_version(self):
        self.ok()
        old, keys = self.served(FIRST, FIRST), self.c.keys
        site, home, stage = self.c.site, self.c.home, self.c.stage
        self.c.fresh("two")
        self.ok()
        other = self.c.keys
        self.c.site, self.c.home, self.c.stage, self.c.keys = site, home, stage, keys
        self.env(BIND + "BREAKER_PUBLIC_URL=%s\n" % SECOND)
        out, err = self.ok("NEW_APP_KEYS=1\n")
        self.assertEqual((out[-1], err.count("deploy: --new-app-keys changed nothing: ")), (DONE, 1))
        self.assertEqual(signer_stub.signer_of(self.served(SECOND, SECOND)), signer_stub.signer_of(old))
        for name in ("keystore.p12", "keystore.pass"):
            shutil.copy2(str(other / name), str(keys / name))
        self.env(BIND)
        r = self.run_it("NEW_APP_KEYS=1\n")
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("put the keys of that app back. The same version is never published with other keys\n", r.stderr)
        self.served(FIRST, SECOND)

    def test_a_kept_folder_of_another_version_does_not_come_back_under_a_lost_name(self):
        self.ok()
        (self.site / "releases" / NAME).rename(self.site / "releases" / KEPT)
        (self.site / "current").rename(self.c.tmp / "aside")
        os.symlink("releases/1.0.0.1-101", str(self.site / "current"))
        os.symlink("releases/" + KEPT, str(self.site / ".served.aside"))
        self.env(BIND, "BREAKER_APP_RELEASE_BASE=none\n")
        self.assertNotIn("it is back as releases/", self.ok()[1])
        self.assertEqual(self.folders(), [KEPT])


if __name__ == "__main__":
    unittest.main()
