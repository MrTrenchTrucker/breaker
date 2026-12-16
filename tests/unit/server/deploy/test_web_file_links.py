"""Refuse a link or a special file where the website check needs a regular file.

Drives the REAL verify-web-manifest.sh and the REAL deploy_web_state_read
(deploy-common.sh) through a stub docker on a private PATH, the same shape as
the other deploy tests. Keys are generated per test in a private 0700 dir and
are never printed. Every child is bounded: a child that blocks is killed with
its whole process group.

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_web_file_links.py'
"""
import base64
import hashlib
import os
import shutil
import signal
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[4]
SCRIPTS = REPO_ROOT / "server" / "modules" / "deploy" / "scripts"
VERIFY = SCRIPTS / "verify-web-manifest.sh"
SIGN = SCRIPTS / "sign-manifest.sh"
COMMON = SCRIPTS / "deploy-common.sh"

# Where the served root lives inside the image (the web-fe recipe).
SERVED = "usr/share/nginx/html"
VERSION = "1.2.3.4"
FILES = {
    "index.html": b"<html>index</html>\n",
    "signin.html": b"<html>signin</html>\n",
    "js/aesgcm.js": b"export function seal(){}\n",
    "css/tokens.css": b":root{}\n",
}
OUTSIDE = b"<html>outside the tree</html>\n"
LINK_REFUSAL = "verify-web-manifest.sh: refused: the image holds a link or a special file: %s\n"

STUB_DOCKER = """#!/bin/sh
printf 'docker %s\\n' "$*" >> "$STUB_LOG"
case "$1" in
    create)
        printf '%s\\n' "deadbeefcafe1234"
        exit 0
        ;;
    cp)
        src="${2#*:}"
        dst="$3"
        mkdir -p "$dst"
        cp -R "$STUB_IMAGE_ROOT$src/." "$dst/"
        exit 0
        ;;
    rm)
        exit 0
        ;;
esac
exit 0
"""


def digest(data):
    return hashlib.sha256(data).hexdigest()


def run_bounded(argv, env, timeout=60):
    """Run argv in its own process group; a child that outlives TIMEOUT is killed."""
    proc = subprocess.Popen(argv, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                            env=env, start_new_session=True)
    try:
        out, err = proc.communicate(timeout=timeout)
    except subprocess.TimeoutExpired:
        os.killpg(proc.pid, signal.SIGKILL)
        proc.communicate()
        raise AssertionError("did not finish within %d seconds: %s" % (timeout, argv[0]))
    return proc.returncode, out.decode("utf-8", "replace"), err.decode("utf-8", "replace")


class WebFileLinkTest(unittest.TestCase):
    """Each test drives the real scripts over a served tree holding one hostile entry."""

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="breaker-web-links-"))
        os.chmod(str(self.tmp), 0o700)
        bindir = self.tmp / "bin"
        bindir.mkdir()
        docker = bindir / "docker"
        docker.write_text(STUB_DOCKER, encoding="utf-8")
        os.chmod(str(docker), 0o755)

        self.image_root = self.tmp / "image-root"
        self.served = self.image_root / SERVED
        for rel, data in FILES.items():
            self.put(self.served / rel, data)

        self.outside = self.tmp / "outside"
        self.outside.mkdir()
        (self.outside / "secret.html").write_bytes(OUTSIDE)

        keydir = self.tmp / "keys"
        keydir.mkdir()
        os.chmod(str(keydir), 0o700)
        priv = keydir / "priv.pem"
        pub = keydir / "pub.pem"
        subprocess.run(["openssl", "genpkey", "-algorithm", "ED25519", "-out", str(priv)],
                       check=True, capture_output=True)
        os.chmod(str(priv), 0o600)
        subprocess.run(["openssl", "pkey", "-in", str(priv), "-pubout", "-out", str(pub)],
                       check=True, capture_output=True)
        der = base64.b64decode(b"".join(
            line for line in pub.read_bytes().splitlines() if not line.startswith(b"-----")))
        self.priv = priv
        self.key_file = self.tmp / "web-update-keys.txt"
        self.key_file.write_text(base64.b64encode(der[-32:]).decode("ascii") + "\n",
                                 encoding="ascii")

        self.entries = dict(FILES)
        self.manifest = self.tmp / "web-manifest.txt"
        self.signature = self.tmp / "web-manifest.sig"
        self.write_signed()

        self.state = self.tmp / "web-update-state"
        self.env = dict(os.environ)
        self.env.update({
            "PATH": str(bindir) + os.pathsep + os.environ.get("PATH", ""),
            "STUB_LOG": str(self.tmp / "docker.log"),
            "STUB_IMAGE_ROOT": str(self.image_root),
            "TMPDIR": str(self.tmp),
        })

    def tearDown(self):
        shutil.rmtree(str(self.tmp), ignore_errors=True)

    # -- helpers ----------------------------------------------------------
    @staticmethod
    def put(path, data):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)

    def write_signed(self):
        lines = [VERSION]
        for rel in sorted(self.entries):
            lines.append("%s %s" % (rel, digest(self.entries[rel])))
        self.manifest.write_text("\n".join(lines) + "\n", encoding="ascii")
        result = subprocess.run(["sh", str(SIGN), "--key-file", str(self.priv),
                                 "--message-file", str(self.manifest)],
                                capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.signature.write_text(result.stdout, encoding="ascii")

    def verify(self, timeout=60):
        argv = [str(VERIFY), "--image", "breaker-web-fe:test",
                "--manifest", str(self.manifest), "--signature", str(self.signature),
                "--keys", str(self.key_file)]
        return run_bounded(argv, self.env, timeout)

    def assert_refused_as_link(self, rel, timeout=60):
        rc, out, err = self.verify(timeout)
        self.assertEqual((rc, out), (1, ""), err)
        self.assertEqual(err, LINK_REFUSAL % rel)

    def assert_verifies(self, count):
        rc, out, err = self.verify()
        self.assertEqual(rc, 0, err)
        self.assertEqual(out, "%d files verified\n" % count)

    def read_state(self, path):
        argv = ["sh", "-c", '. "$1"; deploy_web_state_read "$2"', "sh",
                str(COMMON), str(path)]
        env = dict(self.env)
        env["SCRIPT_DIR"] = str(SCRIPTS)
        return run_bounded(argv, env, 60)

    def write_state_file(self, path):
        path.write_text("%s\n%s\n" % (VERSION, digest(b"key file bytes")), encoding="ascii")

    # -- served tree: a link is refused, and nothing is read through it ---------
    def test_a_served_file_link_is_refused_even_when_the_manifest_lists_its_target_hash(self):
        (self.served / "alias.html").symlink_to("signin.html")
        self.entries["alias.html"] = FILES["signin.html"]
        self.write_signed()
        self.assert_refused_as_link("alias.html")

    def test_a_served_link_to_a_file_outside_the_tree_is_refused(self):
        (self.served / "alias.html").symlink_to(str(self.outside / "secret.html"))
        self.entries["alias.html"] = OUTSIDE
        self.write_signed()
        self.assert_refused_as_link("alias.html")

    def test_a_served_link_to_a_directory_inside_the_tree_is_refused(self):
        (self.served / "js_alias").symlink_to("js")
        self.assert_refused_as_link("js_alias")

    def test_a_served_link_to_a_directory_outside_the_tree_is_refused(self):
        (self.served / "outlink").symlink_to(str(self.outside))
        self.assert_refused_as_link("outlink")

    def test_a_dangling_served_link_is_refused_with_the_fixed_reason(self):
        (self.served / "dangle.html").symlink_to("nowhere.html")
        self.assert_refused_as_link("dangle.html")

    def test_a_special_file_is_refused_without_being_opened(self):
        os.mkfifo(str(self.served / "pipe.html"))
        # Opening a fifo blocks: a hash of it would never return inside the bound.
        self.assert_refused_as_link("pipe.html", timeout=20)

    def test_a_link_nested_two_directories_deep_is_refused(self):
        (self.served / "js" / "deep").mkdir(parents=True)
        (self.served / "js" / "deep" / "x.js").symlink_to(str(self.outside / "secret.html"))
        self.assert_refused_as_link("js/deep/x.js")

    def test_a_link_whose_name_has_a_space_is_refused_with_the_whole_name(self):
        (self.served / "my page.html").symlink_to("signin.html")
        self.assert_refused_as_link("my page.html")

    def test_a_link_whose_name_starts_with_a_dash_is_refused(self):
        (self.served / "-dash.html").symlink_to("signin.html")
        self.assert_refused_as_link("-dash.html")

    def test_the_first_link_in_sorted_order_is_the_one_named(self):
        (self.served / "b-link.html").symlink_to("signin.html")
        (self.served / "a-link.html").symlink_to("signin.html")
        self.assert_refused_as_link("a-link.html")

    def test_a_link_is_refused_before_a_hash_mismatch_is_reported(self):
        (self.served / "index.html").write_bytes(b"changed\n")
        (self.served / "alias.html").symlink_to("signin.html")
        self.assert_refused_as_link("alias.html")

    # -- controls: ordinary trees keep their verdicts and their order ------------
    def test_the_same_tree_as_regular_files_still_verifies(self):
        self.assert_verifies(len(FILES))

    def test_a_deep_regular_file_still_verifies(self):
        self.put(self.served / "css" / "a" / "b" / "deep.css", b"p{}\n")
        self.entries["css/a/b/deep.css"] = b"p{}\n"
        self.write_signed()
        self.assert_verifies(len(FILES) + 1)

    def test_an_ordinary_hash_mismatch_is_still_named_as_a_mismatch(self):
        (self.served / "index.html").write_bytes(b"changed\n")
        rc, out, err = self.verify()
        self.assertEqual(rc, 1, err)
        self.assertEqual(err, "verify-web-manifest.sh: refused: a file in the image does "
                              "not match its manifest hash: index.html\n")

    def test_an_ordinary_missing_file_is_still_named_as_missing(self):
        (self.served / "signin.html").unlink()
        rc, out, err = self.verify()
        self.assertEqual(rc, 1, err)
        self.assertEqual(err, "verify-web-manifest.sh: refused: a file the manifest lists "
                              "is not in the image: signin.html\n")

    # -- the installed anchor: a link is never read as a state record -----------
    def test_a_regular_state_file_is_read_back(self):
        self.write_state_file(self.state)
        rc, out, err = self.read_state(self.state)
        self.assertEqual((rc, out), (0, "%s\n%s\n" % (VERSION, digest(b"key file bytes"))), err)

    def test_an_absent_state_file_is_the_first_run_and_prints_nothing(self):
        rc, out, err = self.read_state(self.state)
        self.assertEqual((rc, out), (0, ""), err)

    def test_a_link_to_a_good_state_file_is_refused(self):
        good = self.tmp / "good-state"
        self.write_state_file(good)
        self.state.symlink_to(good)
        rc, out, err = self.read_state(self.state)
        self.assertEqual((rc, out), (1, ""), err)

    def test_a_dangling_state_link_is_refused_and_not_read_as_the_first_run(self):
        self.state.symlink_to(self.tmp / "nowhere")
        rc, out, err = self.read_state(self.state)
        self.assertEqual((rc, out), (1, ""), err)

    def test_a_link_to_a_state_directory_is_refused(self):
        target = self.tmp / "state-dir"
        target.mkdir()
        self.state.symlink_to(target)
        rc, out, err = self.read_state(self.state)
        self.assertEqual((rc, out), (1, ""), err)

    def test_a_state_path_that_is_a_directory_is_refused(self):
        self.state.mkdir()
        rc, out, err = self.read_state(self.state)
        self.assertEqual((rc, out), (1, ""), err)

    def test_a_state_path_that_is_a_fifo_is_refused_without_being_opened(self):
        os.mkfifo(str(self.state))
        rc, out, err = self.read_state(self.state)
        self.assertEqual((rc, out), (1, ""), err)


if __name__ == "__main__":
    unittest.main()
