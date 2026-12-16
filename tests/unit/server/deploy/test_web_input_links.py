"""Refuse a link given as the manifest, the signature or the key file.

Drives the REAL verify-web-manifest.sh through a stub docker on a private PATH,
the same shape as the other deploy tests. A link to a good file and a dangling
link each refuse with the fixed reason 'the <kind> file is a link'. Keys are
generated per test in a private 0700 dir and are never printed. Every child is
bounded: a child that blocks is killed with its whole process group.

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_web_input_links.py'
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

SERVED = "usr/share/nginx/html"
VERSION = "1.2.3.4"
FILES = {
    "index.html": b"<html>index</html>\n",
    "signin.html": b"<html>signin</html>\n",
    "js/aesgcm.js": b"export function seal(){}\n",
    "css/tokens.css": b":root{}\n",
}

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


class WebInputLinkTest(unittest.TestCase):
    """Each test hands the real verifier one link where a regular input file belongs."""

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="breaker-web-inputs-"))
        os.chmod(str(self.tmp), 0o700)
        bindir = self.tmp / "bin"
        bindir.mkdir()
        docker = bindir / "docker"
        docker.write_text(STUB_DOCKER, encoding="utf-8")
        os.chmod(str(docker), 0o755)

        self.image_root = self.tmp / "image-root"
        for rel, data in FILES.items():
            path = self.image_root / SERVED / rel
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)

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
        self.key_file = self.tmp / "web-update-keys.txt"
        self.key_file.write_text(base64.b64encode(der[-32:]).decode("ascii") + "\n",
                                 encoding="ascii")

        lines = [VERSION]
        for rel in sorted(FILES):
            lines.append("%s %s" % (rel, digest(FILES[rel])))
        self.manifest = self.tmp / "web-manifest.txt"
        self.manifest.write_text("\n".join(lines) + "\n", encoding="ascii")
        self.signature = self.tmp / "web-manifest.sig"
        result = subprocess.run(["sh", str(SIGN), "--key-file", str(priv),
                                 "--message-file", str(self.manifest)],
                                capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.signature.write_text(result.stdout, encoding="ascii")

        self.env = dict(os.environ)
        self.env.update({
            "PATH": str(bindir) + os.pathsep + os.environ.get("PATH", ""),
            "STUB_LOG": str(self.tmp / "docker.log"),
            "STUB_IMAGE_ROOT": str(self.image_root),
            "TMPDIR": str(self.tmp),
        })

    def tearDown(self):
        shutil.rmtree(str(self.tmp), ignore_errors=True)

    def verify(self, manifest=None, signature=None, keys=None, timeout=60):
        argv = [str(VERIFY), "--image", "breaker-web-fe:test",
                "--manifest", str(manifest or self.manifest),
                "--signature", str(signature or self.signature),
                "--keys", str(keys or self.key_file)]
        return run_bounded(argv, self.env, timeout)

    def assert_link_refused(self, kind, **paths):
        rc, out, err = self.verify(**paths)
        self.assertEqual((rc, out), (1, ""), err)
        self.assertEqual(err, "verify-web-manifest.sh: refused: the %s file is a link\n" % kind)

    # -- a link to a good file, and a dangling link, for each of the three inputs ----
    def test_a_manifest_link_to_a_good_file_is_refused(self):
        link = self.tmp / "manifest-link.txt"
        link.symlink_to(self.manifest)
        self.assert_link_refused("manifest", manifest=link)

    def test_a_dangling_manifest_link_is_refused_as_a_link(self):
        link = self.tmp / "manifest-dangling.txt"
        link.symlink_to(self.tmp / "nowhere.txt")
        self.assert_link_refused("manifest", manifest=link)

    def test_a_signature_link_to_a_good_file_is_refused(self):
        link = self.tmp / "signature-link.sig"
        link.symlink_to(self.signature)
        self.assert_link_refused("signature", signature=link)

    def test_a_dangling_signature_link_is_refused_as_a_link(self):
        link = self.tmp / "signature-dangling.sig"
        link.symlink_to(self.tmp / "nowhere.sig")
        self.assert_link_refused("signature", signature=link)

    def test_a_key_file_link_to_a_good_file_is_refused(self):
        link = self.tmp / "keys-link.txt"
        link.symlink_to(self.key_file)
        self.assert_link_refused("keys", keys=link)

    def test_a_dangling_key_file_link_is_refused_as_a_link(self):
        link = self.tmp / "keys-dangling.txt"
        link.symlink_to(self.tmp / "nowhere-keys.txt")
        self.assert_link_refused("keys", keys=link)

    # -- control: the same three inputs as regular files still verify ----------------
    def test_regular_inputs_still_verify(self):
        rc, out, err = self.verify()
        self.assertEqual((rc, out), (0, "%d files verified\n" % len(FILES)), err)


if __name__ == "__main__":
    unittest.main()
