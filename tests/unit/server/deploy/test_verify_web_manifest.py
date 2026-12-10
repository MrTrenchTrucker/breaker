"""Unit tests for scripts/verify-web-manifest.sh.

Drives the REAL script through a stub `docker` on a private PATH, the same
shape the deploy tests already use, so the flow under test is the shipped one
and no real docker daemon, image or network is touched.

The stub answers `create` with a container id, `cp` by copying a prepared tree
out of a fake image root, and `rm` by recording the id it was asked to remove.
That record is how the "the container is removed on every exit path" claim is
checked rather than asserted, on both the success path and the refusal path.

Keys are throwaway Ed25519 pairs generated per test in a private 0700 dir, mode
600, and are never printed. Only a key PATH is ever passed to the script.

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_verify_web_manifest.py'
"""
import base64
import hashlib
import importlib.util
import os
import shutil
import stat
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[4]
SCRIPTS = REPO_ROOT / "server" / "modules" / "deploy" / "scripts"
SCRIPT = SCRIPTS / "verify-web-manifest.sh"
WRITE = SCRIPTS / "write-web-manifest.py"

# The Ed25519 SPKI header: the DER prefix every Ed25519 public key carries
# before its raw 32 bytes. The script rebuilds a PEM from the raw key with this.
SPKI_PREFIX = "302a300506032b6570032100"

# Where the served root lives inside the image (Dockerfile:37-39).
SERVED = "usr/share/nginx/html"
# Four numeric parts, the generator's --version-name contract (A.B.C.D).
VERSION = "1.2.3.4"

# A four-file served tree, small enough to reason about and deep enough to
# exercise nesting, the whole-set compare and the ordering of a refusal.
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
        printf '%s\\n' "$STUB_CONTAINER_ID"
        exit "${STUB_CREATE_RC:-0}"
        ;;
    cp)
        src="${2#*:}"
        dst="$3"
        mkdir -p "$dst"
        cp -R "$STUB_IMAGE_ROOT$src/." "$dst/"
        exit "${STUB_CP_RC:-0}"
        ;;
    rm)
        printf '%s\\n' "$3" >> "$STUB_RM_LOG"
        exit 0
        ;;
esac
exit 0
"""


def digest(data):
    return hashlib.sha256(data).hexdigest()


def manifest_text(version=VERSION, files=FILES):
    lines = [version]
    for rel in sorted(files):
        lines.append("%s %s" % (rel, digest(files[rel])))
    return ("\n".join(lines) + "\n").encode("ascii")


class VerifyWebManifestTest(unittest.TestCase):
    """Drives the real verify-web-manifest.sh through a stub docker."""

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="breaker-verify-web-"))
        os.chmod(str(self.tmp), 0o700)
        self.bin = self.tmp / "bin"
        self.bin.mkdir()

        self._write(self.bin / "docker", STUB_DOCKER)

        self.log = self.tmp / "docker.log"
        self.rm_log = self.tmp / "docker-rm.log"
        self.container_id = "deadbeefcafe1234"

        # A fake image root carrying the served tree.
        self.image_root = self.tmp / "image-root"
        for rel, data in FILES.items():
            path = self.image_root / SERVED / rel
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)

        # Throwaway signing key, mode 600, never printed.
        self.key_dir = self.tmp / "keys"
        self.key_dir.mkdir()
        os.chmod(str(self.key_dir), 0o700)
        self.priv = self.key_dir / "priv.pem"
        self.pub = self.key_dir / "pub.pem"
        self._run(["openssl", "genpkey", "-algorithm", "ED25519",
                   "-out", str(self.priv)])
        os.chmod(str(self.priv), 0o600)
        self._run(["openssl", "pkey", "-in", str(self.priv), "-pubout",
                   "-out", str(self.pub)])

        # The key file: one canonical base64 key of 32 bytes per line, the
        # update_keys.txt format.
        der = base64.b64decode(b"".join(
            line for line in self.pub.read_bytes().splitlines()
            if not line.startswith(b"-----")))
        self.raw_key = der[-32:]
        self.key_file = self.tmp / "web-update-keys.txt"
        self.write_keys([self.raw_key])

        self.manifest = self.tmp / "web-manifest.txt"
        self.manifest.write_bytes(manifest_text())
        self.signature = self.tmp / "web-manifest.sig"
        self.sign(self.manifest, self.signature, self.priv)

        self.env = dict(os.environ)
        self.env.update({
            "PATH": str(self.bin) + os.pathsep + os.environ.get("PATH", ""),
            "STUB_LOG": str(self.log),
            "STUB_RM_LOG": str(self.rm_log),
            "STUB_CONTAINER_ID": self.container_id,
            "STUB_IMAGE_ROOT": str(self.image_root),
            "TMPDIR": str(self.tmp),
        })

    def tearDown(self):
        shutil.rmtree(str(self.tmp), ignore_errors=True)

    # -- helpers ----------------------------------------------------------
    def _write(self, path, text):
        path.write_text(text, encoding="utf-8")
        os.chmod(str(path), 0o755)

    def _run(self, argv):
        return subprocess.run(argv, capture_output=True, text=True)

    def write_keys(self, raw_keys):
        self.key_file.write_text(
            "".join(base64.b64encode(k).decode("ascii") + "\n" for k in raw_keys),
            encoding="ascii")

    def sign(self, message_path, sig_path, priv_path):
        # Sign the way production does: sign-manifest.sh prints the canonical
        # base64 signature, the format verify-web-manifest.sh decodes.
        result = self._run(["sh", str(SCRIPTS / "sign-manifest.sh"),
                            "--key-file", str(priv_path),
                            "--message-file", str(message_path)])
        if result.returncode != 0:
            raise RuntimeError("sign-manifest.sh refused")
        sig_path.write_text(result.stdout, encoding="ascii")

    def verify(self, *extra):
        argv = [str(SCRIPT),
                "--image", "breaker-web-fe:test",
                "--manifest", str(self.manifest),
                "--signature", str(self.signature),
                "--keys", str(self.key_file)]
        argv.extend(extra)
        return subprocess.run(argv, capture_output=True, text=True, env=self.env)

    def removed_ids(self):
        if not self.rm_log.exists():
            return []
        return self.rm_log.read_text(encoding="utf-8").split()

    # -- the happy path ---------------------------------------------------
    def test_a_good_manifest_verifies_and_counts_every_file(self):
        result = self.verify()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), "%d files verified" % len(FILES))
        # The image is read without ever running it.
        log = self.log.read_text(encoding="utf-8")
        self.assertNotIn("run", log, "the script must never run a container")
        self.assertIn("create", log)
        self.assertIn("cp", log)

    def test_the_container_is_removed_by_the_exact_id_on_every_exit_path(self):
        good = self.verify()
        self.assertEqual(good.returncode, 0, good.stderr)
        self.assertEqual(self.removed_ids(), [self.container_id])

        # A refusal must clean up too: break one byte and re-run.
        victim = self.image_root / SERVED / "index.html"
        victim.write_bytes(FILES["index.html"] + b"x")
        bad = self.verify()
        self.assertEqual(bad.returncode, 1)
        self.assertEqual(self.removed_ids(), [self.container_id, self.container_id])

    # -- the signature comes first -----------------------------------------
    def test_an_unsigned_manifest_is_refused_before_any_hash_is_read(self):
        # A manifest whose hashes are ALSO wrong must still fail on the
        # signature, not on a file: that is what "before any line is trusted"
        # means in observable terms.
        victim = self.image_root / SERVED / "index.html"
        victim.write_bytes(b"totally different\n")
        # The manifest's own hash for that file is wrong too, so a hash refusal
        # would also be available: the refusal must still be the signature's.
        self.manifest.write_bytes(manifest_text().replace(
            digest(FILES["index.html"]).encode(), b"0" * 64, 1))
        bad_sig = self.tmp / "bad.sig"
        bad_sig.write_bytes(b"\x00" * 64)

        result = subprocess.run(
            [str(SCRIPT), "--image", "breaker-web-fe:test",
             "--manifest", str(self.manifest), "--signature", str(bad_sig),
             "--keys", str(self.key_file)],
            capture_output=True, text=True, env=self.env)
        self.assertEqual(result.returncode, 1)
        self.assertIn("signature", result.stderr)
        self.assertNotIn("index.html", result.stderr,
                         "no file may be named before the signature verifies")

    def test_a_tampered_manifest_is_refused(self):
        # One byte of the manifest changes: the signature no longer covers it.
        data = self.manifest.read_bytes()
        self.manifest.write_bytes(data[:-1] + b"\r\n")
        result = self.verify()
        self.assertEqual(result.returncode, 1)
        self.assertIn("signature", result.stderr)

    def test_a_signature_from_an_unlisted_key_is_refused(self):
        other_dir = self.tmp / "other-keys"
        other_dir.mkdir()
        os.chmod(str(other_dir), 0o700)
        other_priv = other_dir / "priv.pem"
        self._run(["openssl", "genpkey", "-algorithm", "ED25519",
                   "-out", str(other_priv)])
        os.chmod(str(other_priv), 0o600)
        self.sign(self.manifest, self.signature, other_priv)

        result = self.verify()
        self.assertEqual(result.returncode, 1)
        self.assertIn("signature", result.stderr)

    def test_an_empty_key_file_fails_closed(self):
        self.key_file.write_text("", encoding="ascii")
        result = self.verify()
        self.assertEqual(result.returncode, 1)
        self.assertIn("empty", result.stderr)

    def test_a_malformed_key_line_is_refused(self):
        self.key_file.write_text("not-a-key\n", encoding="ascii")
        result = self.verify()
        self.assertEqual(result.returncode, 1)
        self.assertIn("well-formed", result.stderr)

    def test_a_key_of_the_wrong_length_is_refused(self):
        self.write_keys([b"short"])
        result = self.verify()
        self.assertEqual(result.returncode, 1)
        self.assertIn("well-formed", result.stderr)

    def test_any_listed_key_may_verify_the_signature(self):
        # Two keys listed; the signature is made by the second. Both must be
        # tried, so the first key's failure must not end the check.
        other_dir = self.tmp / "other-keys"
        other_dir.mkdir()
        os.chmod(str(other_dir), 0o700)
        second = other_dir / "priv.pem"
        self._run(["openssl", "genpkey", "-algorithm", "ED25519",
                   "-out", str(second)])
        os.chmod(str(second), 0o600)
        second_pub = other_dir / "pub.pem"
        self._run(["openssl", "pkey", "-in", str(second), "-pubout",
                   "-out", str(second_pub)])
        second_der = base64.b64decode(b"".join(
            line for line in second_pub.read_bytes().splitlines()
            if not line.startswith(b"-----")))
        self.write_keys([self.raw_key, second_der[-32:]])
        self.sign(self.manifest, self.signature, second)

        result = self.verify()
        self.assertEqual(result.returncode, 0, result.stderr)

    # -- the whole set ------------------------------------------------------
    def test_one_changed_byte_is_refused_and_names_the_file(self):
        victim = self.image_root / SERVED / "js" / "aesgcm.js"
        data = victim.read_bytes()
        # One byte changed, same length: 'l' -> '1'.
        victim.write_bytes(data.replace(b"seal", b"sea1", 1))
        result = self.verify()
        self.assertEqual(result.returncode, 1)
        self.assertIn("js/aesgcm.js", result.stderr)
        self.assertIn("hash", result.stderr)

    def test_a_file_in_the_image_the_manifest_does_not_list_is_refused(self):
        extra = self.image_root / SERVED / "50x.html"
        extra.write_bytes(b"<h1>50x</h1>\n")
        result = self.verify()
        self.assertEqual(result.returncode, 1)
        self.assertIn("50x.html", result.stderr)

    def test_a_manifest_line_with_no_file_is_refused(self):
        self.manifest.write_bytes(manifest_text(files=dict(
            FILES, **{"js/missing.js": b"gone\n"})))
        self.sign(self.manifest, self.signature, self.priv)
        result = self.verify()
        self.assertEqual(result.returncode, 1)
        self.assertIn("js/missing.js", result.stderr)

    def test_the_first_bad_file_is_the_one_named(self):
        # Two problems at once: the refusal names the first in sorted order.
        (self.image_root / SERVED / "js" / "aesgcm.js").write_bytes(b"changed\n")
        (self.image_root / SERVED / "000-extra.txt").write_bytes(b"x\n")
        result = self.verify()
        self.assertEqual(result.returncode, 1)
        self.assertIn("000-extra.txt", result.stderr)
        self.assertNotIn("aesgcm.js", result.stderr)

    # -- replay -------------------------------------------------------------
    def test_an_older_manifest_version_is_refused(self):
        result = self.verify("--installed-version", "1.2.3.5")
        self.assertEqual(result.returncode, 1)
        self.assertIn("older", result.stderr)

    def test_a_newer_installed_version_is_accepted(self):
        result = self.verify("--installed-version", "1.2.3.3")
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_the_same_version_is_accepted(self):
        result = self.verify("--installed-version", VERSION)
        self.assertEqual(result.returncode, 0, result.stderr)

    # -- the key change -----------------------------------------------------
    def test_a_key_file_change_is_refused_without_the_flag(self):
        other_dir = self.tmp / "other-keys"
        other_dir.mkdir()
        other_priv = other_dir / "priv.pem"
        self._run(["openssl", "genpkey", "-algorithm", "ED25519",
                   "-out", str(other_priv)])
        os.chmod(str(other_priv), 0o600)
        other_pub = other_dir / "pub.pem"
        self._run(["openssl", "pkey", "-in", str(other_priv), "-pubout",
                   "-out", str(other_pub)])
        other_der = base64.b64decode(b"".join(
            line for line in other_pub.read_bytes().splitlines()
            if not line.startswith(b"-----")))

        installed = digest(self.key_file.read_bytes())
        self.write_keys([other_der[-32:]])
        self.sign(self.manifest, self.signature, other_priv)

        result = self.verify("--installed-key-sha", installed)
        self.assertEqual(result.returncode, 1)
        self.assertIn("key file differs", result.stderr)

    def test_a_key_file_change_is_allowed_with_the_flag(self):
        other_dir = self.tmp / "other-keys"
        other_dir.mkdir()
        other_priv = other_dir / "priv.pem"
        self._run(["openssl", "genpkey", "-algorithm", "ED25519",
                   "-out", str(other_priv)])
        os.chmod(str(other_priv), 0o600)
        other_pub = other_dir / "pub.pem"
        self._run(["openssl", "pkey", "-in", str(other_priv), "-pubout",
                   "-out", str(other_pub)])
        other_der = base64.b64decode(b"".join(
            line for line in other_pub.read_bytes().splitlines()
            if not line.startswith(b"-----")))

        installed = digest(self.key_file.read_bytes())
        self.write_keys([other_der[-32:]])
        self.sign(self.manifest, self.signature, other_priv)

        result = self.verify("--installed-key-sha", installed,
                             "--allow-web-key-change")
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_an_unchanged_key_file_is_accepted_with_the_flag_too(self):
        installed = digest(self.key_file.read_bytes())
        result = self.verify("--installed-key-sha", installed,
                             "--allow-web-key-change")
        self.assertEqual(result.returncode, 0, result.stderr)

    # -- the unsigned escape hatch ------------------------------------------
    def test_allow_unsigned_web_warns_every_time_and_skips_the_signature(self):
        # A valid manifest with a signature nobody signed: without the flag it
        # refuses, with the flag it passes and warns.
        bad_sig = self.tmp / "garbage.sig"
        bad_sig.write_bytes(b"\x00" * 64)
        argv = [str(SCRIPT), "--image", "breaker-web-fe:test",
                "--manifest", str(self.manifest), "--signature", str(bad_sig),
                "--keys", str(self.key_file)]

        refused = subprocess.run(argv, capture_output=True, text=True, env=self.env)
        self.assertEqual(refused.returncode, 1)

        warned = subprocess.run(argv + ["--allow-unsigned-web"],
                                capture_output=True, text=True, env=self.env)
        self.assertEqual(warned.returncode, 0, warned.stderr)
        self.assertIn("WARNING", warned.stderr)
        # Loud EVERY time, not once: a second run warns again.
        again = subprocess.run(argv + ["--allow-unsigned-web"],
                               capture_output=True, text=True, env=self.env)
        self.assertEqual(again.returncode, 0, again.stderr)
        self.assertIn("WARNING", again.stderr)

    def test_without_the_flag_a_missing_signature_is_refused(self):
        missing = self.tmp / "absent.sig"
        result = subprocess.run(
            [str(SCRIPT), "--image", "breaker-web-fe:test",
             "--manifest", str(self.manifest), "--signature", str(missing),
             "--keys", str(self.key_file)],
            capture_output=True, text=True, env=self.env)
        self.assertEqual(result.returncode, 1)
        self.assertIn("signature", result.stderr)

    # -- usage --------------------------------------------------------------
    def test_usage_errors_exit_two(self):
        cases = [
            ([], "--image is required"),
            (["--image", "x"], "--manifest is required"),
            (["--image", "x", "--manifest", str(self.manifest)],
             "--signature is required"),
            (["--image", "x", "--manifest", str(self.manifest),
              "--signature", str(self.signature)], "--keys is required"),
            (["--image", "x", "--manifest", str(self.manifest),
              "--signature", str(self.signature), "--keys", str(self.key_file),
              "--bogus"], "unknown argument"),
        ]
        for argv, expected in cases:
            result = subprocess.run([str(SCRIPT)] + argv, capture_output=True,
                                    text=True, env=self.env)
            self.assertEqual(result.returncode, 2, "case %r" % argv)
            self.assertIn(expected, result.stderr)

    def test_a_malformed_installed_version_is_a_usage_error(self):
        result = self.verify("--installed-version", "1.2.x")
        self.assertEqual(result.returncode, 2)
        self.assertIn("installed-version", result.stderr)

    def test_a_malformed_installed_key_sha_is_a_usage_error(self):
        result = self.verify("--installed-key-sha", "nope")
        self.assertEqual(result.returncode, 2)
        self.assertIn("installed-key-sha", result.stderr)

    def test_the_script_is_mode_0755_like_its_siblings(self):
        mode = stat.S_IMODE(os.stat(str(SCRIPT)).st_mode)
        self.assertEqual(mode, 0o755, "expected 0o755, got %o" % mode)

    # -- the producer and the consumer agree on the signature format ----------
    def test_write_web_manifest_chains_into_verify_web_manifest(self):
        # The REAL producer (write-web-manifest.py, which stores the canonical
        # base64 signature) chains into the REAL consumer (verify-web-manifest.sh)
        # over a stub image of the same served tree. This is the test that was
        # RED before the verifier decoded the base64 into the raw bytes openssl
        # needs: the producer and the consumer were each tested against a format
        # the other does not use, so every real release would have been refused.
        spec = importlib.util.spec_from_file_location("write_web_manifest", str(WRITE))
        if spec is None or spec.loader is None:
            self.fail("write-web-manifest.py cannot be loaded")
        wwm = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(wwm)
        entries = wwm.served_tree()
        self.assertGreater(len(entries), 0)

        # A stub image of the SAME tree the producer hashed.
        image_root = self.tmp / "chain-image-root"
        for rel, data in entries:
            path = image_root / SERVED / rel
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)

        manifest = self.tmp / "chain-manifest.txt"
        signature = self.tmp / "chain-signature.sig"
        gen = subprocess.run(
            ["python3", str(WRITE), "--version-name", VERSION,
             "--out", str(manifest), "--sig-out", str(signature),
             "--key-file", str(self.priv)],
            capture_output=True, text=True, env=self.env)
        self.assertEqual(gen.returncode, 0, gen.stderr)

        # The signature file is what the producer writes: one canonical base64
        # line of 64 bytes plus a line feed, 89 bytes.
        self.assertEqual(len(signature.read_bytes()), 89,
                         "the producer writes the canonical base64 signature")

        env = dict(self.env)
        env["STUB_IMAGE_ROOT"] = str(image_root)
        result = subprocess.run(
            [str(SCRIPT), "--image", "breaker-web-fe:test",
             "--manifest", str(manifest), "--signature", str(signature),
             "--keys", str(self.key_file)],
            capture_output=True, text=True, env=env)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), "%d files verified" % len(entries))


if __name__ == "__main__":
    unittest.main()