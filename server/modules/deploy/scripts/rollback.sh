#!/bin/sh
# rollback.sh - deploy the PREVIOUS Breaker release tag.
#
# Usage: rollback.sh --remote REMOTE [--env-file PATH] [--compose FILE]
#                    [--staging DIR] [--backup-out DIR] [--keep N]
#                    [--no-backup] [--timeout SECONDS] [--recovery]
#                    [--tag TAG | --previous]
#
# --keep N is forwarded to backup-data.py: the N most recent stamp
# directories inside --backup-out are kept (default 5). N must be a
# positive integer.
#
# --tag TAG deploys EXACTLY that tag. update.sh's option-C recovery passes the
# tag that was RUNNING before its swap, so a recovery never lands on the
# remote's "previous of the latest" (with `update --tag` LOWER than latest
# that is the failing target itself). --previous deploys the remote's previous
# release tag and is the DEFAULT when no --tag is given. The two are mutually
# exclusive: giving both is a usage error (exit 2).
#
# --recovery is INTERNAL: it is set ONLY by update.sh's option-C UNCHANGED
# arm and is not a user-facing switch. It skips the pre-rollback backup; this
# script never takes a schema record. Every rollback, and --recovery too, verifies
# the website manifest (signature and key list) before the swap; no flag changes that.
# Only a key list that holds no key, installed and incoming, goes on without a signature.
#
# Steps, in order: preflight part 1; pull the previous tag; preflight part 2
# (env file, required names, bind class) and the service-key check; host build;
# image build; backup; swap; health; vpn-bind. Order is load-bearing.
#
# Rollback deploys the tag it is given: the previous release tag by default,
# or EXACTLY the --tag it is passed. It never restores data and never
# down-migrates a schema. It is idempotent in end state (the same tag both
# runs) but it is not "one step further back". A health failure leaves the
# deployed tag running and reports; there is NO second automatic rollback.
#
# Exit: 0 ok; 1 a step failed; 2 usage; 3 no previous tag (git-pull.sh).
# POSIX sh, no bashisms. One line per step on stdout; never a secret VALUE
# (any NAME containing KEY/TOKEN/PASSWORD/SECRET, or the key file content)
# and never BREAKER_WHISPER_FORWARDER_URL, in stdout, stderr, argv or a log;
# only a NAME or a verdict word. The bind address, the proxy port and the four
# health URLs built from them MAY print. ASCII only.

set -eu

# CDPATH= (empty) is deliberate: it stops cd from printing the resolved path.
# shellcheck disable=SC1007
SCRIPT_DIR=$(CDPATH= cd "$(dirname "$0")" && pwd)
# the sourced file is a sibling found through SCRIPT_DIR; `shellcheck -s sh`
# cannot resolve a dynamic path, so the "not following" note is a false positive.
# shellcheck disable=SC1091
. "$SCRIPT_DIR/deploy-common.sh"

# The checkout and the builds must not inherit a restrictive caller umask: a
# root shell with umask 077 would check out 0600 files and build 0600 outputs,
# and the images COPY those trees. rollback.sh writes neither the env file nor
# the service key, so a global 022 is safe here.
umask 022

REMOTE=""
ENV_FILE=/etc/breaker/stack.env
COMPOSE_FILE=""
STAGING=""
BACKUP_OUT=/var/backups/breaker
NO_BACKUP=0
TIMEOUT=5
RECOVERY=0
KEEP=5
TAG=""
TAG_GIVEN=0
PREVIOUS=0

# ---- args ---------------------------------------------------------------
while [ $# -gt 0 ]; do
    case "$1" in
        --remote)
            if [ $# -lt 2 ]; then
                echo "rollback.sh: --remote requires a value" >&2
                exit 2
            fi
            REMOTE=$2
            shift 2
            ;;
        --env-file)
            if [ $# -lt 2 ]; then
                echo "rollback.sh: --env-file requires a value" >&2
                exit 2
            fi
            # ENV_FILE is read by the sourced deploy_preflight, which
            # `shellcheck -s sh` cannot follow; SC2034 is a false positive.
            # shellcheck disable=SC2034
            ENV_FILE=$2
            shift 2
            ;;
        --compose)
            if [ $# -lt 2 ]; then
                echo "rollback.sh: --compose requires a value" >&2
                exit 2
            fi
            COMPOSE_FILE=$2
            shift 2
            ;;
        --staging)
            if [ $# -lt 2 ]; then
                echo "rollback.sh: --staging requires a value" >&2
                exit 2
            fi
            # A relative path would hide a link in its middle from the checks.
            case "$2" in
                /*) ;;
                *)
                    echo "rollback.sh: --staging must be an absolute path (it starts with /)" >&2
                    exit 2
                    ;;
            esac
            STAGING=$2
            shift 2
            ;;
        --backup-out)
            if [ $# -lt 2 ]; then
                echo "rollback.sh: --backup-out requires a value" >&2
                exit 2
            fi
            BACKUP_OUT=$2
            shift 2
            ;;
        --no-backup)
            NO_BACKUP=1
            shift
            ;;
        --keep)
            if [ $# -lt 2 ]; then
                echo "rollback.sh: --keep requires a value" >&2
                exit 2
            fi
            KEEP=$2
            shift 2
            ;;
        --timeout)
            if [ $# -lt 2 ]; then
                echo "rollback.sh: --timeout requires a value" >&2
                exit 2
            fi
            TIMEOUT=$2
            shift 2
            ;;
        --recovery)
            RECOVERY=1
            shift
            ;;
        --tag)
            if [ $# -lt 2 ]; then
                echo "rollback.sh: --tag requires a value" >&2
                exit 2
            fi
            TAG=$2
            TAG_GIVEN=1
            shift 2
            ;;
        --previous)
            PREVIOUS=1
            shift
            ;;
        --*)
            echo "rollback.sh: unknown option $1" >&2
            exit 2
            ;;
        *)
            echo "rollback.sh: unexpected argument $1" >&2
            exit 2
            ;;
    esac
done

if [ -z "$REMOTE" ]; then
    echo "rollback.sh: --remote is required" >&2
    exit 2
fi
# The pull source is exactly one of --tag / --previous: the recovery arm (and
# a standalone run) must never carry two answers.
if [ "$TAG_GIVEN" -eq 1 ] && [ "$PREVIOUS" -eq 1 ]; then
    echo "rollback.sh: --tag and --previous are mutually exclusive" >&2
    exit 2
fi
case "$TIMEOUT" in
    ''|*[!0-9]*)
        echo "rollback.sh: --timeout must be an integer 1..60" >&2
        exit 2
        ;;
esac
if [ "$TIMEOUT" -lt 1 ] || [ "$TIMEOUT" -gt 60 ]; then
    echo "rollback.sh: --timeout must be between 1 and 60" >&2
    exit 2
fi
export TIMEOUT
case "$KEEP" in
    ''|*[!0-9]*)
        echo "rollback.sh: --keep must be a positive integer" >&2
        exit 2
        ;;
esac
if [ "$KEEP" -lt 1 ]; then
    echo "rollback.sh: --keep must be a positive integer" >&2
    exit 2
fi

# Empty when --staging is left out: a refusal then speaks of the default folder.
STAGING_GIVEN=$STAGING
if [ -z "$STAGING" ]; then
    STAGING=$(deploy_staging_default) || {
        deploy_fail "cannot create the default staging directory" || exit 1
    }
fi
STAGING_PARENT=$(deploy_staging_parent "$STAGING")

# ---- 1. preflight part 1: needs no env or compose file ------------------
echo "rollback: preflight part 1"
for tool in git docker curl python3; do
    if ! command -v "$tool" >/dev/null 2>&1; then
        deploy_fail "required tool missing: $tool" || exit 1
    fi
done
# Before a given --staging or its parent is created, and before the pull: whose
# folders hold the staging folder.
deploy_staging_above_ok "$STAGING_PARENT" "$STAGING_GIVEN" || exit 1
if [ ! -d "$STAGING_PARENT" ]; then
    mkdir -p "$STAGING_PARENT" || {
        deploy_fail "cannot create STAGING_PARENT" || exit 1
    }
fi
if ! deploy_dir_writable "$STAGING_PARENT"; then
    deploy_fail "STAGING_PARENT is not a writable directory" || exit 1
fi
if ! deploy_staging_ok "$STAGING"; then
    deploy_fail "--staging must be absent or a real folder of the running user: no link, not writable by group or others" || exit 1
fi
if ! deploy_staging_make "$STAGING"; then
    deploy_fail "--staging cannot be created as a private folder of the running user" || exit 1
fi
if ! compose_version=$(docker compose version 2>/dev/null); then
    deploy_fail "docker compose version is not available (compose v2 is required)" || exit 1
fi
# The shared helper owns the rule: the MAJOR is compared numerically, so
# v2.38.1 and v5.6.0 pass while docker-compose v1 is refused. The caller
# keeps its own two diagnostics ("not available" above, "not v2" here).
if ! deploy_compose_version_ok "$compose_version"; then
    deploy_fail "docker compose version is not v2" || exit 1
fi
if ! docker buildx version >/dev/null 2>&1; then
    echo "rollback: NOTE docker buildx is not available"
fi

# ---- 2. pull the release tag ------------------------------------------
# Exactly one source: --tag TAG (the recorded running tag) or --previous (the
# default). The argv is built from individually QUOTED values.
if [ "$TAG_GIVEN" -eq 1 ]; then
    echo "rollback: pull the recorded release tag $TAG"
else
    echo "rollback: pull the previous release tag"
fi
set -- --remote "$REMOTE" --dest "$STAGING"
if [ "$TAG_GIVEN" -eq 1 ]; then
    set -- "$@" --tag "$TAG"
else
    set -- "$@" --previous
fi
if BREAKER_TAG=$("$DEPLOY_SCRIPTS_DIR/git-pull.sh" "$@"); then
    :
else
    pull_rc=$?
    if [ "$pull_rc" -eq 3 ]; then
        if [ "$TAG_GIVEN" -eq 1 ]; then
            deploy_fail "the named tag is not a release tag on the remote" || exit 3
        fi
        deploy_fail "no previous release tag on the remote" || exit 3
    fi
    deploy_fail "git-pull.sh failed" || exit 1
fi
BREAKER_IMAGE_TAG=$BREAKER_TAG
export BREAKER_IMAGE_TAG
if [ -z "$COMPOSE_FILE" ]; then
    COMPOSE_FILE=$STAGING/server/modules/deploy/docker-compose.yml
fi

# ---- 3. preflight part 2 and the service key ----------------------------
echo "rollback: preflight part 2"
KEY_HOST=$(deploy_env_value BREAKER_SYNC_API_SERVICE_KEY_HOST)
# Before preflight: an older release that reads the whisper key from the env
# file needs that line filled from the key file first; a release that reads
# the key file gets a leftover line removed (deploy_whisper_key_line).
if ! deploy_whisper_key_line "$KEY_HOST"; then
    exit 1
fi
if ! deploy_preflight; then
    exit 1
fi
if [ ! -f "$KEY_HOST" ]; then
    deploy_fail "BREAKER_SYNC_API_SERVICE_KEY_HOST is missing or not a regular file"
    exit 1
fi
if ! deploy_env_mode_ok "$KEY_HOST"; then
    deploy_fail "BREAKER_SYNC_API_SERVICE_KEY_HOST mode is not 0600"
    exit 1
fi
KEY_OWNER=$(stat -c '%u' "$KEY_HOST" 2>/dev/null) || KEY_OWNER=""
if [ "$KEY_OWNER" != "10001" ]; then
    deploy_fail "BREAKER_SYNC_API_SERVICE_KEY_HOST owner is not uid 10001: $KEY_HOST"
    exit 1
fi
if ! deploy_service_key_ok "$KEY_HOST"; then
    deploy_fail "BREAKER_SYNC_API_SERVICE_KEY_HOST is not 43 characters of A-Z a-z 0-9 _ -"
    exit 1
fi

# ---- 4. host build, 5. image build --------------------------------------
echo "rollback: host build"
# gradlew is checked HERE, in the pulled checkout, not in preflight: it is a
# property of the tag, not of the host.
if [ ! -x "$STAGING/gradlew" ]; then
    deploy_fail "gradlew is missing or not executable in the checkout: $STAGING/gradlew" || exit 1
fi
# With training on the training module is built too (its image COPYs the
# installDist tree); otherwise the task is empty and the argv is the three
# modules alone.
# The line does not name model-mirror, whose image COPYs an installDist tree too:
# sync-api's installDist builds :server:modules:model-mirror:installDist with it
# (server/modules/sync-api/build.gradle.kts). A release without that module has no
# such task, and Gradle would refuse the name.
training_task=$(deploy_training_build_task) || {
    deploy_fail "BREAKER_TRAINING must be on or off" || true
    exit 1
}
# The task is one word or nothing; an empty one must vanish from the argv.
# shellcheck disable=SC2086
if ! (cd "$STAGING" && ./gradlew :server:modules:sync-api:installDist :server:modules:whisper-server:installDist :server:modules:web-fe:assemble $training_task); then
    deploy_fail "host build failed" || exit 1
fi
echo "rollback: image build"
if ! deploy_compose build --no-cache; then
    deploy_fail "image build failed" || exit 1
fi
# With training on, the training and trainer-runner images are built here from
# their own recipes (the compose file gives them no build block), tagged with
# this release. A failed build stops before anything starts; nothing is pulled.
if ! deploy_training_images "$STAGING"; then
    deploy_fail "training image build failed" || exit 1
fi

# ---- website manifest verification -----------------------------------------
# The release rolled back to is verified like an update: the signature and the
# key list are checked, and the INSTALLED anchor decides the key. There
# is no no-older check here (going back is the point of a rollback) and no
# escape flag of any kind. This runs before the backup and the swap, so a
# refusal leaves what is running untouched; it also runs on --recovery.
echo "rollback: verify website manifest"
WEB_STATE_FILE=${BREAKER_WEB_STATE_FILE:-/etc/breaker/web-update-state}
WEB_KEYS="$STAGING/server/modules/deploy/web-update-keys.txt"
WEB_MANIFEST="$STAGING/server/modules/deploy/web-manifest.txt"
WEB_SIGNATURE="$STAGING/server/modules/deploy/web-manifest.sig"
if [ ! -e "$WEB_STATE_FILE" ]; then
    deploy_fail "no installed web state file; the rollback is refused" || exit 1
fi
if ! _web_state=$(deploy_web_state_read "$WEB_STATE_FILE"); then
    deploy_fail "the installed web state file cannot be read; the rollback is refused" || exit 1
fi
WEB_INSTALLED_VER=$(printf '%s\n' "$_web_state" | sed -n '1p')
WEB_INSTALLED_SHA=$(printf '%s\n' "$_web_state" | sed -n '2p')
# No key in this release and none installed: no signature check, and one line
# (deploy_web_keyless). Without the two web files there is nothing to compare
# either, and the version on record stays.
WEB_KEYLESS=0
WEB_NO_MANIFEST=0
if deploy_web_keyless "$WEB_KEYS" "$WEB_INSTALLED_SHA" 1; then
    # No key on either side is no key change, whatever blanks the two lists hold.
    WEB_INSTALLED_SHA=''
    WEB_KEYLESS=1
    printf 'rollback: %s\n' "$DEPLOY_WEB_KEYLESS_LINE"
    if deploy_web_no_manifest "$WEB_MANIFEST" "$WEB_SIGNATURE"; then
        WEB_NO_MANIFEST=1
    fi
fi
# The verifier's own text is kept, so the one key-change refusal can add its
# remedy line after that text. Every other outcome prints what it printed before.
if [ "$WEB_NO_MANIFEST" = 1 ]; then
    :
elif _wv_out=$(deploy_verify_web "breaker/web-fe:$BREAKER_IMAGE_TAG" \
        "$WEB_MANIFEST" "$WEB_SIGNATURE" "$WEB_KEYS" \
        "" "$WEB_INSTALLED_SHA" "$WEB_KEYLESS" 0 2>&1); then
    printf '%s\n' "$_wv_out"
else
    printf '%s\n' "$_wv_out" >&2
    case "$_wv_out" in
        *"differs from the installed one"*)
            echo "rollback: this release was signed for a different key list; a rollback cannot cross a key change. Use update.sh --allow-web-key-change to install it." >&2
            ;;
    esac
    deploy_fail "the website manifest did not verify; the rollback is refused and the running version is unchanged" || exit 1
fi
if [ "$WEB_NO_MANIFEST" = 0 ] && ! deploy_web_version_ok "$WEB_MANIFEST"; then
    deploy_fail "the version line of the website manifest is not four numeric parts; the rollback is refused and the running version is unchanged" || exit 1
fi

# ---- 6. backup ----------------------------------------------------------
if [ "$RECOVERY" = 1 ] || [ "$NO_BACKUP" = 1 ]; then
    echo "rollback: backup skipped"
else
    # The backup runs on the HOST, so the two HOST database paths come from
    # the shared deploy_db_paths helper - the same one install.sh and
    # update.sh use. It resolves each named volume through COMPOSE_FILE and
    # ENV_FILE and prints one path per line, sync-api first and
    # whisper-server second; a volume that does not exist prints an EMPTY
    # line, while a `docker volume ls` failure or a listed but
    # uninspectable volume stays a HARD failure (exit 1), never "no data".
    #
    # backup-data.py's --out mode reads --sync-db PATH and --whisper-db PATH
    # (its repeatable --db belongs only to --record-schema and --has-data),
    # so each non-empty host path is passed under its own name: line 1 to
    # --sync-db, line 2 to --whisper-db. An absent volume contributes NO
    # argument at all - never an empty one - and the container path the
    # compose environment sets is never used.
    _rb_db_paths=$(deploy_db_paths) || exit 1
    _rb_sync=''
    _rb_whisper=''
    _rb_line=0
    while IFS= read -r _rb_db; do
        _rb_line=$((_rb_line + 1))
        [ -n "$_rb_db" ] || continue
        if [ "$_rb_line" -eq 1 ]; then
            _rb_sync=$_rb_db
        elif [ "$_rb_line" -eq 2 ]; then
            _rb_whisper=$_rb_db
        fi
    done <<EOF
$_rb_db_paths
EOF
    # Positional parameters, not a concatenated string: a host path may
    # contain a space, and an unquoted expansion would split it into several
    # arguments. Each non-empty path is appended as ONE quoted argv entry.
    set --
    [ -n "$_rb_sync" ] && set -- "$@" --sync-db "$_rb_sync"
    [ -n "$_rb_whisper" ] && set -- "$@" --whisper-db "$_rb_whisper"
    if [ "$#" -eq 0 ]; then
        echo "rollback: no database volume exists; nothing to back up"
    else
        # --keep is appended LAST, as its own quoted pair, so the retention
        # contract is explicit and a host path can never be mistaken for its value.
        set -- "$@" --keep "$KEEP"
        echo "rollback: backup the data"
        if ! python3 "$DEPLOY_SCRIPTS_DIR/backup-data.py" --out "$BACKUP_OUT" "$@"; then
            deploy_fail "backup failed; the stack was not changed" || exit 1
        fi
    fi
fi

# ---- 7. swap ------------------------------------------------------------
echo "rollback: swap in the previous tag"
deploy_training_data_fact
if ! deploy_compose up -d --pull never; then
    deploy_fail "the swap failed" || exit 1
fi

# The web anchor is written only after the verified swap, the way update does,
# so the next normal update is judged against what is really running.
if [ "$WEB_NO_MANIFEST" = 1 ]; then
    WEB_MANIFEST_VERSION=$WEB_INSTALLED_VER
else
    WEB_MANIFEST_VERSION=$(sed -n '1p' "$WEB_MANIFEST")
fi
if ! deploy_web_state_write "$WEB_STATE_FILE" "$WEB_MANIFEST_VERSION" \
        "$(deploy_web_keys_sha "$WEB_KEYS")"; then
    deploy_fail "the swap succeeded but the web state file could not be written" || exit 1
fi

# ---- 8. health ----------------------------------------------------------
echo "rollback: health check"
# One published port, the proxy's (ADR-055); every health URL goes through it.
PROXY_PORT=$(deploy_env_value BREAKER_PROXY_PORT)
BIND_ADDR=$(deploy_env_value BREAKER_BIND_ADDR)
# The shared builder brackets an IPv6 or wildcard bind; its four lines are
# the only URLs the health check sees. A URL is a caller-supplied literal with
# no spaces, so the word split is exact.
# shellcheck disable=SC2046
if ! deploy_check_health $(deploy_health_urls "$BIND_ADDR" "$PROXY_PORT"); then
    deploy_fail "health check failed; the previous tag is left running" || exit 1
fi

# ---- 9. vpn-bind (fail closed) ------------------------------------------
echo "rollback: verify the bind"
PORTS="$PROXY_PORT"
if VPN_OUT=$("$DEPLOY_SCRIPTS_DIR/vpn-bind.sh" --vpn-addr "$BIND_ADDR" --ports "$PORTS"); then
    VPN_RC=0
else
    VPN_RC=$?
fi
if [ "$VPN_RC" -ne 0 ]; then
    # Fail closed ONLY on an exposed bind. Any other vpn-bind failure (a
    # usage error, a tool error, a port that is merely not listening) is
    # reported and the running version is left alone.
    BAD_PORT=$(printf '%s\n' "$VPN_OUT" | awk '$2 == "exposed" { print $1; exit }')
    if [ -n "$BAD_PORT" ]; then
        deploy_fail "vpn-bind refused port $BAD_PORT" || true
        deploy_compose stop
        exit 1
    fi
    deploy_fail "vpn-bind failed" || exit 1
fi

echo "rollback: done"
