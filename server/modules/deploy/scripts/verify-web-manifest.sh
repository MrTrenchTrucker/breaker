#!/usr/bin/env sh
# verify-web-manifest.sh - refuse a website swap when the files differ from the manifest.
#
# Usage:
#   verify-web-manifest.sh --image NAME --manifest FILE --signature FILE --keys FILE
#                          [--installed-version V] [--installed-key-sha HEX]
#                          [--allow-unsigned-web] [--allow-web-key-change]
#
# stdout: one line "<N> files verified" on success, nothing otherwise.
# Exit:   0 ok, 1 refused (stderr: "verify-web-manifest.sh: refused: <fixed
#         reason>", no input text is echoed), 2 usage error.
#
# WHEN THE SIGNATURE IS CHECKED. The signature is checked unless
# --allow-unsigned-web is given. install.sh, update.sh and rollback.sh give it by
# themselves while neither the release nor the installed state names a website
# key (deploy_web_keyless in deploy-common.sh); the key list of this repository,
# web-update-keys.txt, is empty. Without the check only the file hashes are
# compared with the manifest, and nobody vouches for the manifest. When neither
# side names a key and the release has neither a manifest nor a signature file,
# the three scripts do not run this one, and nothing is compared.
#
# ORDER, AND WHY. A signature that is checked is checked BEFORE any line of the
# manifest is read, so the hashes of a refused manifest are never used. Then the
# replay check, then the key-change check, then the whole-set compare against
# the files inside the image. A refusal names the FIRST bad file and nothing
# else: one plain line, no swap, the old version keeps running.
#
# The image is read WITHOUT ever running it. `docker create` prints a container
# id, `docker cp` copies the served root out into a private temp dir, and a trap
# removes that container on EVERY exit path by the exact id docker create
# printed, and the temp dir with it.
#
# The served root is /usr/share/nginx/html, fixed by the web-fe image recipe
# (server/modules/deploy/images/web-fe/Dockerfile:37-39), which copies the site
# root, the vendored library copy and the shared tokens file there.
#
# The key file is the server-side pin, the same format as update_keys.txt: one
# canonical base64 key of 32 bytes per line. An absent key file is always
# refused. One without a key is refused when the signature is checked. Each key is
# turned into a PEM public key by prefixing the raw 32 bytes with the Ed25519 SPKI
# header 302a300506032b6570032100 and base64-ing the whole 44-byte DER; openssl
# then verifies the signature over the manifest's exact bytes. A signature is
# valid if ANY listed key verifies it.
#
# --allow-unsigned-web skips the signature check and prints a loud warning EVERY
# time. Whoever starts install.sh or update.sh can also give it by hand.
# --allow-web-key-change is for a deliberate key rotation: it allows the incoming
# key file to differ from the installed one. Without it, a differing key file
# refuses.
#
# The trust anchor is what was INSTALLED, never the incoming checkout:
# --installed-version and --installed-key-sha come from the caller's state, which
# the incoming release cannot write.
#
# POSIX sh. Needs docker, openssl, python3, sha256sum, mktemp.

umask 077
me="verify-web-manifest.sh"
SERVED_ROOT="/usr/share/nginx/html"

usage_error() {
    printf '%s: %s\n' "$me" "$1" >&2
    exit 2
}

refuse() {
    printf '%s: refused: %s\n' "$me" "$1" >&2
    exit 1
}

image=""
manifest=""
signature=""
keys=""
installed_version=""
installed_key_sha=""
allow_unsigned=0
allow_key_change=0

while [ $# -gt 0 ]; do
    case "$1" in
        --image)
            [ $# -ge 2 ] || usage_error "--image requires a value"
            image="$2"; shift 2 ;;
        --manifest)
            [ $# -ge 2 ] || usage_error "--manifest requires a value"
            manifest="$2"; shift 2 ;;
        --signature)
            [ $# -ge 2 ] || usage_error "--signature requires a value"
            signature="$2"; shift 2 ;;
        --keys)
            [ $# -ge 2 ] || usage_error "--keys requires a value"
            keys="$2"; shift 2 ;;
        --installed-version)
            [ $# -ge 2 ] || usage_error "--installed-version requires a value"
            installed_version="$2"; shift 2 ;;
        --installed-key-sha)
            [ $# -ge 2 ] || usage_error "--installed-key-sha requires a value"
            installed_key_sha="$2"; shift 2 ;;
        --allow-unsigned-web)
            allow_unsigned=1; shift ;;
        --allow-web-key-change)
            allow_key_change=1; shift ;;
        *)
            usage_error "unknown argument: $1" ;;
    esac
done

[ -n "$image" ] || usage_error "--image is required"
[ -n "$manifest" ] || usage_error "--manifest is required"
[ -n "$signature" ] || usage_error "--signature is required"
[ -n "$keys" ] || usage_error "--keys is required"

for _pair in "manifest:$manifest" "signature:$signature" "keys:$keys"; do
    _path="${_pair#*:}"
    [ -L "$_path" ] && refuse "the ${_pair%%:*} file is a link"
    [ -f "$_path" ] || refuse "the ${_pair%%:*} file is missing or not a regular file"
done

if [ -n "$installed_version" ]; then
    case "$installed_version" in
        *[!0-9.]*|"") usage_error "--installed-version is not four numeric parts" ;;
    esac
fi
if [ -n "$installed_key_sha" ]; then
    case "$installed_key_sha" in
        *[!0-9a-f]*) usage_error "--installed-key-sha is not lowercase hex" ;;
    esac
    [ "${#installed_key_sha}" -eq 64 ] || usage_error "--installed-key-sha is not 64 hex digits"
fi

tmpd=$(mktemp -d "${TMPDIR:-/var/tmp}/verify-web-manifest.XXXXXX") || refuse "cannot make a temp dir"
chmod 700 "$tmpd"
container=""

cleanup() {
    if [ -n "$container" ]; then
        docker rm -f "$container" >/dev/null 2>&1 || true
    fi
    rm -rf "$tmpd" >/dev/null 2>&1 || true
}
trap cleanup EXIT HUP INT TERM

# ---- 1. the signature, BEFORE any manifest line is trusted -------------------
if [ "$allow_unsigned" -eq 1 ]; then
    printf '%s: WARNING: --allow-unsigned-web is set. The signature of the website manifest is NOT checked. The file hashes are compared with the manifest, but nobody vouches for that list.\n' "$me" >&2
else
    # The key file is the pin. Empty or absent fails closed.
    [ -s "$keys" ] || refuse "the web update key file is empty; nothing can be verified"

    # Turn every listed key into a PEM public key, one file per key, mode 600.
    # python3 does the byte work: canonical base64 in, SPKI DER out.
    cat > "$tmpd/web_keys.py" <<'PYEOF'
import base64, os, re, sys

keys_path, tmpd = sys.argv[1], sys.argv[2]
SPKI_PREFIX = bytes.fromhex("302a300506032b6570032100")

with open(keys_path, "r", encoding="ascii") as fh:
    lines = [line.strip() for line in fh.read().splitlines()]
lines = [line for line in lines if line]

seen = set()
index = 0
for line in lines:
    if not re.fullmatch(r"[A-Za-z0-9+/]{43}=", line):
        sys.stderr.write("malformed key line\n")
        sys.exit(1)
    try:
        raw = base64.b64decode(line, validate=True)
    except Exception:
        sys.stderr.write("malformed key line\n")
        sys.exit(1)
    # canonical: re-encoding the decoded bytes must give back this exact line
    if len(raw) != 32 or base64.b64encode(raw).decode("ascii") != line:
        sys.stderr.write("malformed key line\n")
        sys.exit(1)
    if line in seen:
        continue
    seen.add(line)
    index += 1
    pem = ("-----BEGIN PUBLIC KEY-----\n"
           + base64.b64encode(SPKI_PREFIX + raw).decode("ascii")
           + "\n-----END PUBLIC KEY-----\n")
    path = os.path.join(tmpd, "key-%d.pem" % index)
    with open(path, "w", encoding="ascii") as fh:
        fh.write(pem)
    os.chmod(path, 0o600)

if index == 0:
    sys.stderr.write("no key lines\n")
    sys.exit(1)
sys.stdout.write("%d\n" % index)
PYEOF
    key_count=$(python3 "$tmpd/web_keys.py" "$keys" "$tmpd") ||
        refuse "the web update key file holds no well-formed key"
    case "$key_count" in
        ""|*[!0-9]*) refuse "the web update key file holds no well-formed key" ;;
    esac

    # The signature file is what the producer writes: exactly one canonical
    # base64 line of 64 bytes (88 characters), with at most one trailing line
    # feed. openssl -sigfile needs the RAW bytes, so decode that line into the
    # private temp dir and hand the raw file to openssl. Anything else - raw
    # bytes, the wrong length, non-canonical base64, extra lines - refuses with
    # one fixed reason and no input echoed.
    cat > "$tmpd/web_sig.py" <<'PYEOF'
import base64, os, re, sys

sig_path, out_path = sys.argv[1], sys.argv[2]
CANON = re.compile(r"[A-Za-z0-9+/]{86}==")

with open(sig_path, "rb") as fh:
    raw = fh.read()
if raw.endswith(b"\n"):
    raw = raw[:-1]
if b"\n" in raw or b"\r" in raw:
    sys.exit(1)
try:
    text = raw.decode("ascii")
except UnicodeDecodeError:
    sys.exit(1)
if CANON.fullmatch(text) is None:
    sys.exit(1)
try:
    decoded = base64.b64decode(text, validate=True)
except Exception:
    sys.exit(1)
if len(decoded) != 64 or base64.b64encode(decoded).decode("ascii") != text:
    sys.exit(1)
with open(out_path, "wb") as fh:
    fh.write(decoded)
os.chmod(out_path, 0o600)
PYEOF
    python3 "$tmpd/web_sig.py" "$signature" "$tmpd/sig.raw" >/dev/null 2>&1 ||
        refuse "the signature file is not one canonical base64 line of 64 bytes"
    rawsig="$tmpd/sig.raw"

    verified=0
    i=1
    while [ "$i" -le "$key_count" ]; do
        pem="$tmpd/key-$i.pem"
        if [ -f "$pem" ] && openssl pkeyutl -verify -rawin -pubin -inkey "$pem" \
                -in "$manifest" -sigfile "$rawsig" >/dev/null 2>&1 </dev/null; then
            verified=1
            break
        fi
        i=$((i + 1))
    done
    [ "$verified" -eq 1 ] || refuse "the manifest signature is not valid for any listed key"
fi

# ---- 2. replay: the manifest must not be older than what is installed --------
if [ -n "$installed_version" ]; then
    cat > "$tmpd/web_replay.py" <<'PYEOF'
import sys

installed = sys.argv[1]
with open(sys.argv[2], "r", encoding="ascii") as fh:
    first = fh.readline().strip()
parts_in = first.split(".")
if len(parts_in) != 4 or any(not p.isdigit() for p in parts_in):
    print("malformed")
    sys.exit(0)
a = [int(p) for p in installed.split(".")]
b = [int(p) for p in parts_in]
print("older" if b < a else "same-or-newer")
PYEOF
    older=$(python3 "$tmpd/web_replay.py" "$installed_version" "$manifest")
    [ "$older" = "older" ] && refuse "the manifest version is older than the installed version"
    [ "$older" = "malformed" ] && refuse "the manifest version line is malformed"
fi

# ---- 3. key change: the pin must match what was installed --------------------
incoming_sha=$(sha256sum "$keys" | cut -d' ' -f1)
if [ -n "$installed_key_sha" ] && [ "$allow_key_change" -eq 0 ]; then
    [ "$incoming_sha" = "$installed_key_sha" ] \
        || refuse "the web update key file differs from the installed one; --allow-web-key-change is required"
fi

# ---- 4. the whole set, read out of the image without running it --------------
cid=$(docker create "$image" 2>/dev/null) || refuse "cannot create a container from the image"
[ -n "$cid" ] || refuse "docker create printed no container id"
container=$cid

extracted="$tmpd/served"
mkdir -p "$extracted" || refuse "cannot make the extract dir"
docker cp "$cid:$SERVED_ROOT/." "$extracted" >/dev/null 2>&1 \
    || refuse "cannot copy the served root out of the image"

cat > "$tmpd/web_set.py" <<'PYEOF'
import hashlib, os, stat, sys

manifest_path, served = sys.argv[1], sys.argv[2]

with open(manifest_path, "r", encoding="ascii") as fh:
    text = fh.read()
if not text.endswith("\n"):
    print("no newline")
    sys.exit(0)
lines = text[:-1].split("\n")
if not lines:
    print("empty")
    sys.exit(0)

want = {}
for line in lines[1:]:
    parts = line.split(" ")
    if len(parts) != 2 or len(parts[1]) != 64:
        print("malformed %s" % line)
        sys.exit(0)
    want[parts[0]] = parts[1]

# A link or a special file is refused BEFORE anything is hashed. os.lstat never
# follows a link; a link to a directory is listed in dirnames, so both lists are checked.
bad = []
for dirpath, dirnames, filenames in os.walk(served):
    for name in dirnames + filenames:
        full = os.path.join(dirpath, name)
        mode = os.lstat(full).st_mode
        if stat.S_ISLNK(mode) or not (stat.S_ISREG(mode) or stat.S_ISDIR(mode)):
            bad.append(os.path.relpath(full, served).replace(os.sep, "/"))
if bad:
    print("link %s" % sorted(bad)[0])
    sys.exit(0)

have = {}
for dirpath, dirnames, filenames in os.walk(served):
    dirnames.sort()
    for name in sorted(filenames):
        full = os.path.join(dirpath, name)
        rel = os.path.relpath(full, served).replace(os.sep, "/")
        with open(full, "rb") as fh:
            have[rel] = hashlib.sha256(fh.read()).hexdigest()

problems = []
for rel in sorted(set(want) | set(have)):
    if rel not in have:
        problems.append(("missing", rel))
    elif rel not in want:
        problems.append(("extra", rel))
    elif want[rel] != have[rel]:
        problems.append(("mismatch", rel))

if problems:
    kind, rel = problems[0]
    print("%s %s" % (kind, rel))
    sys.exit(0)
print("%d" % len(want))
PYEOF

count=$(python3 "$tmpd/web_set.py" "$manifest" "$extracted")

case "$count" in
    "no newline") refuse "the manifest does not end with a line feed" ;;
    "empty") refuse "the manifest holds no file lines" ;;
    "malformed "*) refuse "the manifest holds a malformed file line" ;;
    link\ *) refuse "the image holds a link or a special file: ${count#link }" ;;
    missing\ *) refuse "a file the manifest lists is not in the image: ${count#missing }" ;;
    extra\ *) refuse "the image holds a file the manifest does not list: ${count#extra }" ;;
    mismatch\ *) refuse "a file in the image does not match its manifest hash: ${count#mismatch }" ;;
    ""|*[!0-9]*) refuse "the manifest could not be read" ;;
esac

printf '%d files verified\n' "$count"
exit 0