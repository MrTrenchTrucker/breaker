#!/usr/bin/env python3
"""Release build checks for the Breaker app (issue #719).

The release-build workflow (.github/workflows/release-build.yml) runs this on
the UNSIGNED release APK it builds. Signing is never done in CI: each server
signs the app it serves with server/modules/deploy/scripts/sign-apk.sh
(docs/10-release-checklist.md).

    python3 tools/release_check.py version --tag app-vA.B.C.D --build-file android/app/build.gradle.kts
    python3 tools/release_check.py apk --apk FILE --badging FILE --build-file FILE [--expect-keys | --expect-no-keys]

version: the tag is app-vA.B.C.D (four numeric parts, ADR-011 amendment
  2026-11-05); the build file assigns versionCode a whole number exactly once
  and versionName a plain text exactly once (the same shape BuildFileGateTest
  pins); versionName is A.B.C.D and equals the tag after app-v; versionCode is
  2 or more (the first app tag is app-v0.0.0.1 with versionCode 2).

apk: --badging is the text of `aapt2 dump badging FILE`. The package is
  dev.breaker.dictation; the APK's versionCode and versionName are the build
  file's; it is not debuggable; native code is arm64-v8a only (the badging and
  the lib/ folders agree); assets/update_keys.txt is present with one canonical
  base64 key of 32 bytes on each line when --expect-keys is given, and absent
  otherwise (--expect-no-keys asks for that by name: the published release APK
  holds no update key, each server stamps its own); it is UNSIGNED (no
  META-INF/*.RSA, *.DSA, *.EC or *.SF file and no APK Signing Block before the
  central directory); no name is there twice; every stored entry's data starts
  on a 4-byte boundary, and that of a stored .so file on a 4096-byte page (what
  zipalign -c -p 4 checks). A server refuses an APK that fails one of these.

Exit 0 when every check passes (one "ok" line on stdout), 1 when any fails (one
line per problem on stderr), 2 for a usage error. Stdlib only, Python 3.11+.
"""

import argparse
import base64
import re
import struct
import sys
import zipfile

APPLICATION_ID = "dev.breaker.dictation"
ABI = "arm64-v8a"
KEY_ASSET = "assets/update_keys.txt"
FIRST_VERSION_CODE = 2
PAGE = 4096
TAG_RE = re.compile(r"^app-v(\d{1,9}\.\d{1,9}\.\d{1,9}\.\d{1,9})$")
NAME_RE = re.compile(r"^\d{1,9}\.\d{1,9}\.\d{1,9}\.\d{1,9}$")
SIG_FILE_RE = re.compile(r"^META-INF/[^/]+\.(RSA|DSA|EC|SF)$", re.IGNORECASE)
SIG_BLOCK_MAGIC = b"APK Sig Block 42"


def strip_comments(text):
    """The Kotlin text with // and /* */ comments blanked out (string
    literals kept), so a word in a comment is never counted."""
    out = []
    i, n = 0, len(text)
    in_string = False
    while i < n:
        c = text[i]
        if in_string:
            out.append(c)
            if c == "\\" and i + 1 < n:
                out.append(text[i + 1])
                i += 2
                continue
            if c == '"':
                in_string = False
            i += 1
        elif c == '"':
            in_string = True
            out.append(c)
            i += 1
        elif text.startswith("//", i):
            end = text.find("\n", i)
            i = n if end < 0 else end
        elif text.startswith("/*", i):
            end = text.find("*/", i + 2)
            i = n if end < 0 else end + 2
        else:
            out.append(c)
            i += 1
    return "".join(out)


def read_literals(text):
    """(versionCode, versionName) from the build file text; either is None
    when it is not assigned a plain literal exactly once."""
    code = strip_comments(text)
    code_value = None
    if len(re.findall(r"\bversionCode\b", code)) == 1:
        m = re.findall(r"\bversionCode\s*=\s*(\d+)\s*$", code, re.MULTILINE)
        if len(m) == 1:
            code_value = int(m[0])
    name_value = None
    if len(re.findall(r"\bversionName\b", code)) == 1:
        m = re.findall(r'\bversionName\s*=\s*"([^"\\\n]*)"\s*$', code, re.MULTILINE)
        if len(m) == 1 and m[0].strip():
            name_value = m[0]
    return code_value, name_value


def literal_problems(text):
    """Problems with the two version literals alone (no tag)."""
    problems = []
    code, name = read_literals(text)
    if code is None:
        problems.append("versionCode is not assigned a whole number exactly once")
    elif code < FIRST_VERSION_CODE:
        problems.append("versionCode %d is below %d, the first release's code (ADR-011)"
                        % (code, FIRST_VERSION_CODE))
    if name is None:
        problems.append("versionName is not assigned a plain text exactly once")
    elif not NAME_RE.match(name):
        problems.append("versionName %s is not four numeric parts A.B.C.D" % name)
    return problems


def version_problems(tag, text):
    """Problems with a release tag against the build file text."""
    problems = []
    m = TAG_RE.match(tag)
    if not m:
        problems.append("the tag is not app-vA.B.C.D (four numeric parts): %s" % tag)
    problems.extend(literal_problems(text))
    _, name = read_literals(text)
    if m and name is not None and m.group(1) != name:
        problems.append("the tag %s does not match versionName %s" % (tag, name))
    return problems


def parse_badging(badging):
    """(package, versionCode, versionName, debuggable, native-code or None)
    from `aapt2 dump badging` text; package is None without a package line."""
    package = code = name = native = None
    debuggable = False
    for line in badging.splitlines():
        if line.startswith("package:"):
            fields = dict(re.findall(r"(\w+)='([^']*)'", line))
            package = fields.get("name")
            code = fields.get("versionCode")
            name = fields.get("versionName")
        elif line.strip() == "application-debuggable":
            debuggable = True
        elif line.startswith("native-code:"):
            native = line[len("native-code:"):].strip()
    return package, code, name, debuggable, native


def _key_line_ok(line):
    try:
        raw = base64.b64decode(line, validate=True)
    except ValueError:
        return False
    return len(raw) == 32 and base64.b64encode(raw).decode("ascii") == line


def _zip_problems(path, expect_keys, expect_no_keys):
    problems = []
    with open(path, "rb") as fh:
        data = fh.read()
    try:
        zf = zipfile.ZipFile(path)
    except (zipfile.BadZipFile, OSError):
        return ["the APK is not a readable zip"]
    with zf:
        names = zf.namelist()
        for name in sorted(set(names)):
            if names.count(name) > 1:
                problems.append("the APK holds the name %s twice" % name)
        for info in zf.infolist():
            if SIG_FILE_RE.match(info.filename):
                problems.append("the APK has a v1 (JAR) signature file %s" % info.filename)
            if info.filename.startswith("lib/"):
                parts = info.filename.split("/")
                if len(parts) > 2 and parts[1] != ABI:
                    abi_problem = "the APK carries native code for %s" % parts[1]
                    if abi_problem not in problems:
                        problems.append(abi_problem)
            if info.compress_type == zipfile.ZIP_STORED and not info.is_dir():
                local = info.header_offset
                if data[local:local + 4] != b"PK\x03\x04":
                    problems.append("the local header of %s is not where the directory says" % info.filename)
                    continue
                name_len, extra_len = struct.unpack("<HH", data[local + 26:local + 30])
                start = local + 30 + name_len + extra_len
                if start % 4:
                    problems.append("stored entry %s is not 4-byte aligned" % info.filename)
                elif start % PAGE and info.filename.endswith(".so"):
                    problems.append("stored library %s is not on a %d-byte page" % (info.filename, PAGE))
        if expect_keys:
            if KEY_ASSET not in names:
                problems.append("%s is missing, but a key file was given" % KEY_ASSET)
            else:
                text = zf.read(KEY_ASSET).decode("utf-8", "replace")
                lines = [l.strip() for l in text.split("\n")]
                lines = [l for l in lines if l and not l.startswith("#")]
                if not lines or not all(_key_line_ok(l) for l in lines):
                    problems.append("%s has a line that is not a base64 key of 32 bytes" % KEY_ASSET)
        elif expect_no_keys and KEY_ASSET in names:
            problems.append("%s is present, but the release APK holds no update key" % KEY_ASSET)
        elif KEY_ASSET in names:
            problems.append("%s is present, but no key file was given" % KEY_ASSET)
    eocd = data.rfind(b"PK\x05\x06")
    if eocd >= 0 and eocd + 20 <= len(data):
        cd_offset = struct.unpack("<I", data[eocd + 16:eocd + 20])[0]
        if cd_offset >= 16 and data[cd_offset - 16:cd_offset] == SIG_BLOCK_MAGIC:
            problems.append("the APK has an APK Signing Block: it is signed, expected UNSIGNED")
    return problems


def apk_problems(apk_path, badging, build_text, expect_keys, expect_no_keys=False):
    """Problems with an unsigned release APK."""
    problems = []
    code, name = read_literals(build_text)
    package, apk_code, apk_name, debuggable, native = parse_badging(badging)
    if package is None:
        problems.append("the badging has no package line")
    else:
        if package != APPLICATION_ID:
            problems.append("package is %s, expected %s" % (package, APPLICATION_ID))
        if code is None or apk_code != str(code):
            problems.append("the APK's versionCode %s is not the build file's %s" % (apk_code, code))
        if name is None or apk_name != name:
            problems.append("the APK's versionName %s is not the build file's %s" % (apk_name, name))
    if debuggable:
        problems.append("the APK is debuggable")
    if native is not None and native != "'%s'" % ABI:
        problems.append("native code is %s, expected only %s" % (native, ABI))
    problems.extend(_zip_problems(apk_path, expect_keys, expect_no_keys))
    return problems


def main(argv=None):
    parser = argparse.ArgumentParser(prog="release_check.py", description=__doc__.split("\n")[0])
    sub = parser.add_subparsers(dest="command", required=True)
    v = sub.add_parser("version", help="check a release tag against the build file")
    v.add_argument("--tag", required=True)
    v.add_argument("--build-file", required=True)
    a = sub.add_parser("apk", help="check an unsigned release APK")
    a.add_argument("--apk", required=True)
    a.add_argument("--badging", required=True)
    a.add_argument("--build-file", required=True)
    keys = a.add_mutually_exclusive_group()
    keys.add_argument("--expect-keys", action="store_true")
    keys.add_argument("--expect-no-keys", action="store_true")
    args = parser.parse_args(argv)

    with open(args.build_file, encoding="utf-8") as fh:
        build_text = fh.read()
    if args.command == "version":
        problems = version_problems(args.tag, build_text)
        ok = "version ok: %s (versionCode %s)" % (read_literals(build_text)[1], read_literals(build_text)[0])
    else:
        with open(args.badging, encoding="utf-8") as fh:
            badging = fh.read()
        problems = apk_problems(args.apk, badging, build_text, args.expect_keys, args.expect_no_keys)
        code, name = read_literals(build_text)
        ok = "apk ok: %s %s (versionCode %s), unsigned, %s only%s" % (
            APPLICATION_ID, name, code, ABI,
            ", update keys present" if args.expect_keys else ", no update key" if args.expect_no_keys else "")
    for p in problems:
        print("release_check.py: %s" % p, file=sys.stderr)
    if problems:
        return 1
    print(ok)
    return 0


if __name__ == "__main__":
    sys.exit(main())
