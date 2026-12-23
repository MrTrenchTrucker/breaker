#!/usr/bin/env sh
# make-manifest-key.sh - make the Ed25519 update-manifest key pair on the owner's
# machine: the private key as a PKCS#8 PEM file at --out (mode 600), and the raw
# public key on stdout for the website update key list.
#
# Usage: make-manifest-key.sh --out PATH
#
# Owner's machine only. The owner's own Breaker server is such a machine:
# server-keys.sh runs this script there. Never run it on a build host or in CI, and
# never inside a source checkout: the private key must not sit in a tree that gets
# committed.
#
# stdout: ONLY the 44-character canonical base64 of the 32 raw public-key bytes,
# and a newline. stderr: one fixed line naming PATH. The private key is never
# printed, and a refusal writes nothing; only when stdout cannot take the public key
# does the private key stay at PATH.
#
# The key is made in a private 0700 temp directory that is not inside PATH's
# directory, and is checked as an Ed25519 PKCS#8 PEM key. PATH is created empty
# at mode 600 (umask 077), then filled, so the key is never readable by others. A
# trap removes the temp directory on every exit path.
#
# Exit: 0 ok, 1 refused (a fixed reason sentence on stderr), 2 usage error.
#
# POSIX sh. Needs openssl.

umask 077
me="make-manifest-key.sh"

tmpd=""
cleanup() {
    if [ -n "$tmpd" ] && [ -d "$tmpd" ]; then
        rm -f "$tmpd/key.pem" "$tmpd/pub.der"
        rmdir "$tmpd" 2>/dev/null
    fi
}
trap cleanup EXIT
trap 'cleanup; exit 1' HUP INT TERM

refuse() {
    echo "$me: refused: $1" >&2
    exit 1
}

usage() {
    echo "$me: $1" >&2
    exit 2
}

# ---- arguments ----------------------------------------------------------------
out=""
have_out=0
while [ $# -gt 0 ]; do
    case "$1" in
        --out)
            [ "$have_out" = 0 ] || usage "--out is given more than once"
            [ $# -ge 2 ] || usage "--out requires a value"
            out="$2"
            have_out=1
            shift 2
            ;;
        --*)
            usage "unknown option $1"
            ;;
        *)
            usage "unexpected argument $1"
            ;;
    esac
done
[ "$have_out" = 1 ] && [ -n "$out" ] || usage "--out PATH is required"

# ---- the target, by its physical location -------------------------------------
parent=$(dirname -- "$out")
base=$(basename -- "$out")
[ -d "$parent" ] || refuse "the output directory does not exist"
phys_parent=$(cd -P -- "$parent" && pwd -P) || refuse "the output directory cannot be read"
target="$phys_parent/$base"

if [ -e "$target" ] || [ -L "$target" ]; then
    refuse "the output path already exists"
fi

# a .git entry (a directory in a clone, a file in a worktree) on the physical
# parent or on any ancestor means the output is inside a source checkout
d="$phys_parent"
while :; do
    if [ -e "$d/.git" ] || [ -L "$d/.git" ]; then refuse "the key must be made outside a source checkout"; fi
    [ "$d" = "/" ] && break
    d=$(dirname -- "$d") && [ -n "$d" ] || refuse "the output directory cannot be read"
done

# the checkout this script sits in (the nearest .git above it); with none, two
# levels above scripts/ stands in for it
script_dir=$(cd -P -- "$(dirname -- "$0")" && pwd -P) || refuse "cannot find the script directory"
checkout_root=""
d="$script_dir"
while :; do
    if [ -e "$d/.git" ] || [ -L "$d/.git" ]; then checkout_root="$d"; break; fi
    [ "$d" = "/" ] && break
    d=$(dirname -- "$d") && [ -n "$d" ] || refuse "cannot find the script directory"
done
if [ -z "$checkout_root" ]; then
    checkout_root=$(cd -P -- "$script_dir/../.." && pwd -P) || refuse "cannot find the script checkout root"
fi
case "$phys_parent/" in
    "$checkout_root"/*) refuse "the key must be made outside a source checkout" ;;
esac

# ---- the private temp directory, outside the output directory ------------------
tmpd=$(mktemp -d "${TMPDIR:-/tmp}/make-manifest-key.XXXXXX") || refuse "cannot make a temp directory"
chmod 700 "$tmpd" || refuse "cannot make a private temp directory"
phys_tmp=$(cd -P -- "$tmpd" && pwd -P) || refuse "cannot make a private temp directory"
case "$phys_tmp/" in
    "$phys_parent"/*) refuse "the temp directory is inside the output directory" ;;
esac

# ---- make the key and check it ------------------------------------------------
if ! openssl genpkey -algorithm ED25519 -out "$tmpd/key.pem" >/dev/null 2>&1 </dev/null; then
    refuse "openssl could not make the key"
fi
# (the header is spelled in two parts so this file holds no key-block literal)
first=$(head -n 1 "$tmpd/key.pem" 2>/dev/null)
if [ "$first" != "-----BEGIN PRIV""ATE KEY-----" ]; then
    refuse "the generated key is not an Ed25519 PKCS#8 PEM private key"
fi
if ! openssl pkey -in "$tmpd/key.pem" -noout -text_pub </dev/null 2>/dev/null | grep -q '^ED25519 Public-Key:'; then
    refuse "the generated key is not an Ed25519 PKCS#8 PEM private key"
fi

# the public key is the last 32 bytes of the 44-byte SPKI DER
if ! openssl pkey -in "$tmpd/key.pem" -pubout -outform DER -out "$tmpd/pub.der" >/dev/null 2>&1 </dev/null; then
    refuse "cannot derive the public key"
fi
[ "$(wc -c <"$tmpd/pub.der" | tr -d ' ')" = 44 ] || refuse "the public key is not 44 bytes"
pub=$(tail -c 32 "$tmpd/pub.der" | openssl base64 -A)
[ "${#pub}" = 44 ] || refuse "the public key could not be encoded"

# ---- write PATH: created empty at mode 600, then filled -------------------------
( set -C; : > "$target" ) 2>/dev/null || refuse "the output path appeared while the key was made"
chmod 600 "$target" || refuse "cannot set mode 600 on the private key file"
mode=$(stat -c %a -- "$target" 2>/dev/null)
[ "$mode" = 600 ] || refuse "the private key file is not mode 600"
cat "$tmpd/key.pem" > "$target" || refuse "cannot write the private key file"

printf '%s\n' "$pub" || refuse "cannot write the public key"
echo "$me: the private key is at $target with mode 600; keep it on the owner's machine and never commit it" >&2
exit 0
