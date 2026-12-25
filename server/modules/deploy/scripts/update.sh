#!/bin/sh
# update.sh - update the running Breaker stack to a release tag.
#
# Usage: update.sh --remote REMOTE [--tag TAG] [--env-file PATH]
#                  [--compose FILE] [--staging DIR] [--backup-out DIR]
#                  [--no-backup] [--keep N] [--timeout SECONDS]
#                  [--apk FILE --apk-signature FILE --version-name V --version-code N]
#                  [--public-url URL] [--new-app-keys]
#
# The four --apk options are given together or not at all; a partial set is a
# usage error. After the health check passes the APK is staged under the
# serve-release name, the manifest is written with write-manifest.sh in
# signature-file mode (apk_url from the bind address and the proxy port, or
# from --public-url URL when it is given: an http or https origin with no path), and
# serve-release.sh serves the release into the release volume. The signature
# file holds the release-time base64 signature; no key is read. A publish
# failure after a healthy swap exits 1 and leaves the stack running.
#
# With none of them, deploy_publish_own (deploy-common.sh) publishes the app
# release of the pulled tree: it is fetched from BREAKER_APP_RELEASE_BASE in the
# env file or from a GitHub --remote, signed with this server's own keys in
# release-keys beside the service key, and served. No release address, or no app
# release for the version, is one line and no failure. When an app is served and
# release-keys is absent, the publish step fails and makes no keys: put the backup
# copy back, or give --new-app-keys, after which every phone must install the app
# again. The option changes nothing when the folder is there, and it does not go
# with --apk.
# --public-url URL is the address the phones and the browser use when it is not
# http://<bind address>:<proxy port>. Without --apk it is kept as
# BREAKER_PUBLIC_URL in the env file, so a later run needs no option; with --apk
# it counts for that release alone.
#
# Steps, in order: resolve the tag; preflight part 1; pull; preflight part 2
# and the service-key check; host build; image build; backup and schema record
# (ONLY when at least one named volume resolves to a host path and a database
# file already exists; an ABSENT volume is not data and a LISTED volume that
# cannot be resolved is a hard failure, while the backup alone is skipped with
# the explicit --no-backup); swap; health; the web state anchor (written only
# after the health check passes); post-swap option C; vpn-bind.
# Order is load-bearing.
#
# Option C: when the health check fails after the swap, the schema versions
# recorded before the swap are compared with a read-only read now. All
# UNCHANGED means the new version never migrated, so rollback.sh --recovery
# redeploys the tag that was RUNNING before the swap ONCE (it takes no second
# backup and no second schema record). A recorded `unknown` - the running tag
# could not be read before the swap - SKIPS the recovery redeploy: there is no
# tag to redeploy and a guess is never deployed. Any CHANGED, a read that
# cannot be made, or a run with no data (nothing recorded) leaves the stack as
# it is and reports; it never redeploys blind. The exit is non-zero in every
# health-failure arm. The web state anchor is not written while the health
# check runs, so it still holds the release installed before this update when
# the recovery verifies the previous release against it.
#
# update.sh NEVER creates or regenerates the service key; it only checks it.
# It changes two env-file lines at most: BREAKER_PUBLIC_URL, when --public-url is
# given without --apk (deploy_public_url_keep), and the whisper key line, to match the
# release it pulled (deploy_whisper_key_line): filled from the key file for a
# release whose compose file still names it, removed for a release whose
# whisper-server reads the key file. With BREAKER_TRAINING=on every compose
# call selects the two training profiles and the two training images are
# built from their recipes (deploy_compose, deploy_training_images).
#
# Exit: 0 ok; 1 a step failed; 2 usage; 3 no release tag.
# POSIX sh, no bashisms. One line per step on stdout; never an environment
# VALUE, only a NAME or a verdict word. ASCII only.

set -eu

SCRIPT_DIR=$(CDPATH='' cd "$(dirname "$0")" && pwd)
# shellcheck disable=SC1091
. "$SCRIPT_DIR/deploy-common.sh"

# The checkout and the builds must not inherit a restrictive caller umask: a
# root shell with umask 077 would check out 0600 files and build 0600 outputs,
# and the images COPY those trees. update.sh never writes the service key, and
# its env-file rewrites (deploy_whisper_key_line, deploy_public_url_keep) set their own 077 umask,
# so a global 022 is safe here.
umask 022

REMOTE=""
TAG=""
TAG_GIVEN=0
ENV_FILE=/etc/breaker/stack.env
COMPOSE_FILE=""
STAGING=""
BACKUP_OUT=/var/backups/breaker
NO_BACKUP=0
KEEP=5
TIMEOUT=5
APK=""
APK_SIGNATURE=""
VERSION_NAME=""
VERSION_CODE=""
PUBLIC_URL=""

update_usage_error() {
    echo "update.sh: $1" >&2
    exit 2
}

# update_fail MSG... - deploy_fail always returns 1; swallow that so a caller
# can choose its own exit code under set -e (the message still goes to stderr).
update_fail() {
    deploy_fail "$@" || true
}

# update_read_version DB - print PRAGMA user_version read-only; return 1 when
# the read cannot be made (missing, locked, not a database). Never guesses.
update_read_version() {
    python3 - "$1" <<'PY'
import os
import sqlite3
import sys
import urllib.parse
try:
    conn = sqlite3.connect("file:" + urllib.parse.quote(os.path.abspath(sys.argv[1]), safe="/") + "?mode=ro", uri=True)
    try:
        row = conn.execute("PRAGMA user_version").fetchone()
    finally:
        conn.close()
except sqlite3.Error:
    sys.exit(1)
if row is None:
    sys.exit(1)
print(row[0])
PY
}

# update_recorded_version DB - the version written before the swap. Nothing
# was recorded (no data) -> empty, so a report never reads a missing file.
update_recorded_version() {
    [ -f "$SCHEMA_FILE" ] || return 0
    awk -F '\t' -v db="$1" '$1 == db { print $2 }' "$SCHEMA_FILE"
}

# update_schema_verdict - print unchanged, changed or unknown.
update_schema_verdict() {
    for _usv_db in "$_udb_sync_db" "$_udb_whisper_db"; do
        [ -n "$_usv_db" ] || continue
        _usv_cur=$(update_read_version "$_usv_db") || { printf 'unknown\n'; return; }
        _usv_rec=$(update_recorded_version "$_usv_db")
        [ -n "$_usv_rec" ] || { printf 'unknown\n'; return; }
        [ "$_usv_cur" = "$_usv_rec" ] || { printf 'changed\n'; return; }
    done
    printf 'unchanged\n'
}

# update_report VERDICT [RUNNING_TAG] [NOTE] - the backup folder, the tag
# actually RUNNING and the schema versions. Never an environment VALUE. With
# no RUNNING_TAG the running tag is READ FROM DOCKER (deploy_running_image_tag:
# every running service must agree; mixed, nothing running or an unreadable
# answer is `unknown`) - never the target, because every caller is a FAILURE
# arm and the target is not evidence of what is running. An EXPLICIT second
# argument wins: the recovery arm passes a tag it already read from docker.
# NOTE, when given, qualifies the tag line for an arm whose tag was NOT
# verified healthy, so the line cannot stand alone as a clean status.
update_report() {
    echo "update: backup folder $BACKUP_OUT"
    _ur_tag=${2:-}
    if [ -z "$_ur_tag" ]; then
        if ! _ur_tag=$(deploy_running_image_tag 2>/dev/null); then
            _ur_tag=unknown
        fi
    fi
    echo "update: running tag $_ur_tag${3:+ ($3)}"
    echo "update: schema verdict $1"
    for _ur_db in "$_udb_sync_db" "$_udb_whisper_db"; do
        [ -n "$_ur_db" ] || continue
        _ur_rec=$(update_recorded_version "$_ur_db")
        _ur_cur=$(update_read_version "$_ur_db" 2>/dev/null) || _ur_cur=unreadable
        echo "update: schema $_ur_db ${_ur_rec:-none} $_ur_cur"
    done
}

# ---- 1. args --------------------------------------------------------------
ALLOW_UNSIGNED_WEB=0
ALLOW_WEB_KEY_CHANGE=0
NEW_APP_KEYS=0
# An update makes missing release keys while no app is served: a server with data
# gets its first app of its own this way. Set here, so that a word in the
# environment does not count. deploy-common.sh reads the name, which
# `shellcheck -s sh` cannot follow.
# shellcheck disable=SC2034
APP_KEYS_NEED_OPTION=0

while [ $# -gt 0 ]; do
    case "$1" in
        --remote)
            [ $# -ge 2 ] || update_usage_error "--remote requires a value"
            REMOTE=$2
            shift 2
            ;;
        --tag)
            [ $# -ge 2 ] || update_usage_error "--tag requires a value"
            TAG=$2
            TAG_GIVEN=1
            shift 2
            ;;
        --env-file)
            [ $# -ge 2 ] || update_usage_error "--env-file requires a value"
            ENV_FILE=$2
            shift 2
            ;;
        --compose)
            [ $# -ge 2 ] || update_usage_error "--compose requires a value"
            COMPOSE_FILE=$2
            shift 2
            ;;
        --staging)
            [ $# -ge 2 ] || update_usage_error "--staging requires a value"
            # A relative path would hide a link in its middle from the checks.
            case "$2" in /*) ;; *) update_usage_error "--staging must be an absolute path (it starts with /)" ;; esac
            STAGING=$2
            shift 2
            ;;
        --backup-out)
            [ $# -ge 2 ] || update_usage_error "--backup-out requires a value"
            BACKUP_OUT=$2
            shift 2
            ;;
        --keep)
            [ $# -ge 2 ] || update_usage_error "--keep requires a value"
            KEEP=$2
            shift 2
            ;;
        --no-backup)
            NO_BACKUP=1
            shift
            ;;
        --timeout)
            [ $# -ge 2 ] || update_usage_error "--timeout requires a value"
            TIMEOUT=$2
            shift 2
            ;;
        --allow-unsigned-web)
            ALLOW_UNSIGNED_WEB=1
            shift
            ;;
        --allow-web-key-change)
            ALLOW_WEB_KEY_CHANGE=1
            shift
            ;;
        --new-app-keys)
            NEW_APP_KEYS=1
            shift
            ;;
        --apk)
            [ $# -ge 2 ] || update_usage_error "--apk requires a value"
            [ -n "$2" ] || update_usage_error "--apk requires a value"
            APK=$2
            shift 2
            ;;
        --apk-signature)
            [ $# -ge 2 ] || update_usage_error "--apk-signature requires a value"
            [ -n "$2" ] || update_usage_error "--apk-signature requires a value"
            APK_SIGNATURE=$2
            shift 2
            ;;
        --version-name)
            [ $# -ge 2 ] || update_usage_error "--version-name requires a value"
            [ -n "$2" ] || update_usage_error "--version-name requires a value"
            VERSION_NAME=$2
            shift 2
            ;;
        --version-code)
            [ $# -ge 2 ] || update_usage_error "--version-code requires a value"
            [ -n "$2" ] || update_usage_error "--version-code requires a value"
            VERSION_CODE=$2
            shift 2
            ;;
        --public-url)
            [ $# -ge 2 ] || update_usage_error "--public-url requires a value"
            [ -n "$2" ] || update_usage_error "--public-url requires a value"
            PUBLIC_URL=$2
            shift 2
            ;;
        --*)
            update_usage_error "unknown option $1"
            ;;
        *)
            update_usage_error "unexpected argument $1"
            ;;
    esac
done

[ -n "$REMOTE" ] || update_usage_error "--remote is required"
if [ "$NEW_APP_KEYS" = 1 ] && [ -n "$APK" ]; then
    update_usage_error "--new-app-keys does not go with --apk"
fi
case "$TIMEOUT" in
    ''|*[!0-9]*) update_usage_error "--timeout must be an integer 1..60" ;;
esac
if [ "$TIMEOUT" -lt 1 ] || [ "$TIMEOUT" -gt 60 ]; then
    update_usage_error "--timeout must be between 1 and 60"
fi
case "$KEEP" in
    ''|*[!0-9]*) update_usage_error "--keep must be a positive integer" ;;
esac
if [ "$KEEP" -lt 1 ]; then
    update_usage_error "--keep must be a positive integer"
fi

publish_given=0
if [ -n "$APK" ]; then publish_given=$((publish_given + 1)); fi
if [ -n "$APK_SIGNATURE" ]; then publish_given=$((publish_given + 1)); fi
if [ -n "$VERSION_NAME" ]; then publish_given=$((publish_given + 1)); fi
if [ -n "$VERSION_CODE" ]; then publish_given=$((publish_given + 1)); fi
if [ "$publish_given" -ne 0 ] && [ "$publish_given" -ne 4 ]; then
    update_usage_error "--apk, --apk-signature, --version-name and --version-code are all required together"
fi
if [ -n "$PUBLIC_URL" ]; then
    PUBLIC_URL=$(deploy_public_url_base "$PUBLIC_URL") || update_usage_error "--public-url must be an http or https URL with a host and an optional port, and no path, user part, query or fragment"
fi
export TIMEOUT

# Empty when --staging is left out: a refusal then speaks of the default folder.
STAGING_GIVEN=$STAGING
if [ -z "$STAGING" ]; then
    STAGING=$(deploy_staging_default) || {
        update_fail "cannot create the default staging directory"
        exit 1
    }
fi
if [ -z "$COMPOSE_FILE" ]; then
    COMPOSE_FILE="$STAGING/server/modules/deploy/docker-compose.yml"
fi
STAGING_PARENT=$(deploy_staging_parent "$STAGING")
SCHEMA_FILE="$STAGING_PARENT/update-schema-before.$$"
# The record is a TEMP file in the staging parent: remove it on EVERY exit
# path, including a failed run, so not one file is left behind per run.
trap 'rm -f "$SCHEMA_FILE"' EXIT
# Before a given --staging or its parent is created, and before the pull: whose
# folders hold the staging folder. The trap comes off first, so that a refused
# run removes no file there.
deploy_staging_above_ok "$STAGING_PARENT" "$STAGING_GIVEN" || {
    trap - EXIT
    exit 1
}

# ---- 1b. the tag ---------------------------------------------------------
if [ "$TAG_GIVEN" -eq 0 ]; then
    refs=$(git -c protocol.ext.allow=never ls-remote --tags -- "$REMOTE" 2>/dev/null) || {
        update_fail "cannot list tags from --remote"
        exit 1
    }
    TAG=$(printf '%s\n' "$refs" | cut -f2 | sed 's|^refs/tags/||; s|\^{}$||' | sort -u |
        sh "$SCRIPT_DIR/release-tags.sh" latest) || {
        update_fail "no release tag on the remote"
        exit 3
    }
fi
export BREAKER_IMAGE_TAG="$TAG"

# ---- 2. preflight part 1 (before the pull) --------------------------------
echo "update: preflight part 1"
for tool in git docker curl python3 openssl; do
    command -v "$tool" >/dev/null 2>&1 || {
        update_fail "required tool missing: $tool"
        exit 1
    }
done
deploy_java_ok || {
    update_fail "Java 25 or newer is missing (JAVA_HOME, else java on PATH); the host build needs it"
    exit 1
}
if [ ! -d "$STAGING_PARENT" ]; then
    mkdir -p "$STAGING_PARENT" || {
        update_fail "cannot create STAGING_PARENT"
        exit 1
    }
fi
if ! deploy_dir_writable "$STAGING_PARENT"; then
    update_fail "STAGING_PARENT is not a writable directory"
    exit 1
fi
if ! deploy_staging_ok "$STAGING"; then
    update_fail "--staging must be absent or a real folder of the running user: no link, not writable by group or others"
    exit 1
fi
if ! deploy_staging_make "$STAGING"; then
    update_fail "--staging cannot be created as a private folder of the running user"
    exit 1
fi
compose_version=$(docker compose version 2>/dev/null) || {
    update_fail "docker compose version is not available (compose v2 is required)"
    exit 1
}
if ! deploy_compose_version_ok "$compose_version"; then
    update_fail "docker compose version is not v2"
    exit 1
fi
if ! docker buildx version >/dev/null 2>&1; then
    echo "update: NOTE docker buildx is not available"
fi

# ---- 3. pull --------------------------------------------------------------
echo "update: pull"
pull_rc=0
if [ "$TAG_GIVEN" -eq 1 ]; then
    "$SCRIPT_DIR/git-pull.sh" --remote "$REMOTE" --dest "$STAGING" --tag "$TAG" || pull_rc=$?
else
    "$SCRIPT_DIR/git-pull.sh" --remote "$REMOTE" --dest "$STAGING" || pull_rc=$?
fi
if [ "$pull_rc" -ne 0 ]; then
    update_fail "pull failed"
    exit "$pull_rc"
fi

# ---- 4. preflight part 2 and the service key ------------------------------
echo "update: preflight part 2"
KEY_HOST=$(deploy_env_value BREAKER_SYNC_API_SERVICE_KEY_HOST)
# Before preflight: a release that still reads the whisper key from the env
# file needs the line filled before preflight checks the required names.
if ! deploy_whisper_key_line "$KEY_HOST"; then
    exit 1
fi
if ! deploy_preflight; then
    exit 1
fi
echo "update: key"
if [ ! -f "$KEY_HOST" ]; then
    update_fail "BREAKER_SYNC_API_SERVICE_KEY_HOST is missing or not a regular file"
    exit 1
fi
if ! deploy_env_mode_ok "$KEY_HOST"; then
    update_fail "BREAKER_SYNC_API_SERVICE_KEY_HOST mode is not 0600"
    exit 1
fi
KEY_OWNER=$(stat -c '%u' "$KEY_HOST" 2>/dev/null) || KEY_OWNER=""
if [ "$KEY_OWNER" != "10001" ]; then
    update_fail "BREAKER_SYNC_API_SERVICE_KEY_HOST owner is not 10001: $KEY_HOST"
    exit 1
fi
deploy_service_key_ok "$KEY_HOST" || { update_fail "BREAKER_SYNC_API_SERVICE_KEY_HOST is not 43 characters of A-Z a-z 0-9 _ -"; exit 1; }

# The address for the app, before anything is built: a line in the env file that
# is no address stops here.
if [ "$publish_given" -eq 0 ]; then
    if [ -n "$PUBLIC_URL" ]; then
        deploy_public_url_keep "$PUBLIC_URL" || exit 1
    fi
    deploy_phone_base "$(deploy_env_value BREAKER_BIND_ADDR)" "$(deploy_env_value BREAKER_PROXY_PORT)" >/dev/null || exit 1
fi

# ---- 5. host build --------------------------------------------------------
echo "update: build"
# With training on the training module is built too (its image COPYs the
# installDist tree); otherwise the task is empty and the argv is the three
# modules alone.
# The line does not name model-mirror, whose image COPYs an installDist tree too:
# sync-api's installDist builds :server:modules:model-mirror:installDist with it
# (server/modules/sync-api/build.gradle.kts). A release without that module has no
# such task, and Gradle would refuse the name.
training_task=$(deploy_training_build_task) || {
    update_fail "BREAKER_TRAINING must be on or off"
    exit 1
}
# The task is one word or nothing; an empty one must vanish from the argv.
# shellcheck disable=SC2086
if ! (cd "$STAGING" && ./gradlew :server:modules:sync-api:installDist :server:modules:whisper-server:installDist :server:modules:web-fe:assemble $training_task); then
    update_fail "host build failed"
    exit 1
fi

# ---- 6. image build -------------------------------------------------------
echo "update: image"
if ! deploy_compose build --no-cache; then
    update_fail "image build failed"
    exit 1
fi
# With training on, the training and trainer-runner images are built here from
# their own recipes (the compose file gives them no build block), tagged with
# this release. A failed build stops before anything starts; nothing is pulled.
if ! deploy_training_images "$STAGING"; then
    update_fail "training image build failed"
    exit 1
fi

# ---- 6b. website manifest verification ------------------------------------
# The image is READ, never run: verify-web-manifest.sh creates a container,
# copies the served root out into a private temp dir and removes that container
# on every exit path by the exact id docker create printed. Once this release or
# the installed state names a website key, the signature is verified BEFORE any
# manifest line is trusted, unless --allow-unsigned-web is given; while neither
# names one, the update goes on without the signature check and says so in one
# line. When the release has a manifest, the whole served set is compared with it.
# A refusal stops the update BEFORE the swap, so the version already running keeps
# running.
#
# The trust anchor is what was INSTALLED, never this checkout: the incoming
# checkout is exactly what an attacker would control. A state file that exists
# but cannot be read REFUSES rather than falling back. With no state file and no
# explicit key-change flag this REFUSES and prints the incoming key file sha256
# so the owner can compare it with the fingerprint he published.
echo "update: verify website manifest"
WEB_STATE_FILE=${BREAKER_WEB_STATE_FILE:-/etc/breaker/web-update-state}
WEB_KEYS="$STAGING/server/modules/deploy/web-update-keys.txt"
WEB_MANIFEST="$STAGING/server/modules/deploy/web-manifest.txt"
WEB_SIGNATURE="$STAGING/server/modules/deploy/web-manifest.sig"
WEB_INSTALLED_VER=''
WEB_INSTALLED_SHA=''
if [ -e "$WEB_STATE_FILE" ]; then
    if ! _web_state=$(deploy_web_state_read "$WEB_STATE_FILE"); then
        update_fail "the installed web state file cannot be read; the swap is refused"
        exit 1
    fi
    WEB_INSTALLED_VER=$(printf '%s\n' "$_web_state" | sed -n '1p')
    WEB_INSTALLED_SHA=$(printf '%s\n' "$_web_state" | sed -n '2p')
elif [ "$ALLOW_WEB_KEY_CHANGE" = 1 ]; then
    echo "update: web update state absent; key-change flag given, the anchor is written after this verified swap"
else
    # No installed anchor and no explicit flag: REFUSE, and print the incoming
    # key file sha256 so the owner can compare it with the fingerprint he
    # published. Never fall back to the incoming key file silently.
    _incoming_key_sha=$(sha256sum "$WEB_KEYS" 2>/dev/null | cut -d' ' -f1)
    update_fail "no installed web state file; refusing. The incoming key file sha256 is ${_incoming_key_sha:-unreadable}. Pass --allow-web-key-change only after comparing it with the fingerprint you published."
    exit 1
fi
# No key in this release and none installed: no signature check, and one line
# (deploy_web_keyless). Without the two web files there is nothing to compare
# either, and the version on record stays (0.0.0.0 when there is none).
WEB_NO_MANIFEST=0
if deploy_web_keyless "$WEB_KEYS" "$WEB_INSTALLED_SHA" 1; then
    # No key on either side is no key change, whatever blanks the two lists hold.
    WEB_INSTALLED_SHA=''
    ALLOW_UNSIGNED_WEB=1
    printf 'update: %s\n' "$DEPLOY_WEB_KEYLESS_LINE"
    if deploy_web_no_manifest "$WEB_MANIFEST" "$WEB_SIGNATURE"; then
        WEB_NO_MANIFEST=1
    fi
fi
if [ "$WEB_NO_MANIFEST" = 0 ] && ! deploy_verify_web "breaker/web-fe:$BREAKER_IMAGE_TAG" \
        "$WEB_MANIFEST" "$WEB_SIGNATURE" "$WEB_KEYS" \
        "$WEB_INSTALLED_VER" "$WEB_INSTALLED_SHA" \
        "$ALLOW_UNSIGNED_WEB" "$ALLOW_WEB_KEY_CHANGE"; then
    update_fail "the website manifest did not verify; the swap is refused and the running version is unchanged"
    exit 1
fi
if [ "$WEB_NO_MANIFEST" = 0 ] && ! deploy_web_version_ok "$WEB_MANIFEST"; then
    update_fail "the version line of the website manifest is not four numeric parts; the swap is refused and the running version is unchanged"
    exit 1
fi

# ---- 7/8. backup and schema record ---------------------------------------
# The host paths come from deploy_db_paths, which resolves each named volume
# through COMPOSE_FILE and ENV_FILE. Its two arms are honest and distinct:
#   - a volume NOT LISTED by `docker volume ls` is ABSENT: it prints an EMPTY
#     line, and the caller treats that as "no data" - DATA_PRESENT=0, the
#     existing "nothing to back up" line, and no --has-data call (with no --db
#     at all it exits 2 and would read as a hard failure).
#   - a LISTED volume whose inspect fails or answers no mountpoint is a HARD
#     FAILURE: deploy_fail has already named the volume and update.sh exits 1.
#     It is NOT "no data".
# --no-backup is an explicit opt-out of the backup only.
echo "update: data"
SCHEMA_RECORDED=0
DATA_PRESENT=0
_udb_paths=$(deploy_db_paths) || exit 1
# deploy_db_paths prints ONE line per named volume, in a fixed order: line 1 is
# sync-api's host path, line 2 whisper-server's. An ABSENT volume prints an
# EMPTY line - it is "no data", not a hard failure - so the two slots are read
# POSITIONALLY and the second never shifts into the first's slot. The values
# stay INDIVIDUAL quoted parameters end to end: a host path may contain a
# space, and an unquoted string (or `set -- $string`) would split it.
_udb_sync_db=''
_udb_whisper_db=''
_udb_slot=0
while IFS= read -r _udb_line; do
    _udb_slot=$((_udb_slot + 1))
    if [ "$_udb_slot" -eq 1 ]; then
        _udb_sync_db=$_udb_line
    elif [ "$_udb_slot" -eq 2 ]; then
        _udb_whisper_db=$_udb_line
    fi
done <<EOF
$_udb_paths
EOF
_udb_db_count=0
if [ -n "$_udb_sync_db" ]; then
    _udb_db_count=$((_udb_db_count + 1))
fi
if [ -n "$_udb_whisper_db" ]; then
    _udb_db_count=$((_udb_db_count + 1))
fi
if [ "$_udb_db_count" -eq 0 ]; then
    echo "update: nothing to back up (no database file exists)"
else
    # --has-data KEEPS --db: that is its contract (verified: --db is only for
    # --has-data/--record-schema). Build the argv from the individual quoted
    # paths, never from an unquoted string.
    set --
    if [ -n "$_udb_sync_db" ]; then set -- "$@" --db "$_udb_sync_db"; fi
    if [ -n "$_udb_whisper_db" ]; then set -- "$@" --db "$_udb_whisper_db"; fi
    has_rc=0
    python3 "$SCRIPT_DIR/backup-data.py" --has-data "$@" || has_rc=$?
    case "$has_rc" in
        0) DATA_PRESENT=1 ;;
        3) echo "update: nothing to back up (no database file exists)" ;;
        *)
            update_fail "cannot tell whether a database file exists"
            exit 1
            ;;
    esac
fi

if [ "$DATA_PRESENT" -eq 1 ]; then
    if [ "$NO_BACKUP" -eq 1 ]; then
        echo "update: backup skipped (--no-backup)"
    else
        echo "update: backup the data"
        # --out reads --sync-db/--whisper-db, NEVER --db. An absent volume
        # contributes NO flag at all (never an empty value), and --out is its
        # own literal argument followed by the individual quoted paths.
        set --
        if [ -n "$_udb_sync_db" ]; then set -- "$@" --sync-db "$_udb_sync_db"; fi
        if [ -n "$_udb_whisper_db" ]; then set -- "$@" --whisper-db "$_udb_whisper_db"; fi
        if ! python3 "$SCRIPT_DIR/backup-data.py" --out "$BACKUP_OUT" "$@" --keep "$KEEP"; then
            update_fail "backup failed; the stack was not changed"
            exit 1
        fi
    fi
    echo "update: schema record"
    # deploy_record_schema KEEPS --db; pass the SAME individual quoted paths.
    set --
    if [ -n "$_udb_sync_db" ]; then set -- "$@" "$_udb_sync_db"; fi
    if [ -n "$_udb_whisper_db" ]; then set -- "$@" "$_udb_whisper_db"; fi
    if ! deploy_record_schema "$SCHEMA_FILE" "$@"; then
        update_fail "schema record failed; the stack was not changed"
        exit 1
    fi
    SCHEMA_RECORDED=1
fi

# ---- 9. swap --------------------------------------------------------------
echo "update: swap"
# The tag RUNNING now, BEFORE the swap: the option-C recovery redeploys
# EXACTLY this tag. It is read from docker (every running service must agree),
# never from the target and never from the remote's tag list. A `mixed:` detail
# is reported and treated as unknown; `unknown` means the recovery must not
# redeploy a guess at all.
RECORDED_TAG=unknown
RECORDED_READ=''
if RECORDED_READ=$(deploy_running_image_tag 2>/dev/null); then
    RECORDED_TAG=$RECORDED_READ
elif [ -n "$RECORDED_READ" ] && [ "$RECORDED_READ" != unknown ]; then
    echo "update: running tag read: $RECORDED_READ"
fi
deploy_training_data_fact
if ! deploy_compose up -d --pull never; then
    update_fail "swap failed"
    exit 1
fi

# ---- 10. health -----------------------------------------------------------
echo "update: health"
bind=$(deploy_env_value BREAKER_BIND_ADDR)
# One published port, the proxy's (ADR-055); every health URL goes through it.
proxy_port=$(deploy_env_value BREAKER_PROXY_PORT)
# The shared builder brackets an IPv6 bind; split its four lines into words.
_health_urls=$(deploy_health_urls "$bind" "$proxy_port")
# shellcheck disable=SC2086
if ! deploy_check_health $_health_urls; then
    update_fail "health check failed"

    # ---- 11. post-swap (option C, BINDING) -------------------------------
    echo "update: post-swap"
    if [ "$SCHEMA_RECORDED" -ne 1 ]; then
        # No data was present, so nothing was recorded and there is no base
        # to compare: leave the stack as it is and report, never redeploy.
        update_report "unknown"
        exit 1
    fi
    verdict=$(update_schema_verdict)
    case "$verdict" in
        unchanged)
            if [ "$RECORDED_TAG" = unknown ]; then
                # The release that was running could not be read before the
                # swap, so there is no tag to redeploy. Never redeploy a guess:
                # leave the stack as it is and name the pre-update backup.
                echo "update: the release that was running could not be read; the stack is left as it is; the pre-update backup is in $BACKUP_OUT"
                exit 1
            fi
            echo "update: schema unchanged; redeploying the recorded tag $RECORDED_TAG once"
            # NO --staging is forwarded: rollback.sh owns its own staging
            # default (a fresh private folder, deploy_staging_default) and
            # CREATES STAGING_PARENT before it checks it. update.sh's $STAGING
            # is the directory update.sh ALREADY pulled into, so it is
            # NON-EMPTY, and git-pull.sh refuses a non-empty --dest (rc 2
            # "--dest exists and is not empty") - forwarding it would make the
            # recovery pull always fail, the exact outcome D6 is about (D6).
            #
            # --tag is forwarded: the recovery redeploys EXACTLY the tag that
            # was RUNNING before the swap, not the remote's "previous of the
            # latest" (which with `update --tag` LOWER than latest is the
            # failing target itself). rollback.sh owns its own --previous
            # default for a standalone run.
            #
            # No --no-cache is forwarded: rollback.sh owns its image build
            # (rollback.sh:222) and ALWAYS builds with --no-cache itself, so
            # the recovery build still carries the rule without update.sh
            # passing anything; that build line is pinned in
            # tests/unit/server/deploy/test_rollback.py. rollback.sh's option
            # table has no --no-cache, so forwarding it would exit 2 and the
            # recovery would always fail. rollback.sh also owns its own
            # --env-file/timeout defaults; update.sh pins only the values it
            # must.
            RUNNING_NOTE=""
            if "$SCRIPT_DIR/rollback.sh" --remote "$REMOTE" --env-file "$ENV_FILE" \
                    --timeout "$TIMEOUT" --recovery --tag "$RECORDED_TAG"; then
                echo "update: recovery ok"
                # The recovery redeployed the recorded tag, so that is what is
                # running now.
                RUNNING_TAG=$RECORDED_TAG
            else
                echo "update: recovery failed; leaving whatever is up"
                # After a FAILED recovery the target says nothing about what
                # is running. Read it from docker; `unknown` when it cannot be
                # read. NEVER the target.
                RUNNING_TAG=$(deploy_running_image_tag 2>/dev/null) || true
                [ -n "$RUNNING_TAG" ] || RUNNING_TAG=unknown
                # The recovery did not become healthy: say so EXPLICITLY, with
                # the recorded tag it tried, the health state and the running
                # tag read above - before the report, so no line reads as a
                # clean result for a tag that was NOT verified healthy.
                echo "update: FAILED: recovery to $RECORDED_TAG did not become healthy (health state: failed; running tag: $RUNNING_TAG)"
                RUNNING_NOTE="recovery failed; not verified healthy"
            fi
            update_report "$verdict" "$RUNNING_TAG" "$RUNNING_NOTE"
            exit 1
            ;;
        changed)
            update_report "$verdict"
            exit 1
            ;;
        *)
            update_report "unknown"
            exit 1
            ;;
    esac
fi

# The anchor is written ONLY after the new release is verified AND healthy. A
# release that did not verify never becomes the installed trust anchor, and a
# release that verified but failed its health check leaves the previous anchor
# in place, so the option-C recovery verifies the previous release against it.
# It lives outside the git checkout, so a pull cannot change it. Every arm of
# the health block above exits, so this block runs on the success path only.
if [ "$WEB_NO_MANIFEST" = 1 ]; then
    WEB_MANIFEST_VERSION=${WEB_INSTALLED_VER:-0.0.0.0}
else
    WEB_MANIFEST_VERSION=$(sed -n '1p' "$WEB_MANIFEST")
fi
if ! deploy_web_state_write "$WEB_STATE_FILE" "$WEB_MANIFEST_VERSION" \
        "$(deploy_web_keys_sha "$WEB_KEYS")"; then
    update_fail "the swap succeeded but the web update state file could not be written"
    exit 1
fi

# ---- 12. vpn-bind (fail closed) -------------------------------------------
echo "update: vpn-bind"
vpn_rc=0
vpn_out=$("$DEPLOY_SCRIPTS_DIR/vpn-bind.sh" --vpn-addr "$bind" --ports "$proxy_port" 2>&1) || vpn_rc=$?
if [ "$vpn_rc" -ne 0 ]; then
    bad_port=$(printf '%s\n' "$vpn_out" | awk '$2 == "exposed" { print $1; exit }')
    if [ -n "$bad_port" ]; then
        # Only a reported exposed bind stops the running version; every other
        # vpn-bind failure (usage error, ss failure, not-listening) leaves it.
        update_fail "port exposed: $bad_port"
        deploy_compose stop
    else
        update_fail "vpn-bind failed"
    fi
    exit 1
fi

if [ "$publish_given" -eq 4 ]; then
    printf 'update: publish\n'
    if ! deploy_publish_release "$APK" "$APK_SIGNATURE" "$VERSION_NAME" "$VERSION_CODE" "$bind" "$proxy_port" "$PUBLIC_URL"; then
        update_fail "the app release could not be published"
        exit 1
    fi
elif ! deploy_publish_own "$REMOTE" "$STAGING" "$KEY_HOST" "$bind" "$proxy_port"; then
    # No --apk: this server fetches the app release of the tag and signs it.
    update_fail "the app release could not be published"
    printf 'update: the server is running, and an app that is served stays; run update.sh again to publish the app\n' >&2
    exit 1
fi

echo "update: ok"
