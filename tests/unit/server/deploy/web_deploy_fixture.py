"""Shared fixture for the deploy tests whose scripts verify the website
manifest before the swap (install.sh step 7b, update.sh step 6b).

One fixture, three users: test_install.py, test_update.py and
test_install_code.py. Inside the caller's temp dir it builds:

  - a throwaway Ed25519 signing key pair, generated AT TEST RUN TIME in a
    private 0700 dir, mode 600, never printed and never committed;
  - a fixture web tree standing in for the image's served root;
  - a manifest + signature over that tree;
  - the key file the deploy scripts read (the update_keys.txt format);
  - the env the stub docker needs to answer `create` and `cp`.

Using it changes FIXTURES only: no existing assertion is changed or removed.
The stub answers the verify step's docker calls WITHOUT logging them, so the
stub log every existing test reads stays byte-identical.
"""

import base64
import hashlib
import os
import shutil
import subprocess
from pathlib import Path

SERVED_ROOT = "/usr/share/nginx/html"
MANIFEST_VERSION = "1.2.3.4"

# A small served tree: deep enough to exercise nesting and the whole-set
# compare, small enough to reason about.
WEB_FILES = {
    "index.html": b"<html>index</html>\n",
    "signin.html": b"<html>signin</html>\n",
    "js/site-page.js": b"export function boot(){}\n",
    "css/site.css": b"body{}\n",
}

# The docker stub cases the verify step needs. Prepended after the shebang of
# each test file's STUB_DOCKER, so they answer before the original cases run
# and are NOT logged: the stub log stays byte-identical for existing tests.
WEB_DOCKER_CASES = """case " $* " in
    *" create "*)
        printf '%s\\n' "$STUB_CONTAINER_ID"
        exit "${STUB_CREATE_RC:-0}"
        ;;
    *" cp "*)
        _web_src="${2#*:}"
        _web_dst="$3"
        mkdir -p "$_web_dst"
        cp -R "$STUB_IMAGE_ROOT${_web_src}/." "$_web_dst/"
        exit "${STUB_CP_RC:-0}"
        ;;
    *" rm -f "*)
        exit 0
        ;;
esac
"""


def with_web_cases(stub):
    """Return `stub` with the verify step's docker cases prepended after the
    shebang. The original stub is otherwise untouched."""
    lines = stub.split("\n")
    return lines[0] + "\n" + WEB_DOCKER_CASES + "\n" + "\n".join(lines[1:])


def _run(argv):
    result = subprocess.run(argv, capture_output=True, text=True)
    if result.returncode != 0:
        raise RuntimeError("fixture setup failed: %s" % " ".join(argv))
    return result


class WebFixture:
    """The manifest, signature, key file and stub-docker env the deploy
    scripts need to verify a release."""

    def __init__(self, tmp):
        self.tmp = Path(tmp)

        # Throwaway signing key, mode 600, never printed.
        self.key_dir = self.tmp / "web-keys"
        self.key_dir.mkdir()
        os.chmod(str(self.key_dir), 0o700)
        self.priv = self.key_dir / "priv.pem"
        self.pub = self.key_dir / "pub.pem"
        _run(["openssl", "genpkey", "-algorithm", "ED25519",
              "-out", str(self.priv)])
        os.chmod(str(self.priv), 0o600)
        _run(["openssl", "pkey", "-in", str(self.priv), "-pubout",
              "-out", str(self.pub)])
        der = base64.b64decode(b"".join(
            line for line in self.pub.read_bytes().splitlines()
            if not line.startswith(b"-----")))
        self.raw_key = der[-32:]

        # The fake image root: the served tree lives under SERVED_ROOT. The
        # join must be RELATIVE: an absolute SERVED_ROOT would discard
        # image_root and write to the real system path.
        self.image_root = self.tmp / "web-image-root"
        served_rel = SERVED_ROOT.lstrip("/")
        for rel, data in WEB_FILES.items():
            path = self.image_root / served_rel / rel
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)

        # The manifest over that tree, and its signature.
        self.manifest = self.tmp / "web-manifest.txt"
        lines = [MANIFEST_VERSION]
        for rel in sorted(WEB_FILES):
            lines.append("%s %s" % (rel, hashlib.sha256(WEB_FILES[rel]).hexdigest()))
        self.manifest.write_text("\n".join(lines) + "\n", encoding="ascii")
        self.signature = self.tmp / "web-manifest.sig"
        # Sign the way production does: sign-manifest.sh prints the canonical
        # base64 signature, which is what write-web-manifest.py stores and what
        # verify-web-manifest.sh decodes. The fixture format IS the producer
        # format, so the tests exercise the shipped path, not a raw signature.
        signer = (Path(__file__).resolve().parents[4] / "server" / "modules"
                  / "deploy" / "scripts" / "sign-manifest.sh")
        result = _run(["sh", str(signer), "--key-file", str(self.priv),
                       "--message-file", str(self.manifest)])
        self.signature.write_text(result.stdout, encoding="ascii")

        # The key file the deploy scripts read: one canonical base64 key of
        # 32 bytes per line, the update_keys.txt format.
        self.key_file = self.tmp / "web-update-keys.txt"
        self.key_file.write_text(
            base64.b64encode(self.raw_key).decode("ascii") + "\n",
            encoding="ascii")

        self.container_id = "deadbeefcafe1234"
        self.state_file = self.tmp / "web-update-state"

    def key_sha(self):
        return hashlib.sha256(self.key_file.read_bytes()).hexdigest()

    def env(self):
        """The env the stub docker and the deploy scripts need."""
        return {
            "STUB_CONTAINER_ID": self.container_id,
            "STUB_IMAGE_ROOT": str(self.image_root),
            "BREAKER_WEB_STATE_FILE": str(self.state_file),
        }

    def install_into(self, checkout):
        """Put the three release files into a clone source so the git stub
        carries them into the staging checkout."""
        dest = Path(checkout) / "server" / "modules" / "deploy"
        dest.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(self.manifest, dest / "web-manifest.txt")
        shutil.copyfile(self.signature, dest / "web-manifest.sig")
        shutil.copyfile(self.key_file, dest / "web-update-keys.txt")

    def defaults_into(self, bin_dir):
        """Write the three release files as STUB_BIN defaults so the git stub's
        clone case can copy them into the staging checkout."""
        bin_dir = Path(bin_dir)
        shutil.copyfile(self.manifest, bin_dir / "default-web-manifest.txt")
        shutil.copyfile(self.signature, bin_dir / "default-web-manifest.sig")
        shutil.copyfile(self.key_file, bin_dir / "default-web-update-keys.txt")

    def write_state(self, version="1.2.3.3"):
        """Write an installed-anchor state file: an older version and the
        key sha of the release being installed, so verify passes."""
        self.state_file.write_text("%s\n%s\n" % (version, self.key_sha()),
                                  encoding="ascii")