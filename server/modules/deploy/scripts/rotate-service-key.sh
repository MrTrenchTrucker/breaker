#!/usr/bin/env sh
# rotate-service-key.sh - rotate the sync-api and whisper-server service key in
# the compose stack, without deleting the host key file.
#
# Usage: rotate-service-key.sh [--env-file FILE] [--host-key FILE]
#
# --env-file defaults to /etc/breaker/stack.env. --host-key defaults to the env
# file's BREAKER_SYNC_API_SERVICE_KEY_HOST, or, when that line is empty, to
# /etc/breaker/sync-api-service-key (BREAKER_KEY_HOST_DEFAULT overrides it, as
# install.sh does).
#
# The host key file is replaced by a rename and never deleted: sync-api gets it
# as a read-only bind mount, and a missing host file is created by the container
# runtime as an empty directory, which sync-api refuses. A renamed file is a new
# inode, so sync-api is started with --force-recreate. The whisper env line is
# changed to the new value, and both containers are started again. While the
# training switch is on the rotation is refused: the training service mounts the
# same key file.
#
# Order: preflight; keep a 0600 copy of the old key, with the key owner; stop
# whisper-server, then sync-api; write the new key to a 0600 temp file in the key
# file's folder and check it; rename it over the key file; rewrite the whisper
# env line (temp file in the env file's folder, with the env file's owner and
# group); start sync-api, then whisper-server; the health check; remove the copy.
#
# A failure before the rename, or a signal before it, restarts the stack with the
# old key. A failure after the rename, or a signal after it, puts the old key
# file (with its owner) and the old env line back, restarts the stack with them
# and exits 1. A signal is handled through the phase variable PHASE. The key
# text is never printed, never an argument and never in a docker call.
#
# Exit: 0 rotated; 1 refused, or failed or interrupted with the stack restored;
# 2 usage error.
#
# POSIX sh. Needs python3 and docker compose; the health check needs curl.

umask 077
me="rotate-service-key.sh"
PHASE=none

SCRIPT_DIR=$(CDPATH='' cd "$(dirname "$0")" && pwd)
# shellcheck disable=SC1091
. "$SCRIPT_DIR/deploy-common.sh"

ENV_FILE=/etc/breaker/stack.env
HOST_KEY=""
COMPOSE_FILE="$SCRIPT_DIR/../docker-compose.yml"
WHISPER=BREAKER_WHISPER_SYNC_API_SERVICE_KEY

usage() {
    echo "usage: $me [--env-file FILE] [--host-key FILE]" >&2
    exit 2
}

refuse() {
    deploy_fail "$1" || true
    exit 1
}

while [ $# -gt 0 ]; do
    case "$1" in
        --env-file)
            [ $# -ge 2 ] && [ -n "$2" ] || usage
            ENV_FILE=$2
            shift 2
            ;;
        --host-key)
            [ $# -ge 2 ] && [ -n "$2" ] || usage
            HOST_KEY=$2
            shift 2
            ;;
        *)
            usage
            ;;
    esac
done

# ---- preflight: nothing is changed on any refusal here ---------------------
[ -f "$ENV_FILE" ] || refuse "the env file is missing"
deploy_env_mode_ok "$ENV_FILE" || refuse "ENV_FILE mode is not 0600"
[ -f "$COMPOSE_FILE" ] || refuse "the compose file is missing"
deploy_training_mode >/dev/null || refuse "BREAKER_TRAINING must be on or off"
[ "$(deploy_training_mode)" = off ] || refuse "rotation is refused while BREAKER_TRAINING is on: the training service mounts the service key file"
[ -n "$(deploy_env_value BREAKER_BIND_ADDR)" ] && [ -n "$(deploy_env_value BREAKER_PROXY_PORT)" ] \
    || refuse "BREAKER_BIND_ADDR and BREAKER_PROXY_PORT must be set for the health check"
if [ -z "$HOST_KEY" ]; then
    HOST_KEY=$(deploy_env_value BREAKER_SYNC_API_SERVICE_KEY_HOST)
fi
if [ -z "$HOST_KEY" ]; then
    HOST_KEY=${BREAKER_KEY_HOST_DEFAULT:-/etc/breaker/sync-api-service-key}
fi
[ -f "$HOST_KEY" ] && [ ! -L "$HOST_KEY" ] || refuse "the service key file is missing or a link"
deploy_env_mode_ok "$HOST_KEY" || refuse "the service key file mode is not 0600"
deploy_service_key_ok "$HOST_KEY" || refuse "the service key file is not 43 characters of A-Z a-z 0-9 _ -"
ENV_KEY=$(deploy_env_value "$WHISPER")
[ -n "$ENV_KEY" ] || refuse "$WHISPER is empty: this script rotates only a stack whose env line matches the key file"
DISK_KEY=$(cat "$HOST_KEY") || refuse "the service key file could not be read"
[ "$DISK_KEY" = "$ENV_KEY" ] || refuse "the service key file does not match $WHISPER"
OLD_UID=$(stat -c %u "$HOST_KEY" 2>/dev/null) || refuse "the service key file owner could not be read"
ENV_OWNER=$(stat -c '%u:%g' "$ENV_FILE" 2>/dev/null) || refuse "the env file owner could not be read"

KEY_DIR=$(dirname "$HOST_KEY")
ENV_DIR=$(dirname "$ENV_FILE")
OLD_COPY="$KEY_DIR/.rotate-service-key.old.$$"
NEW_TMP="$KEY_DIR/.rotate-service-key.new.$$.tmp"
ENV_TMP="$ENV_DIR/.rotate-service-key.env.$$.tmp"

# ---- steps ------------------------------------------------------------------
stack_stop() {
    deploy_compose stop whisper-server && deploy_compose stop sync-api
}

stack_up() {
    deploy_compose up -d --pull never --force-recreate sync-api && deploy_compose up -d --pull never whisper-server
}

health_ok() {
    _ho_urls=$(deploy_health_urls "$(deploy_env_value BREAKER_BIND_ADDR)" "$(deploy_env_value BREAKER_PROXY_PORT)") || return 1
    # The URLs are one per line with no spaces: split them back into words.
    # shellcheck disable=SC2086
    deploy_check_health $_ho_urls
}

make_old_copy() {
    (umask 077; cp "$HOST_KEY" "$OLD_COPY") || return 1
    chown "$OLD_UID" "$OLD_COPY" || return 1
    chmod 600 "$OLD_COPY"
}

make_new_key() {
    (umask 077; : > "$NEW_TMP") || return 1
    chmod 600 "$NEW_TMP" || return 1
    python3 -I - "$NEW_TMP" <<'PY' || return 1
import secrets
import sys
with open(sys.argv[1], "w", encoding="utf-8") as handle:
    handle.write(secrets.token_urlsafe(32))
PY
    chown "$OLD_UID" "$NEW_TMP" || return 1
    chmod 600 "$NEW_TMP" || return 1
    deploy_env_mode_ok "$NEW_TMP" && deploy_service_key_ok "$NEW_TMP"
}

# set_env_key KEYFILE - write the whisper env line from KEYFILE through a temp
# file in the env file's folder, with the env file's owner and group. The value
# is read by awk and never an argument.
set_env_key() {
    (umask 077; : > "$ENV_TMP") || return 1
    chmod 600 "$ENV_TMP" || return 1
    chown "$ENV_OWNER" "$ENV_TMP" || { rm -f "$ENV_TMP"; return 1; }
    awk -v keyfile="$1" -v prefix="$WHISPER=" '
        BEGIN {
            key = ""
            while ((getline line < keyfile) > 0) { key = line; break }
            close(keyfile)
        }
        index($0, prefix) == 1 { print prefix key; done = 1; next }
        { print }
        END {
            if (key == "") exit 3
            if (!done) print prefix key
        }
    ' "$ENV_FILE" > "$ENV_TMP" || { rm -f "$ENV_TMP"; return 1; }
    mv "$ENV_TMP" "$ENV_FILE"
}

# fail_before REASON - the key has not changed: restart the stack with it, then
# remove the copy of the old key.
fail_before() {
    trap '' HUP INT TERM
    rm -f "$NEW_TMP" "$ENV_TMP"
    if stack_up; then
        rm -f "$OLD_COPY"
        refuse "rotation failed before the key changed ($1): the old key is still in place and the stack was restarted with it"
    fi
    rm -f "$OLD_COPY"
    refuse "rotation failed before the key changed ($1): the old key is still in place, but the stack did not restart: start it by hand"
}

# fail_after REASON - the key has changed: put the old key file and the old env
# line back, restart the stack with them, then exit 1. The copy of the old key
# is removed only once it has been moved back into place.
fail_after() {
    trap '' HUP INT TERM
    deploy_compose stop whisper-server >/dev/null 2>&1
    deploy_compose stop sync-api >/dev/null 2>&1
    if ! mv "$OLD_COPY" "$HOST_KEY"; then
        refuse "rotation failed after the key changed ($1) and the old key file could not be put back: a copy of it is kept beside the key file"
    fi
    if ! set_env_key "$HOST_KEY"; then
        refuse "rotation failed after the key changed ($1): the old key file is back, but the env line could not be put back"
    fi
    rm -f "$NEW_TMP" "$ENV_TMP"
    if stack_up; then
        refuse "rotation failed after the key changed ($1): the previous key and its env line are back and the stack was restarted with them"
    fi
    refuse "rotation failed after the key changed ($1): the previous key and its env line are back, but the stack did not restart: start it by hand"
}

# on_signal - HUP, INT or TERM: recover from the phase reached, then exit 1.
on_signal() {
    trap '' HUP INT TERM
    case "$PHASE" in
        none|copy)
            rm -f "$OLD_COPY" "$NEW_TMP" "$ENV_TMP"
            refuse "interrupted by a signal before anything was changed"
            ;;
        stopping|keyed)
            fail_before "interrupted by a signal"
            ;;
        renamed)
            fail_after "interrupted by a signal"
            ;;
        *)
            rm -f "$OLD_COPY" "$NEW_TMP" "$ENV_TMP"
            refuse "interrupted by a signal after the rotation finished: the new key and the stack are in place"
            ;;
    esac
}

trap on_signal HUP INT TERM
PHASE=copy
make_old_copy || { rm -f "$OLD_COPY"; refuse "the old key copy could not be made with the key owner; nothing was changed"; }
PHASE=stopping
stack_stop || fail_before "the stack did not stop"
PHASE=keyed
make_new_key || fail_before "the new key could not be made"
PHASE=renamed
mv "$NEW_TMP" "$HOST_KEY" || fail_before "the key file could not be replaced"
set_env_key "$HOST_KEY" || fail_after "the env line could not be changed"
stack_up || fail_after "the stack did not start with the new key"
health_ok || fail_after "the health check did not pass with the new key"
PHASE=done
rm -f "$OLD_COPY"
echo "rotate-service-key.sh: rotated; the stack is up with the new key"
exit 0
