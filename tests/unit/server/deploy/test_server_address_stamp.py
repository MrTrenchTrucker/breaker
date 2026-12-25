"""The address of the server in the app: assets/server_address.txt, put in before the signature.

fetch-release-apk.py writes it, fetch-release-apk.sh asks deploy_stamp_address of
deploy-common.sh for it. The scripts are the real ones; the release files, the local http
server and the stub for docker are those of test_fetch_release_apk.py. That the signed and
served app holds the address is shown in test_server_address_publish.py.

Run: python3 -B -m pytest tests/unit/server/deploy/test_server_address_stamp.py
"""
import os
import subprocess
import unittest
import unittest.mock
import zipfile

import test_fetch_release_apk as fetched

KEYS, ADDRESS = "assets/update_keys.txt", "assets/server_address.txt"
BIND = "BREAKER_BIND_ADDR=10.8.0.5\nBREAKER_PROXY_PORT=8080\n"
PUBLIC = "BREAKER_PUBLIC_URL=https://breaker.example\n"
# No phone reaches the server at these.
UNREACHABLE = ("0.0.0.0", "::", "*", "127.0.0.1", "127.9.9.9", "::1", "[::1]")

GOOD = ("http://10.8.0.5:8080", "https://breaker.example", "http://[fd00::5]:8080", "https://a-b.C.example:65535",
        "http://h:1")
BAD = ("", "breaker.example", "ftp://breaker.example", "HTTP://breaker.example", "http://", "http://h/", "http://h/path",
       "http://name:word@h", "http://h?x=1", "http://h#x", "http://h:0", "http://h:65536", "http://h:123456", "http://h:",
       "http://h ", " http://h", "http://h\n", "http://h\nhttp://i", "http://a..b", "http://.a", "http://b\u00fccher.example",
       "http://h:\u0663", "http://[fd00::5", "http://a_b")


def address_of(path):
    with zipfile.ZipFile(path) as apk:
        return apk.read(ADDRESS) if ADDRESS in apk.namelist() else None


def ask(call, env_file="/dev/null", *args):
    """CALL after deploy-common.sh is sourced, the way the callers do it."""
    return subprocess.run(["sh", "-euc", 'SCRIPT_DIR=$1; ENV_FILE=$2; shift 2; . "$SCRIPT_DIR/deploy-common.sh"; ' + call,
                           "sh", fetched.SCRIPTS, env_file] + list(args), capture_output=True, text=True, timeout=30)


class StampCase(fetched.FetchCase):

    def stamp(self, blob, *address):
        """The helper on a file with BLOB: the result, and the bytes of the file after it."""
        path = self.put("in.apk", blob)
        res = subprocess.run(["python3", "-I", fetched.HELPER, "stamp", "--apk", path, "--keys", self.keys]
                             + [word for one in address for word in ("--address", one)],
                             env={"PATH": "/usr/bin:/bin"}, capture_output=True, text=True, timeout=30)
        with open(path, "rb") as fh:
            return res, fh.read()

    def key_bytes(self):
        with open(self.keys, "rb") as fh:
            return fh.read()


class HelperTest(StampCase):

    def test_both_entries_are_stored_and_aligned_and_nothing_else_moves(self):
        before = fetched.raw_entries(self.apk)
        address = "http://10.8.0.5:8080"
        plain = self.key_bytes()
        # four lengths of the key list in a row, so that the address does not sit right by chance
        for more in range(4):
            with self.subTest(more=more):
                self.keys = self.put("keys%d" % more, plain + b"\n" * more)
                res, blob = self.stamp(self.apk, address)
                self.assertEqual((res.returncode, res.stdout, res.stderr), (0, "", ""))
                after = fetched.raw_entries(blob)
                self.assertEqual(list(after), list(before) + [KEYS, ADDRESS])
                self.assertEqual({name: after[name] for name in before}, before)
                for name, data in ((KEYS, self.key_bytes()), (ADDRESS, address.encode())):
                    start, method, raw = after[name]
                    self.assertEqual((start % 4, method, raw), (0, zipfile.ZIP_STORED, data), name)
                with zipfile.ZipFile(self.put("again.apk", blob)) as apk:
                    self.assertIsNone(apk.testzip())

    def test_without_an_address_only_the_key_list_goes_in(self):
        res, blob = self.stamp(self.apk)
        self.assertEqual((res.returncode, res.stderr), (0, ""))
        self.assertEqual(list(fetched.raw_entries(blob)), list(fetched.raw_entries(self.apk)) + [KEYS])

    def test_an_apk_that_holds_either_name_is_refused_and_stays(self):
        for name, reason in ((KEYS, "the APK holds an update key list"), (ADDRESS, "the APK holds a server address")):
            held = fetched.make_apk(extra=[(name, b"http://other", False)])
            for address in ((), ("http://h",)):
                with self.subTest(name=name, address=address):
                    res, blob = self.stamp(held, *address)
                    self.assertEqual((res.returncode, res.stdout, res.stderr),
                                     (1, "", "fetch-release-apk.sh: refused: %s\n" % reason))
                    self.assertEqual(blob, held)

    def test_a_value_that_is_no_address_is_exit_2_and_nothing_is_written(self):
        for address in BAD + ("http://" + "h" * 249,):
            with self.subTest(address=address):
                res, blob = self.stamp(self.apk, address)
                self.assertEqual((res.returncode, res.stdout, res.stderr), (
                    2, "", "fetch-release-apk.sh: refused: the server address is not a plain http or https address\n"))
                self.assertEqual(blob, self.apk)
        longest = "http://" + "h" * 248
        self.assertEqual(len(longest), 255)
        self.assertEqual(self.stamp(self.apk, longest)[0].returncode, 0)

    def test_the_form_is_the_one_of_the_public_address(self):
        """deploy_public_url_base also takes one slash at the end, and gives it back without."""
        for address in GOOD + BAD:
            with self.subTest(address=address):
                asked = ask('deploy_public_url_base "$1"', "/dev/null", address)
                same = asked.returncode == 0 and asked.stdout == address + "\n"
                self.assertEqual(self.stamp(self.apk, address)[0].returncode, 0 if same else 2)
                self.assertEqual(same, address in GOOD)


class ScriptTest(StampCase):

    def fetch(self, text, **over):
        """The whole script with an env file of TEXT, in a folder of its own."""
        self.number = getattr(self, "number", 0) + 1
        self.out = os.path.join(self.root, "out%d" % self.number)
        return self.run_script(extra_env={"ENV_FILE": self.put("stack.env", text.encode())}, **over)

    def holds(self, res, want):
        self.assertEqual(res.returncode, 0, res.stderr)
        self.assertEqual(address_of(self.target()), want)
        self.assertEqual((res.stdout, res.stderr), (self.target() + "\n", fetched.HTTP_LINE))

    def test_the_fetch_script_loads_the_shared_address_function(self):
        """Not loaded, the function is unknown, and an app without an address looks like a success."""
        self.holds(self.fetch(BIND), b"http://10.8.0.5:8080")

    def test_the_public_address_goes_before_the_bind_address(self):
        self.holds(self.fetch(BIND + "BREAKER_PUBLIC_URL=https://breaker.example:8443/\n"), b"https://breaker.example:8443")

    def test_a_bind_address_no_phone_reaches_gives_no_entry(self):
        for bind in ("0.0.0.0", "127.0.0.1"):
            with self.subTest(bind=bind):
                line = "BREAKER_BIND_ADDR=%s\nBREAKER_PROXY_PORT=8080\n" % bind
                self.holds(self.fetch(line), None)
                self.holds(self.fetch(line + PUBLIC), b"https://breaker.example")

    def test_without_an_env_file_there_is_no_entry(self):
        self.holds(self.run_script(), None)

    def test_an_env_file_that_is_not_there_is_refused_before_the_download(self):
        for path in (os.path.join(self.root, "none"), self.root):
            with self.subTest(path=path):
                self.refused(self.run_script(extra_env={"ENV_FILE": path}), "the env file cannot be read")
        self.assertEqual(self.server.asked, [])

    def test_the_helpers_missing_beside_the_script_are_refused_before_the_download(self):
        folder = os.path.join(self.root, "scripts")
        os.mkdir(folder)
        for path in (fetched.SCRIPT, fetched.HELPER):
            os.symlink(path, os.path.join(folder, os.path.basename(path)))
        with unittest.mock.patch.object(fetched, "SCRIPT", os.path.join(folder, "fetch-release-apk.sh")):
            self.refused(self.fetch(BIND), "deploy-common.sh is missing beside this script")
        self.assertEqual(self.server.asked, [])


class AddressFunctionTest(StampCase):

    def says(self, text, want):
        res = ask("deploy_stamp_address", self.put("stack.env", text.encode()))
        self.assertEqual((res.returncode, res.stdout, res.stderr), (0, want and want + "\n", ""), text)

    def test_what_a_phone_can_reach(self):
        self.says(BIND, "http://10.8.0.5:8080")
        self.says("BREAKER_BIND_ADDR=fd00::5\nBREAKER_PROXY_PORT=8080\n", "http://[fd00::5]:8080")
        self.says(BIND + PUBLIC, "https://breaker.example")

    def test_a_wildcard_or_loopback_address_counts_only_with_a_public_one(self):
        for bind in UNREACHABLE:
            with self.subTest(bind=bind):
                line = "BREAKER_BIND_ADDR=%s\nBREAKER_PROXY_PORT=8080\n" % bind
                self.says(line, "")
                self.says(line + PUBLIC, "https://breaker.example")

    def test_an_env_file_without_an_address_is_no_failure_and_says_nothing(self):
        for text in ("", "BREAKER_PROXY_PORT=8080\n", "BREAKER_BIND_ADDR=10.8.0.5\n", BIND + "BREAKER_PUBLIC_URL=https://h/path\n"):
            with self.subTest(text=text):
                self.says(text, "")


if __name__ == "__main__":
    unittest.main()
