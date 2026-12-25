#!/usr/bin/env sh
# fetch-release-apk.sh - download the unsigned release APK of one app tag, check
# it against SHA256SUMS, put this server's update key list and address into it,
# align it, and print its path. sign-apk.sh takes the result as its --in.
#
# Usage: fetch-release-apk.sh --tag T --release-base URL --keys FILE
#                             --out-dir DIR [--signer-image IMG]
#                             [--docker-bin NAME]
#        fetch-release-apk.sh --tag T --release-base URL --probe
#
# --probe only asks whether the two files are there: it writes nothing, needs no
# docker, prints nothing and exits 0 or 4 (1 when the server gives no clear answer).
#
# --tag is app-vA.B.C.D (four numeric parts, each 1 to 9 digits). The two files
#   URL/T/breaker-A.B.C.D-unsigned.apk
#   URL/T/SHA256SUMS          (lines "<64 hex>  <name>")
# are downloaded by fetch-release-apk.py beside this script. --release-base is a
# plain http or https address without user info, query or fragment. For GitHub
# it is https://github.com/<owner>/<repo>/releases/download. A redirect is
# followed only to https, or from http to the very same host and port. Each run
# has a size limit and a time limit for both files together. With an http address
# one line on stderr, after the last check, warns that the APK could be swapped on
# the way.
#
# The APK is used only when its SHA-256 equals the one line for exactly its name.
# The checksum comes from the same place as the APK: it proves an undamaged
# download, not who made it.
#
# Refused: an APK that holds assets/update_keys.txt or assets/server_address.txt,
# one that is signed (a signature file in META-INF or a signing block), one that
# holds a name twice, one with a stored entry off its place (4 bytes, 4096 for a
# stored .so).
#
# --keys is the public key list of this server, one base64 key of 32 bytes on a
# line. It is checked by the rule the app reads it with, and goes in as it is, as
# the stored entry assets/update_keys.txt, after all other entries. So no other
# entry moves.
#
# ENV_FILE in the environment names the env file of the stack. With it the address
# of this server goes in too, as the stored entry assets/server_address.txt: what
# deploy_stamp_address of deploy-common.sh, beside this script, makes of that file.
# The app takes it at its first start. No ENV_FILE, or no address that a phone
# could reach: no such entry.
#
# Method: the work happens in DIR/breaker-A.B.C.D-unsigned.apk.part (mode 0700).
# zipalign -f -p 4 runs in the signer image, then zipalign -c -p 4 with the folder
# mounted read-only. Both runs have no network, and the image is never pulled.
# The result is compared with the stamped file, then it takes its final name
# (mode 0644) by one rename. DIR is made (mode 0755) if missing.
#
# This script deletes nothing. The .part folder keeps the stamped file before the
# alignment and SHA256SUMS. A .part folder that is there at the start is moved
# aside to .part.<n> and is never used.
#
# Defaults: --signer-image breaker-apk-signer:1. The docker program is
# --docker-bin, else the DEPLOY_DOCKER environment variable, else docker.
#
# Exit: 0 ok (the path is on stdout), 1 refused (a set reason on stderr), 2 usage
# error, 4 the release or one of its two files is not there (the server answers
# 404).
#
# POSIX sh. Needs python3, docker (or the named substitute), id.

umask 077
LC_ALL=C
export LC_ALL
me="fetch-release-apk.sh"

refuse() {
    echo "$me: refused: $1" >&2
    exit 1
}
usage() {
    echo "$me: $1" >&2
    exit 2
}

tag=""
base=""
keys=""
outdir=""
image="breaker-apk-signer:1"
docker_bin="${DEPLOY_DOCKER:-docker}"
probe=0

while [ $# -gt 0 ]; do
    case "$1" in
        --tag|--release-base|--keys|--out-dir|--signer-image|--docker-bin)
            [ $# -ge 2 ] || usage "$1 requires a value"
            case "$1" in
                --tag) tag="$2" ;;
                --release-base) base="$2" ;;
                --keys) keys="$2" ;;
                --out-dir) outdir="$2" ;;
                --signer-image) image="$2" ;;
                --docker-bin) docker_bin="$2" ;;
            esac
            shift 2
            ;;
        --probe)
            probe=1
            shift
            ;;
        *)
            usage "unknown argument"
            ;;
    esac
done
if [ "$probe" = 1 ]; then
    if [ -z "$tag" ] || [ -z "$base" ] || [ -n "$keys$outdir" ]; then
        usage "--probe goes with --tag and --release-base alone"
    fi
elif [ -z "$tag" ] || [ -z "$base" ] || [ -z "$keys" ] || [ -z "$outdir" ]; then
    usage "--tag, --release-base, --keys and --out-dir are required"
fi
[ -n "$docker_bin" ] || usage "--docker-bin must not be empty"

# ---- all of this is checked before any download --------------------------
tag_form="the tag is not of the form app-vA.B.C.D"
case "$tag" in
    app-v*) ver=${tag#app-v} ;;
    *) refuse "$tag_form" ;;
esac
case "$ver" in
    ""|*[!0-9.]*|.*|*.|*..*) refuse "$tag_form" ;;
esac
oldifs=$IFS
IFS=.
set -f
set -- $ver
set +f
IFS=$oldifs
[ $# -eq 4 ] || refuse "$tag_form"
for part_text in "$@"; do
    [ ${#part_text} -le 9 ] || refuse "$tag_form"
done
name="breaker-$ver-unsigned.apk"

base_form="the release base is not a plain http or https address"
case "$base" in
    *[!!-~]*|*@*|*\\*|*\"*|*\'*|*\?*|*\#*) refuse "$base_form" ;;
esac
base=${base%/}
case "$base" in
    http://[A-Za-z0-9[]*|https://[A-Za-z0-9[]*) ;;
    *) refuse "$base_form" ;;
esac

command -v python3 >/dev/null 2>&1 || refuse "python3 is not available"
script_dir=$(cd -P -- "$(dirname -- "$0")" && pwd -P) || refuse "cannot find the script directory"
helper="$script_dir/fetch-release-apk.py"
[ -f "$helper" ] || refuse "fetch-release-apk.py is missing beside this script"
if [ "$probe" = 1 ]; then
    exec python3 -I "$helper" probe --url "$base/$tag" --name "$name"
fi
if [ -n "${ENV_FILE:-}" ]; then
    # Said here: an address that is left out without a word is found on a phone only.
    if [ ! -f "$ENV_FILE" ] || [ ! -r "$ENV_FILE" ]; then
        refuse "the env file cannot be read"
    fi
    [ -f "$script_dir/deploy-common.sh" ] || refuse "deploy-common.sh is missing beside this script"
fi

case "$image" in
    ""|-*) refuse "signer image is not valid" ;;
esac

if [ -L "$keys" ] || [ ! -f "$keys" ]; then
    refuse "the key file is not a regular file"
fi

nl=$(printf '\n_')
nl=${nl%_}
case "$outdir" in
    -*|*:*|*,*|*"$nl"*) refuse "output directory path is not usable" ;;
esac
target="$outdir/$name"
if [ -e "$target" ] || [ -L "$target" ]; then
    refuse "the output file exists"
fi
if [ -e "$outdir" ] && [ ! -d "$outdir" ]; then
    refuse "output directory is not a directory"
fi

command -v "$docker_bin" >/dev/null 2>&1 || refuse "docker is not available"

python3 -I "$helper" keys --keys "$keys" || exit $?

# ---- the work folder -----------------------------------------------------
if [ ! -d "$outdir" ]; then
    (umask 022; mkdir -p "$outdir") 2>/dev/null || refuse "output directory cannot be created"
fi
phys=$(cd -P -- "$outdir" && pwd -P) || refuse "output directory cannot be read"
case "$phys" in
    *:*|*,*|*"$nl"*) refuse "output directory path is not usable" ;;
esac
part="$phys/$name.part"
if [ -e "$part" ] || [ -L "$part" ]; then
    n=1
    while [ -e "$part.$n" ] || [ -L "$part.$n" ]; do
        n=$((n + 1))
    done
    mv "$part" "$part.$n" 2>/dev/null || refuse "a work folder of another run cannot be moved aside"
fi
mkdir "$part" 2>/dev/null || refuse "the work folder cannot be created"

# ---- download, check, stamp ----------------------------------------------
python3 -I "$helper" fetch --url "$base/$tag" --name "$name" \
    --apk "$part/in.apk" --sums "$part/SHA256SUMS" || exit $?
addr=''
if [ -n "${ENV_FILE:-}" ]; then
    # deploy-common.sh finds its sibling scripts through SCRIPT_DIR.
    # shellcheck disable=SC2034
    SCRIPT_DIR=$script_dir
    # shellcheck disable=SC1091
    . "$script_dir/deploy-common.sh"
    addr=$(deploy_stamp_address) || refuse "the address of this server cannot be read"
fi
python3 -I "$helper" stamp --apk "$part/in.apk" --keys "$keys" ${addr:+--address "$addr"} || exit $?

# ---- align, then check with the folder read-only -------------------------
uidgid="$(id -u):$(id -g)"
if ! "$docker_bin" run --rm --pull=never --network none \
    --memory 512m --memory-swap 512m --pids-limit 256 --user "$uidgid" \
    -v "$part:/work" \
    "$image" zipalign -f -p 4 /work/in.apk /work/out.apk \
    >/dev/null 2>&1; then
    refuse "the alignment failed"
fi
if [ -L "$part/out.apk" ] || [ ! -s "$part/out.apk" ]; then
    refuse "the alignment failed"
fi
if ! "$docker_bin" run --rm --pull=never --network none \
    --memory 512m --memory-swap 512m --pids-limit 256 --user "$uidgid" \
    -v "$part:/work:ro" \
    "$image" zipalign -c -p 4 /work/out.apk \
    >/dev/null 2>&1; then
    refuse "the alignment check failed"
fi
python3 -I "$helper" compare --before "$part/in.apk" --after "$part/out.apk" || exit $?

# ---- the final name ------------------------------------------------------
chmod 644 "$part/out.apk" || refuse "the output cannot be written"
if [ -e "$target" ] || [ -L "$target" ]; then
    refuse "the output file exists"
fi
mv "$part/out.apk" "$target" 2>/dev/null || refuse "the output cannot be written"
# Said here, so that a refusal keeps its one line on stderr.
case "$base" in
    http://*) echo "The app release is fetched over plain http; anyone on the network path could swap it before this server signs it. Use an https address to prevent that." >&2 ;;
esac
printf '%s\n' "$target"
