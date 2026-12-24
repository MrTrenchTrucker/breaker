#!/usr/bin/env python3
"""write-web-manifest.py - build and sign the website manifest for one release.

The manifest is the signed list of every file the website serves. It is committed
at the release tag as server/modules/deploy/web-manifest.txt with the signature
beside it, and install.sh/update.sh check the files inside the pulled web-fe image
against it BEFORE the swap.

    write-web-manifest.py --version-name A.B.C.D --out FILE --sig-out FILE2
                          [--key-file PATH]

The manifest text is ONE version line then one line per served file, sorted by
path:

    <version>
    <relative path> <64 lowercase hex sha256>

The served tree is the four copies the web-fe image recipe makes
(server/modules/deploy/images/web-fe/Dockerfile):

  1. server/modules/web-fe/src/main/resources/web/  -> the site root
  2. the vendored noble libraries                    -> js/vendor/<lib>/
  3. shared/modules/info-pages/.../info-pages/       -> js/info-pages/
     (and the repository's NOTICE                    -> js/info-pages/NOTICE.txt)
  4. shared/modules/ui-tokens/.../tokens.css         -> css/tokens.css

The vendor copy reuses the ONE mapping table in tools/assemble_weblibs_test_tree.py
(COPY_MAPPING, REWRITE_LIB, REWRITES) so the hashed bytes are the bytes the build
copies, including the four noble-curves import rewrites. The sources are not changed.

ONE signature covers the whole manifest text: the version line is inside the signed
bytes, so an older signed list cannot be presented as this release. The signing is
done by the sibling sign-manifest.sh with the same owner Ed25519 key; this script
never reads, copies or prints a key, and never builds a signature itself.

Rules (each one refuses with exit 1, a fixed reason on stderr, no input echoed):
  --version-name   four numeric parts A.B.C.D, each 1 to 9 digits (the same rule
                   write-manifest.sh applies, so the two manifests agree).
  --out            its directory exists; the target does not exist (no clobber)
                   and is not a symlink; not a directory name.
  --sig-out        the same rules, and it must not be the same path as --out.
  --key-file       passed on to the signer only when given; without it the signer's
                   own BREAKER_MANIFEST_KEY_FILE applies.

Both files are written atomically (a temp file in the target directory, then mv);
a trap on EXIT HUP INT TERM removes the temp files on every failure path. Mode
0644. POSIX-compatible Python 3, stdlib only.

Exit: 0 ok, 1 refused, 2 usage error.
"""
import argparse
import hashlib
import importlib.util
import os
import re
import stat
import subprocess
import sys
import tempfile

ME = "write-web-manifest.py"
# This file lives at <root>/server/modules/deploy/scripts/, so the root is four
# levels up from the directory holding it.
HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", "..", "..", ".."))
WEB_SRC = os.path.join(ROOT, "server", "modules", "web-fe", "src", "main", "resources", "web")
WEBLIBS = os.path.join(ROOT, "shared", "modules", "web-libs")
TOKENS_CSS = os.path.join(ROOT, "shared", "modules", "ui-tokens", "src", "main", "resources", "tokens.css")
HELPER = os.path.join(ROOT, "tools", "assemble_weblibs_test_tree.py")
SIGNER = os.path.join(ROOT, "server", "modules", "deploy", "scripts", "sign-manifest.sh")

VERSION_RE = re.compile(r"[0-9]{1,9}(\.[0-9]{1,9}){3}")
HEX_RE = re.compile(r"[0-9a-f]{64}")
SIG_RE = re.compile(r"[A-Za-z0-9+/]{86}==")


class Refuse(Exception):
    pass


def _helper():
    spec = importlib.util.spec_from_file_location("assemble_weblibs_test_tree", HELPER)
    if spec is None or spec.loader is None:
        raise Refuse("the served-tree tables cannot be loaded")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def served_tree():
    """[(relative served path, bytes)] for every file the website serves, sorted by path.

    The same four copies the web-fe image recipe makes, with the vendor bytes taken
    from the shared mapping table so the noble-curves rewrites are applied.
    """
    helper = _helper()
    out = []

    # 1. the site root: every file under web/, exactly as the recipe copies it.
    for dirpath, dirnames, filenames in os.walk(WEB_SRC):
        dirnames.sort()
        for name in sorted(filenames):
            full = os.path.join(dirpath, name)
            rel = os.path.relpath(full, WEB_SRC).replace(os.sep, "/")
            with open(full, "rb") as fh:
                out.append((rel, fh.read()))

    # 2. the vendored libraries: the mapping table, the rewrites applied.
    for sub_module, vendor_lib in helper.COPY_MAPPING:
        src = os.path.join(helper.WEBLIBS, sub_module)
        rewritten = {}
        if sub_module == helper.REWRITE_LIB:
            named = sorted({path for path, _old, _new in helper.REWRITES})
            rewritten = helper.apply_rewrites(
                {path: helper._read_text(os.path.join(src, *path.split("/"))) for path in named})
        for rel in helper._vendor_files(sub_module):
            url = "js/vendor/" + vendor_lib + "/" + rel
            if rel in rewritten:
                out.append((url, rewritten[rel].encode("utf-8")))
            else:
                with open(os.path.join(src, *rel.split("/")), "rb") as fh:
                    out.append((url, fh.read()))

    # 3. the information pages, served at js/info-pages/.
    for path, source in helper.served_info_pages():
        with open(source, "rb") as fh:
            out.append((path, fh.read()))

    # 4. the shared design tokens, served at css/tokens.css.
    with open(TOKENS_CSS, "rb") as fh:
        out.append(("css/tokens.css", fh.read()))

    out.sort(key=lambda pair: pair[0])
    return out


def manifest_text(version, entries):
    """The manifest text: the version line, then one sorted line per served file."""
    lines = [version]
    for rel, data in entries:
        lines.append("%s %s" % (rel, hashlib.sha256(data).hexdigest()))
    return ("\n".join(lines) + "\n").encode("ascii")


def check_out_path(path, other=None):
    """The output path rules write-manifest.sh applies, plus: not the other file."""
    if path == "" or path.endswith(os.sep):
        raise Refuse("the output path is a directory name")
    directory = os.path.dirname(os.path.abspath(path))
    if not os.path.isdir(directory):
        raise Refuse("the output directory does not exist")
    if os.path.islink(path):
        raise Refuse("the output path is a symlink")
    if os.path.exists(path):
        raise Refuse("the output file already exists")
    if other is not None and os.path.abspath(path) == os.path.abspath(other):
        raise Refuse("the manifest and the signature cannot be the same file")


def sign(manifest_bytes, key_file):
    """Hand the manifest bytes to the sibling signer and take back the signature."""
    if not os.path.isfile(SIGNER):
        raise Refuse("the signer is missing")
    with tempfile.NamedTemporaryFile(prefix="web-manifest-msg.", suffix=".bin", delete=False) as handle:
        message = handle.name
    try:
        with open(message, "wb") as fh:
            fh.write(manifest_bytes)
        command = ["sh", SIGNER, "--message-file", message]
        if key_file:
            command += ["--key-file", key_file]
        result = subprocess.run(command, capture_output=True, text=True)
    finally:
        try:
            os.unlink(message)
        except OSError:
            pass
    if result.returncode != 0:
        raise Refuse("the signer refused")
    signature = result.stdout.strip()
    if SIG_RE.fullmatch(signature) is None:
        raise Refuse("the signer printed no 88 character signature")
    return signature


def write_atomic(path, data):
    """Write the file through a temp file in its directory, then move it into place."""
    directory = os.path.dirname(os.path.abspath(path))
    handle, temp = tempfile.mkstemp(prefix=".write-web-manifest.", dir=directory)
    try:
        with os.fdopen(handle, "wb") as fh:
            fh.write(data)
        os.chmod(temp, stat.S_IRUSR | stat.S_IWUSR | stat.S_IRGRP | stat.S_IROTH)
        os.replace(temp, path)
    except BaseException:
        try:
            os.unlink(temp)
        except OSError:
            pass
        raise


def run(argv):
    parser = argparse.ArgumentParser(add_help=False)
    parser.add_argument("--version-name")
    parser.add_argument("--out")
    parser.add_argument("--sig-out")
    parser.add_argument("--key-file")
    try:
        args = parser.parse_args(argv)
    except SystemExit:
        raise Refuse("the arguments could not be read")
    if not args.version_name or not args.out or not args.sig_out:
        raise Refuse("--version-name, --out and --sig-out are required")
    if VERSION_RE.fullmatch(args.version_name) is None:
        raise Refuse("the version name is not four numeric parts")

    check_out_path(args.out, args.sig_out)
    check_out_path(args.sig_out, args.out)

    entries = served_tree()
    if not entries:
        raise Refuse("the served tree is empty")
    paths = [rel for rel, _ in entries]
    if len(set(paths)) != len(paths):
        raise Refuse("the served tree has a duplicate path")

    text = manifest_text(args.version_name, entries)
    signature = sign(text, args.key_file)
    write_atomic(args.out, text)
    write_atomic(args.sig_out, (signature + "\n").encode("ascii"))
    return len(entries)


def main(argv):
    try:
        count = run(argv)
    except Refuse as exc:
        sys.stderr.write("%s: refused: %s\n" % (ME, exc))
        return 1
    except Exception:
        sys.stderr.write("%s: refused: the inputs could not be checked\n" % ME)
        return 1
    sys.stdout.write("%d served files listed\n" % count)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
