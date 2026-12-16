#!/bin/sh
# Check the proxy's settings, render its config, then exec the command.
#
# BREAKER_PROXY_PORT is the listening port (1025-65535: the container runs
# unprivileged). Each BREAKER_PROXY_*_UPSTREAM is an IPv4 address and a port,
# IP:PORT: the stack gives every service a fixed address, and a host name would
# be resolved once at start. Anything else stops the container before nginx
# starts, with the variable's name. BREAKER_PROXY_TRAINING (the stack's training
# switch) decides the training route; BREAKER_PROXY_TRAINING_UPSTREAM is read only
# when it is on.
#
# envsubst replaces only the names listed below; every other $ is nginx's own.
# BREAKER_PROXY_ASSETS and BREAKER_PROXY_RUN_DIR exist for the tests only.
set -eu

assets=${BREAKER_PROXY_ASSETS:-/etc/nginx/breaker}
run_dir=${BREAKER_PROXY_RUN_DIR:-/var/lib/nginx}

fail() {
    printf 'proxy: %s\n' "$1" >&2
    exit 64
}

# is_port VALUE LOW -> success when VALUE is a decimal number in LOW..65535.
is_port() {
    case $1 in
        '' | *[!0-9]* | 0*) return 1 ;;
    esac
    [ "${#1}" -le 5 ] && [ "$1" -ge "$2" ] && [ "$1" -le 65535 ]
}

# is_octet VALUE -> success when VALUE is 0..255 with no leading zero.
is_octet() {
    case $1 in
        '' | *[!0-9]*) return 1 ;;
        0) return 0 ;;
        0*) return 1 ;;
    esac
    [ "${#1}" -le 3 ] && [ "$1" -le 255 ]
}

# check_upstream NAME VALUE -> returns, or stops the container naming NAME.
check_upstream() {
    _name=$1
    _value=$2
    _addr=${_value%:*}
    _port=${_value##*:}
    if [ "$_addr" = "$_value" ]; then
        fail "$_name must be IPv4:PORT"
    fi
    is_port "$_port" 1 || fail "$_name must be IPv4:PORT"
    _rest=$_addr
    _count=0
    while :; do
        _octet=${_rest%%.*}
        is_octet "$_octet" || fail "$_name must be IPv4:PORT"
        _count=$((_count + 1))
        [ "$_rest" = "$_octet" ] && break
        _rest=${_rest#*.}
    done
    [ "$_count" -eq 4 ] || fail "$_name must be IPv4:PORT"
}

: "${BREAKER_PROXY_PORT:?BREAKER_PROXY_PORT is required}"
: "${BREAKER_PROXY_SYNC_API_UPSTREAM:?BREAKER_PROXY_SYNC_API_UPSTREAM is required}"
: "${BREAKER_PROXY_WHISPER_UPSTREAM:?BREAKER_PROXY_WHISPER_UPSTREAM is required}"
: "${BREAKER_PROXY_WEB_FE_UPSTREAM:?BREAKER_PROXY_WEB_FE_UPSTREAM is required}"

is_port "$BREAKER_PROXY_PORT" 1025 || fail "BREAKER_PROXY_PORT must be a port from 1025 to 65535"
check_upstream BREAKER_PROXY_SYNC_API_UPSTREAM "$BREAKER_PROXY_SYNC_API_UPSTREAM"
check_upstream BREAKER_PROXY_WHISPER_UPSTREAM "$BREAKER_PROXY_WHISPER_UPSTREAM"
check_upstream BREAKER_PROXY_WEB_FE_UPSTREAM "$BREAKER_PROXY_WEB_FE_UPSTREAM"

# The training route follows the stack's one training switch, passed in as
# BREAKER_PROXY_TRAINING (the compose file writes ${BREAKER_TRAINING:-off}).
# Exactly `on` forwards /v1/training/ to the one training address and port;
# `off`, empty or unset renders the fixed 503 and no upstream is ever
# connected; any other value stops the container, so a typo is never `on`.
case "${BREAKER_PROXY_TRAINING:-off}" in
    on)
        [ -n "${BREAKER_PROXY_TRAINING_UPSTREAM:-}" ] \
            || fail "BREAKER_PROXY_TRAINING_UPSTREAM is required when BREAKER_PROXY_TRAINING is on"
        check_upstream BREAKER_PROXY_TRAINING_UPSTREAM "$BREAKER_PROXY_TRAINING_UPSTREAM"
        envsubst '${BREAKER_PROXY_TRAINING_UPSTREAM}' \
            < "$assets/training-on.conf.template" \
            > "$run_dir/training.conf"
        printf 'proxy_pass http://%s/health;\nerror_page 502 504 = @training_down;\n' "$BREAKER_PROXY_TRAINING_UPSTREAM" > "$run_dir/training-health.conf"
        ;;
    off)
        cp "$assets/training-off.conf" "$run_dir/training.conf"
        printf 'return 404;\n' > "$run_dir/training-health.conf"
        ;;
    *)
        fail "BREAKER_PROXY_TRAINING must be on or off"
        ;;
esac

envsubst '${BREAKER_PROXY_PORT} ${BREAKER_PROXY_SYNC_API_UPSTREAM} ${BREAKER_PROXY_WHISPER_UPSTREAM} ${BREAKER_PROXY_WEB_FE_UPSTREAM}' \
    < "$assets/nginx.conf.template" \
    > "$run_dir/nginx.conf"

exec "$@"
