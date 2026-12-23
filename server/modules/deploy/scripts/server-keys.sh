#!/usr/bin/env sh
# server-keys.sh - make the release keys of this server, once: the keystore that
# signs the app and the Ed25519 key that signs the update manifest.
#
# Usage: server-keys.sh --dir DIR [--signer-image IMG] [--docker-bin NAME]
#
# DIR (0700; its parent must exist) holds four files:
#   keystore.p12     0600  PKCS12 keystore, alias breaker
#   keystore.pass    0600  its password: 32 random bytes as hex text, one line
#   manifest.key     0600  private manifest key, made by make-manifest-key.sh
#   update_keys.txt  0644  the public line of manifest.key
#
# stdout: one word, "made" or "present". When keys are made, stderr carries the
# backup note.
#
# A DIR that exists is only checked, never written: a missing file, a link, an
# empty file, a wrong mode or another owner is refused by name, and so is an
# update_keys.txt that does not hold the public line of manifest.key: phones would
# get one key and updates signed with another. A new set is made in DIR.part and
# gets the name DIR by one rename at the end, so a run cut short leaves no half
# set under DIR. A DIR.part that is found is moved aside to DIR.part.N, is never
# used and is never deleted; it can hold private keys, so keep it private. A lock
# on DIR's parent keeps two runs apart.
#
# keytool runs in the signer image (images/apk-signer) as the caller's UID:GID,
# with no network, and the image is never pulled. The password reaches keytool only
# as a file (-storepass:file): never in an argument, the environment, stdout or a
# log. Container output is discarded. No container sees manifest.key.
#
# Defaults: --signer-image breaker-apk-signer:1. The docker program is
# --docker-bin, else the DEPLOY_DOCKER environment variable, else docker.
#
# Exit: 0 ok, 1 refused (one plain reason sentence on stderr), 2 usage error.
#
# POSIX sh. Needs docker (or the named substitute), openssl, flock, stat, sync, and
# an mv that has -T.

umask 077
LC_ALL=C
export LC_ALL
me="server-keys.sh"

refuse() {
    echo "$me: refused: $1" >&2
    exit 1
}
usage() {
    echo "$me: $1" >&2
    exit 2
}

# ---- arguments ----------------------------------------------------------------
dir=""
image="breaker-apk-signer:1"
docker_bin="${DEPLOY_DOCKER:-docker}"
have_dir=0
while [ $# -gt 0 ]; do
    case "$1" in
        --dir|--signer-image|--docker-bin)
            [ $# -ge 2 ] || usage "$1 requires a value"
            [ -n "$2" ] || usage "$1 requires a value"
            case "$1" in
                --dir)
                    [ "$have_dir" = 0 ] || usage "--dir is given more than once"
                    dir="$2"
                    have_dir=1
                    ;;
                --signer-image) image="$2" ;;
                --docker-bin) docker_bin="$2" ;;
            esac
            shift 2
            ;;
        --*)
            usage "unknown option"
            ;;
        *)
            usage "unexpected argument"
            ;;
    esac
done
[ "$have_dir" = 1 ] || usage "--dir DIR is required"
case "$image" in
    -*) usage "--signer-image is not an image name" ;;
esac

# ---- the folder, by the physical location of its parent -------------------------
parent=$(dirname -- "$dir")
base=$(basename -- "$dir")
case "$base" in
    /|.|..) refuse "the path of the release keys folder is not usable" ;;
esac
[ -d "$parent" ] || refuse "the folder that holds the release keys folder does not exist"
phys_parent=$(cd -P -- "$parent" && pwd -P) 2>/dev/null ||
    refuse "the folder that holds the release keys folder cannot be read"
[ -r "$phys_parent" ] || refuse "the folder that holds the release keys folder cannot be read"
target="${phys_parent%/}/$base"
# a colon would end the path in a docker mount
case "$target" in
    *:*|*"
"*) refuse "the path of the release keys folder is not usable" ;;
esac
part="$target.part"

uid=$(id -u) || refuse "the user who runs this script is not known"
command -v openssl >/dev/null 2>&1 || refuse "openssl is not available"

# the advice for a set that has its name; a set that is being made has no copy
put_back="; put your backup copy back"

# check_set FOLDER -> returns only when FOLDER holds the whole set with its modes,
# all of it owned by the caller, and update_keys.txt lists the key of manifest.key
check_set() {
    [ ! -L "$1" ] || refuse "the release keys folder is a link"
    [ -d "$1" ] || refuse "the release keys folder is not a folder"
    [ "$(stat -c %a -- "$1" 2>/dev/null)" = 700 ] || refuse "the mode of the release keys folder is not 700"
    [ "$(stat -c %u -- "$1" 2>/dev/null)" = "$uid" ] || refuse "another user owns the release keys folder"
    if [ ! -r "$1" ] || [ ! -x "$1" ]; then refuse "the release keys folder cannot be read by this user"; fi
    for name in keystore.p12 keystore.pass manifest.key update_keys.txt; do
        want=600
        [ "$name" != update_keys.txt ] || want=644
        if [ ! -e "$1/$name" ] && [ ! -L "$1/$name" ]; then
            refuse "the release keys folder has no $name$put_back"
        fi
        if [ -L "$1/$name" ] || [ ! -f "$1/$name" ]; then
            refuse "$name in the release keys folder is not a regular file"
        fi
        [ -s "$1/$name" ] || refuse "$name in the release keys folder is empty$put_back"
        [ "$(stat -c %a -- "$1/$name" 2>/dev/null)" = "$want" ] ||
            refuse "the mode of $name in the release keys folder is not $want"
        [ "$(stat -c %u -- "$1/$name" 2>/dev/null)" = "$uid" ] ||
            refuse "another user owns $name in the release keys folder"
    done
    # base64 of the public key: the constant Ed25519 header is its first 16 characters,
    # the rest is the line that make-manifest-key.sh prints
    public=$(openssl pkey -in "$1/manifest.key" -passin pass: -pubout -outform DER 2>/dev/null </dev/null |
        openssl base64 -A)
    line=${public#MCowBQYDK2VwAyEA}
    if [ "$line" = "$public" ] || [ "${#line}" != 44 ]; then
        refuse "manifest.key in the release keys folder is not an Ed25519 private key$put_back"
    fi
    # (the app trims each line of the list)
    tr -d ' \t\r\v\f' <"$1/update_keys.txt" | grep -qxF -- "$line" ||
        refuse "update_keys.txt in the release keys folder does not hold the public key of manifest.key$put_back"
}

# ---- a folder that exists is only checked ----------------------------------------
present() {
    check_set "$target"
    echo present
    exit 0
}
if [ -e "$target" ] || [ -L "$target" ]; then present; fi

# ---- one run at a time -----------------------------------------------------------
for tool in flock sync; do
    command -v "$tool" >/dev/null 2>&1 || refuse "$tool is not available"
done
command -v "$docker_bin" >/dev/null 2>&1 || refuse "docker is not available"
script_dir=$(cd -P -- "$(dirname -- "$0")" && pwd -P) || refuse "cannot find the script directory"

# the lock is on the open folder itself and ends with this process
exec 9<"$phys_parent"
flock -n 9 || refuse "another run is making the release keys"
if [ -e "$target" ] || [ -L "$target" ]; then present; fi

# make-manifest-key.sh makes no key below a .git; said here, before anything is made
d=${phys_parent%/}
while :; do
    if [ -e "$d/.git" ] || [ -L "$d/.git" ]; then
        refuse "the release keys folder must be outside a source checkout; keep the service key file, and so this folder, where no .git is above it, or set BREAKER_APP_RELEASE_BASE=none to publish no app"
    fi
    [ -n "$d" ] || break
    d=${d%/*}
done

# ---- an unfinished run is moved aside ----------------------------------------------
if [ -e "$part" ] || [ -L "$part" ]; then
    n=1
    while [ -e "$part.$n" ] || [ -L "$part.$n" ]; do n=$((n + 1)); done
    mv -T -- "$part" "$part.$n" || refuse "the files of an unfinished run cannot be moved aside"
    echo "$me: an unfinished run left files; they are kept in $part.$n; they can hold private keys, so keep them private" >&2
fi

# ---- make the set in DIR.part --------------------------------------------------------
mkdir -- "$part" || refuse "the release keys folder cannot be made"
# (g-s: a set-group-id parent hands that bit down)
chmod u=rwx,go=,g-s -- "$part" || refuse "the release keys folder cannot be made"

openssl rand -hex 32 >"$part/keystore.pass" 2>/dev/null </dev/null ||
    refuse "openssl could not make the keystore password"
[ "$(wc -c <"$part/keystore.pass" | tr -d ' ')" = 65 ] || refuse "openssl could not make the keystore password"
# (a default ACL on the parent overrides the umask)
chmod 600 -- "$part/keystore.pass" || refuse "cannot set mode 600 on the keystore password"

# signer MOUNT_SUFFIX KEYTOOL_COMMAND [ARG...] -> keytool on the keystore in DIR.part
signer() {
    suffix="$1"
    command="$2"
    shift 2
    "$docker_bin" run --rm --pull never --network none \
        --memory 512m --memory-swap 512m --pids-limit 256 --user "$(id -u):$(id -g)" \
        -v "$part:/keys$suffix" \
        "$image" keytool "$command" \
        -keystore /keys/keystore.p12 -storetype PKCS12 \
        -storepass:file /keys/keystore.pass -alias breaker "$@" \
        >/dev/null 2>&1 </dev/null 9<&-
}
# 18250 days are fifty years: a phone takes an update only from the same key
signer "" -genkeypair -keyalg RSA -keysize 4096 -sigalg SHA256withRSA -validity 18250 -dname CN=Breaker ||
    refuse "the signer image could not make the keystore"
if [ -L "$part/keystore.p12" ] || [ ! -f "$part/keystore.p12" ] || [ ! -s "$part/keystore.p12" ]; then
    refuse "the signer image could not make the keystore"
fi
chmod 600 -- "$part/keystore.p12" || refuse "cannot set mode 600 on the keystore"
signer ":ro" -list || refuse "the keystore does not open with its password"

# its stderr holds plain sentences and the path; it is shown only when it refuses
if ! said=$(sh "$script_dir/make-manifest-key.sh" --out "$part/manifest.key" 2>&1 >"$part/update_keys.txt"); then
    printf '%s\n' "$said" >&2
    refuse "the manifest key could not be made"
fi
chmod 644 -- "$part/update_keys.txt" || refuse "cannot set mode 644 on update_keys.txt"

# ---- the whole set gets its name in one step ----------------------------------------
put_back=""
check_set "$part"
sync -- "$part/keystore.p12" "$part/keystore.pass" "$part/manifest.key" "$part/update_keys.txt" "$part" ||
    refuse "the release keys cannot be written to the disk"
mv -T -- "$part" "$target" || refuse "the release keys folder cannot get its name"
# the name is on the disk before a phone gets an app of these keys
sync -- "$phys_parent" || refuse "the name of the release keys folder cannot be written to the disk"

echo made
echo "$me: the release keys of this server are in $target" >&2
echo "$me: make a backup copy of this folder and keep it private; without it, every phone must uninstall the app and install it again, and loses what is only on that phone" >&2
exit 0
