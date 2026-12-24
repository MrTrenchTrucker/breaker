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
# Order: preflight; keep a 0600 copy of the old key, with the key owner, and a
# 0600 copy of the env file; stop whisper-server, then sync-api; write the new key
# to a 0600 temp file in the key file's folder and check it; rename it over the
# key file; rewrite the whisper env line (temp file in the env file's folder, with
# the env file's owner and group); start sync-api, then whisper-server; the health
# check; remove the copies.
#
# A failure before the rename, or a signal before it, restarts the stack with the
# old key. A failure after the rename, or a signal after it, puts the env file back
# byte for byte, then the old key file (with its owner), restarts the stack with
# them and exits 1. A signal after the health check has passed leaves the new key
# in place and exits 0, except in the window below. A rerun refuses, and changes
# nothing, while a copy of the old key or of the env file is left beside its file.
# A signal is handled through the phase variable PHASE. The key text is never
# printed, never an argument and never in a docker call.
#
# The window: a signal after the health check has passed, but before PHASE is set to
# done, is handled as a failure after the rename. The env file and the old key file go
# back, the stack restarts with them, and the script exits 1, although the health check
# had passed. The new key is kept, and the exit is 0, only from PHASE=done on.
#
# Exit: 0 rotated (a copy of old secrets that cannot be removed is named on
# stderr); 1 refused, or failed or interrupted with the stack restored; 2 usage
# error.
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
deploy_service_key_ok "$HOST_KEY" || { cat "$HOST_KEY" >/dev/null 2>&1 || refuse "the service key file could not be read"; refuse "the service key file is not 43 characters of A-Z a-z 0-9 _ -"; }
# A copy left beside the key file or the env file means the two may disagree: a
# rerun refuses, names every copy it finds with its exact recovery, and changes
# nothing.
_rr_msg=""
for _rr_left in "$(dirname "$HOST_KEY")"/.rotate-service-key.old.*; do
    [ -e "$_rr_left" ] || break
    _rr_msg="$_rr_msg a copy of the old key is left beside the key file ($_rr_left). To keep the old key run: mv '$_rr_left' '$HOST_KEY', then set $WHISPER in the env file to the key file's value. To keep the new key run: rm -f '$_rr_left', then set $WHISPER in the env file to the key file's value."
done
for _rr_env in "$(dirname "$ENV_FILE")"/.rotate-service-key.prior-env.*; do
    [ -e "$_rr_env" ] || break
    _rr_msg="$_rr_msg a copy of the env file is left beside the env file ($_rr_env). Check that $WHISPER in the env file holds the key file's value, then run: rm -f '$_rr_env'."
done
[ -z "$_rr_msg" ] || refuse "rotation refused, nothing was changed:$_rr_msg Start the stack by hand after the recovery."
ENV_KEY=$(deploy_env_value "$WHISPER")
[ -n "$ENV_KEY" ] || refuse "$WHISPER is empty: this script rotates only a stack whose env line matches the key file"
DISK_KEY=$(cat "$HOST_KEY") || refuse "the service key file could not be read"
[ "$DISK_KEY" = "$ENV_KEY" ] || refuse "the service key file does not match $WHISPER"
OLD_UID=$(stat -c %u "$HOST_KEY" 2>/dev/null) || refuse "the service key file owner could not be read"
ENV_OWNER=$(stat -c '%u:%g' "$ENV_FILE" 2>/dev/null) || refuse "the env file owner could not be read"
# The training container mounts the same key file. With the switch off, one that
# is still running keeps the old inode, so the rotation is refused. This is only
# a read of the container list: nothing is stopped.
_running=$(deploy_compose ps --services --status running) || refuse "the running containers could not be read; nothing was changed"
printf '%s\n' "$_running" | grep -qx training && refuse "the training container is running while BREAKER_TRAINING is off: it mounts the service key file and would keep the old key; stop it by hand, then retry"

KEY_DIR=$(dirname "$HOST_KEY")
ENV_DIR=$(dirname "$ENV_FILE")
OLD_COPY="$KEY_DIR/.rotate-service-key.old.$$"
NEW_TMP="$KEY_DIR/.rotate-service-key.new.$$.tmp"
ENV_TMP="$ENV_DIR/.rotate-service-key.env.$$.tmp"
ENV_COPY="$ENV_DIR/.rotate-service-key.prior-env.$$"

# drop_copy PATH - remove a copy of an old file. A copy that stays is named, with
# its full path, on stderr; the rotation itself is not changed by it.
drop_copy() {
    rm -f "$1" || echo "rotate-service-key.sh: could not remove $1: delete it by hand, it holds an old secret" >&2
}

# ---- steps ------------------------------------------------------------------
stack_stop() {
    deploy_compose stop whisper-server && deploy_compose stop sync-api
}

stack_up() {
    deploy_training_data_fact && deploy_compose up -d --pull never --force-recreate sync-api && deploy_compose up -d --pull never whisper-server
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
    # The env file's bytes, taken before any rewrite, so a restore is byte-exact.
    (umask 077; cp "$ENV_FILE" "$ENV_COPY") || return 1
    chown "$ENV_OWNER" "$ENV_COPY" || return 1
    chmod 600 "$ENV_COPY"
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
    chmod 600 "$ENV_TMP" || { rm -f "$ENV_TMP"; return 1; }
    chown "$ENV_OWNER" "$ENV_TMP" || { rm -f "$ENV_TMP"; return 1; }
    WHISPER_KEY_FILE="$1" awk -v prefix="$WHISPER=" '
        BEGIN {
            key = ""; keyfile = ENVIRON["WHISPER_KEY_FILE"]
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
    mv "$ENV_TMP" "$ENV_FILE" || { rm -f "$ENV_TMP"; return 1; }
}

# fail_before REASON - the key has not changed: restart the stack with it, then
# remove the copies.
fail_before() {
    trap '' HUP INT TERM
    rm -f "$NEW_TMP" "$ENV_COPY"
    if stack_up; then
        rm -f "$OLD_COPY"
        refuse "rotation failed before the key changed ($1): the old key is still in place and the stack was restarted with it"
    fi
    rm -f "$OLD_COPY"
    refuse "rotation failed before the key changed ($1): the old key is still in place, but the stack did not restart: start it by hand"
}

# key_env_text - set _ke_k and _ke_e (old or new: what the key file and the env line hold)
# and _fa_state. The old key is in OLD_COPY: call before any copy is removed.
key_env_text() {
    _ke_old=$(cat "$OLD_COPY" 2>/dev/null); _ke_k=new; _ke_e=new
    [ "$(cat "$HOST_KEY" 2>/dev/null)" = "$_ke_old" ] && _ke_k=old
    [ "$(deploy_env_value "$WHISPER")" = "$_ke_old" ] && _ke_e=old
    [ "$_ke_k" = "$_ke_e" ] && _fa_state="the key file and the env line both hold the $_ke_k key" || _fa_state="the key file holds the $_ke_k key and the env line holds the $_ke_e key"
}

# fail_after REASON - the key has changed: put the env file back byte for byte
# from its copy, then the old key file with its owner and mode, restart the stack
# with them, then exit 1. Each copy is removed only once it has been put back, or
# once the key file and the env file agree on the new key.
fail_after() {
    trap '' HUP INT TERM
    deploy_compose stop whisper-server >/dev/null 2>&1
    deploy_compose stop sync-api >/dev/null 2>&1
    # The env file goes back first, from its copy.
    if ! mv "$ENV_COPY" "$ENV_FILE"; then
        key_env_text
        rm -f "$ENV_TMP" "$OLD_COPY" "$ENV_COPY"
        rm -f "$NEW_TMP"; refuse "rotation failed after the key changed ($1): the env line could not be put back; $_fa_state; the stack is stopped: start it by hand"
    fi
    if ! mv "$OLD_COPY" "$HOST_KEY"; then
        if set_env_key "$HOST_KEY"; then
            key_env_text
            rm -f "$OLD_COPY" "$ENV_COPY"
            rm -f "$NEW_TMP"; refuse "rotation failed after the key changed ($1): the old key file could not be put back: $_fa_state; the stack is stopped: start it by hand"
        fi
        key_env_text
        rm -f "$NEW_TMP"; refuse "rotation failed after the key changed ($1): the old key file could not be put back: the key file holds the $_ke_k key, the env line holds the $_ke_e key, and the copy of the old key is kept at $OLD_COPY; the stack is stopped: start it by hand"
    fi
    rm -f "$NEW_TMP" "$ENV_TMP"
    if stack_up; then
        refuse "rotation failed after the key changed ($1): the old key and its env line are back and the stack was restarted with them"
    fi
    refuse "rotation failed after the key changed ($1): the old key and its env line are back, but the stack did not restart: start it by hand"
}

# on_signal - HUP, INT or TERM: recover from the phase reached, then exit 1; after
# the health check has passed the new key stays in place and it exits 0 (not in the
# window before PHASE=done: see the header).
on_signal() {
    trap '' HUP INT TERM
    case "$PHASE" in
        none|copy)
            rm -f "$OLD_COPY" "$ENV_COPY" "$NEW_TMP"
            refuse "interrupted by a signal before anything was changed"
            ;;
        stopping|keyed)
            fail_before "interrupted by a signal"
            ;;
        renamed)
            fail_after "interrupted by a signal"
            ;;
        *)
            drop_copy "$OLD_COPY"
            drop_copy "$ENV_COPY"
            echo "rotate-service-key.sh: interrupted by a signal after the rotation finished: the new key and the stack are in place" >&2
            exit 0
            ;;
    esac
}

trap on_signal HUP INT TERM
PHASE=copy
make_old_copy || { rm -f "$OLD_COPY" "$ENV_COPY"; refuse "the old key copy could not be made with the key owner; nothing was changed"; }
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
drop_copy "$OLD_COPY"
drop_copy "$ENV_COPY"
echo "rotate-service-key.sh: rotated; the stack is up with the new key"
exit 0
