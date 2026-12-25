# deploy-common.sh - shared helpers for the Breaker deploy scripts.
#
# SOURCE this file, never execute it:
#
#     SCRIPT_DIR=$(dirname "$0")
#     . "$SCRIPT_DIR/deploy-common.sh"
#
# It prints nothing at source time. It defines:
#
#   deploy_fail MSG...              print "deploy: MSG" on stderr, return 1
#   deploy_addr_class ADDR          print one verdict word: private, loopback,
#                                   public, wildcard or empty; exit 0 for
#                                   private/loopback, 1 otherwise
#   deploy_url_host ADDR            print ADDR as a URL host: [ADDR] when it
#                                   contains a colon (IPv6) or is the wildcard
#                                   `*`; one bracket pair already present is
#                                   kept; anything else unchanged
#   deploy_health_urls BIND PORT    print four lines, one per health URL, all
#                                   through the one published port (ADR-055):
#                                   http://HOST:PORT/health (the proxy) and
#                                   /health/sync-api, /health/whisper-server,
#                                   /health/web-fe; HOST from deploy_url_host;
#                                   a fifth, /health/training, only when
#                                   deploy_training_mode prints on
#   deploy_staging_parent DIR       print the folder that holds DIR; a trailing
#                                   "/" or "/." of DIR does not count
#   deploy_staging_ok DIR           exit 0 iff DIR is absent, or a real directory
#                                   (no link) of the running uid that group and
#                                   world cannot write
#   deploy_staging_make DIR         exit 0 iff DIR passes deploy_staging_ok and
#                                   exists afterwards: an absent DIR is created
#                                   with mode 0700
#   deploy_env_mode_ok PATH         exit 0 iff PATH is a regular file, mode 0600
#   deploy_compose_version_ok ANSWER exit 0 iff the compose version named by a
#                                   `docker compose version` ANSWER has a MAJOR
#                                   component that is numerically >= 2; 1.x,
#                                   an empty answer and unparsable text fail
#   deploy_java_ok                  exit 0 iff the Java that gradlew takes
#                                   (JAVA_HOME, else java on PATH) runs and says
#                                   version 25 or newer
#   deploy_preflight                check ENV_FILE, COMPOSE_FILE, STAGING_PARENT,
#                                   the training switch, and that ENV_FILE has
#                                   no COMPOSE_PROFILES line
#   deploy_training_mode            print on or off from ENV_FILE's
#                                   BREAKER_TRAINING (no line, empty or off is
#                                   off); 1 for any other value
#   deploy_training_profiles        print the two training profiles, one per
#                                   line, when training is on; nothing when off
#   deploy_training_build_task      print the training host-build task when
#                                   training is on; nothing otherwise
#   deploy_training_images CONTEXT  when training is on, docker build the
#                                   training and trainer-runner images from
#                                   CONTEXT (the checkout) with their own
#                                   recipes, tagged BREAKER_IMAGE_TAG; nothing
#                                   when off; never pulls
#   deploy_training_data_fact       before an `up`: export
#                                   BREAKER_SYNC_API_TRAINING_DATA, maybe or
#                                   never; always 0
#   deploy_compose ARGS...          docker compose --env-file ENV_FILE -p
#                                   breaker -f COMPOSE_FILE [--profile P]... ARGS
#   deploy_whisper_key_line KEYHOST make ENV_FILE's whisper key line match the
#                                   release: filled from KEYHOST when
#                                   COMPOSE_FILE still needs it, removed when
#                                   it reads the key file instead
#   deploy_check_health URL...      run health-check.sh, retrying every
#                                   HEALTH_STEP seconds (default 2) until it
#                                   passes or HEALTH_WAIT seconds (default 60)
#                                   are spent; 0 on a pass, else the last code
#   deploy_record_schema OUT DB...  run backup-data.py --record-schema
#   deploy_has_data DB...           run backup-data.py --has-data, return its code
#   deploy_db_paths                 print the two host database paths, one per
#                                   line; an absent volume prints an empty line
#   deploy_running_image_tag        print the image tag of EVERY running
#                                   breaker service (model-mirror left out, see
#                                   the function): the one tag when they all
#                                   agree; `mixed: svc=tag, ...` when they
#                                   DIFFER; `unknown` when nothing is running
#                                   or ANY read fails. Exit 0 only when the
#                                   answer is a single tag
#   deploy_web_state_read PATH      print the installed web-release record at
#                                   PATH: line 1 is the manifest version
#                                   (A.B.C.D), line 2 is the sha256 of the key
#                                   file that verified that release. Print
#                                   NOTHING and exit 0 when the file is ABSENT
#                                   (first run); exit 1 when it is present but
#                                   unreadable or does not hold exactly those two
#                                   well-formed lines. The anchor is what was
#                                   INSTALLED, never the incoming checkout
#   deploy_web_state_write PATH VER SHA write VER and SHA to PATH atomically
#                                   (temp file plus mv), mode 0600. Called only
#                                   after a VERIFIED swap, so the anchor is never
#                                   written for a release that did not verify
#   deploy_web_keyless KEYS SHA HAVE_STATE
#                                   exit 0 iff the web key list KEYS holds no key
#                                   and the installed state names none
#   deploy_web_no_manifest MANIFEST SIGNATURE
#                                   exit 0 iff neither web file is there
#   deploy_web_version_ok MANIFEST  exit 0 iff line 1 is four numeric parts
#   deploy_web_keys_sha KEYS        print the sha256 to record for KEYS
#   deploy_public_url_keep URL      write URL to ENV_FILE's BREAKER_PUBLIC_URL
#   deploy_phone_base BIND PORT     print the address the phones use: ENV_FILE's
#                                   BREAKER_PUBLIC_URL, else http://BIND:PORT
#   deploy_stamp_address            print the address that goes into the app of
#                                   this server, from ENV_FILE; nothing when a
#                                   phone could not reach it; always 0
#   deploy_app_release_base REMOTE  print the address of the app releases, from
#                                   ENV_FILE's BREAKER_APP_RELEASE_BASE or a
#                                   GitHub REMOTE; nothing when there is neither
#   deploy_app_version CHECKOUT     print the app's version name and code
#   deploy_publish_own REMOTE CHECKOUT KEY_HOST BIND PORT
#                                   fetch, sign with this server's own keys and
#                                   serve the app release of CHECKOUT
#
# POSIX sh, no bashisms. It never prints an environment VALUE, only a NAME or
# a verdict word. The address ranges are the ones in scripts/vpn-bind.sh; the
# pinning test in tests/unit/server/deploy/test_deploy_common.py proves the
# two agree address by address.
#
# A sourced file has no path of its own, so the sibling scripts are found
# through SCRIPT_DIR (every caller sets it before sourcing) or, failing that,
# through the sourcing script's own path.

# CDPATH= (empty) is deliberate: it stops cd from printing the resolved path.
# shellcheck disable=SC1007
DEPLOY_SCRIPTS_DIR=${SCRIPT_DIR:-$(CDPATH= cd "$(dirname "$0")" && pwd)}

deploy_fail() {
    printf 'deploy: %s\n' "$*" >&2
    return 1
}

# deploy_addr_class ADDR -> one verdict word on stdout; 0 private/loopback.
# The ranges are exactly vpn-bind.sh's: 10/8, 172.16/12 and the RFC1918
# third block, 100.64/10, 169.254/16, IPv6 fc00::/7 and fe80::/10, plus
# loopback. A wildcard spelling is refused, and anything else that is not
# private is public. ss writes IPv6 in brackets, so one bracket pair is accepted.
deploy_addr_class() {
    _dac_addr=${1:-}
    case "$_dac_addr" in
        \[*\]) _dac_addr=${_dac_addr#[}; _dac_addr=${_dac_addr%]} ;;
    esac
    if [ -z "$_dac_addr" ]; then
        printf 'empty\n'
        return 1
    fi
    case "$_dac_addr" in
        '*'|'0.0.0.0'|'::')
            printf 'wildcard\n'
            return 1
            ;;
    esac
    case "$_dac_addr" in
        *:*)
            # IPv6 is classed by the first group as ss writes it, exactly as
            # vpn-bind.sh does: fc00::/7 is fc/fd plus two hex digits, and
            # fe80::/10 is fe8x to febx. Short forms and site-local are
            # public, so the check fails closed.
            case "$_dac_addr" in
                ::1) printf 'loopback\n'; return 0 ;;
                [fF][cCdD][0-9a-fA-F][0-9a-fA-F]:*) printf 'private\n'; return 0 ;;
                [fF][eE][89abAB][0-9a-fA-F]:*) printf 'private\n'; return 0 ;;
            esac
            printf 'public\n'
            return 1
            ;;
    esac
    case "$_dac_addr" in
        127.*) printf 'loopback\n'; return 0 ;;
        10.*) printf 'private\n'; return 0 ;;
        192.168.*) printf 'private\n'; return 0 ;;
        169.254.*) printf 'private\n'; return 0 ;;
        172.*)
            case "$_dac_addr" in
                172.1[6-9].*) printf 'private\n'; return 0 ;;
                172.2[0-9].*) printf 'private\n'; return 0 ;;
                172.3[01].*) printf 'private\n'; return 0 ;;
            esac
            ;;
        100.*)
            case "$_dac_addr" in
                100.6[4-9].*) printf 'private\n'; return 0 ;;
                100.[789][0-9].*) printf 'private\n'; return 0 ;;
                100.1[01][0-9].*) printf 'private\n'; return 0 ;;
                100.12[0-7].*) printf 'private\n'; return 0 ;;
            esac
            ;;
    esac
    printf 'public\n'
    return 1
}

# deploy_url_host ADDR -> ADDR spelled as a URL host, one line, nothing else.
# An IPv6 literal is bracketed (`fd00::5` -> `[fd00::5]`) because `host:port`
# is ambiguous otherwise; one bracket pair already present is kept as it is.
# The wildcard `*` is bracketed too, so a health URL never carries a bare glob
# character. A plain IPv4 address or hostname is printed unchanged.
deploy_url_host() {
    _duh_addr=${1:-}
    case "$_duh_addr" in
        \[*\]) _duh_addr=${_duh_addr#[}; _duh_addr=${_duh_addr%]} ;;
    esac
    case "$_duh_addr" in
        *:*|'*') printf '[%s]\n' "$_duh_addr" ;;
        *) printf '%s\n' "$_duh_addr" ;;
    esac
}

# deploy_health_urls BIND PROXY_PORT -> four lines, one per health URL, all
# through the proxy, the stack's one published port (ADR-055): the proxy's own
# /health, then each service's /health as the proxy forwards it. A fifth line,
# /health/training, is added only when deploy_training_mode prints on; with
# training off, or a bad BREAKER_TRAINING value, there are exactly four lines.
# Host taken from deploy_url_host. Nothing else on stdout; a usage diagnostic
# goes to stderr through deploy_fail.
deploy_health_urls() {
    [ $# -eq 2 ] || {
        deploy_fail "deploy_health_urls requires BIND PROXY_PORT"
        return 2
    }
    _dhu_host=$(deploy_url_host "$1")
    printf 'http://%s:%s/health\n' "$_dhu_host" "$2"
    printf 'http://%s:%s/health/sync-api\n' "$_dhu_host" "$2"
    printf 'http://%s:%s/health/whisper-server\n' "$_dhu_host" "$2"
    printf 'http://%s:%s/health/web-fe\n' "$_dhu_host" "$2"
    if [ "$(deploy_training_mode)" = "on" ]; then
        printf 'http://%s:%s/health/training\n' "$_dhu_host" "$2"
    fi
}

# deploy_env_mode_ok PATH -> 0 iff PATH is a regular file whose mode is
# exactly 0600 (no group/other bits, no special bits). Prints nothing.
deploy_env_mode_ok() {
    [ -f "${1:-}" ] || return 1
    [ "$(stat -c '%a' "$1" 2>/dev/null)" = "600" ]
}

# deploy_service_key_ok FILE -> 0 iff FILE is a regular file (a link is refused)
# whose content is exactly 43 characters of A-Z a-z 0-9 _ -, with at most one
# trailing newline and nothing else. Counts are taken on bytes under LC_ALL=C.
# The value is read through a pipe: it is never printed, never an argument and
# never exported. Prints nothing.
deploy_service_key_ok() {
    [ -f "${1:-}" ] && [ ! -L "$1" ] || return 1
    _dsk_alpha=$(LC_ALL=C tr -cd 'A-Za-z0-9_-' < "$1" | LC_ALL=C wc -c | tr -d ' ')
    [ "$_dsk_alpha" -eq 43 ] || return 1
    _dsk_other=$(LC_ALL=C tr -d '\055A-Za-z0-9_\n' < "$1" | LC_ALL=C wc -c | tr -d ' ')
    [ "$_dsk_other" -eq 0 ] || return 1
    _dsk_nl=$(LC_ALL=C tr -cd '\n' < "$1" | LC_ALL=C wc -c | tr -d ' ')
    case "$_dsk_nl" in
        0) return 0 ;;
        1) [ "$(LC_ALL=C tail -c 1 "$1" | LC_ALL=C tr -d '\n' | LC_ALL=C wc -c | tr -d ' ')" -eq 0 ] ;;
        *) return 1 ;;
    esac
}

# deploy_running_uid -> prints the real uid of this shell, read from
# /proc/self/status with shell builtins only (no `id` binary needed).
deploy_running_uid() {
    _dru_uid=""
    while IFS= read -r _dru_line; do
        case "$_dru_line" in
            Uid:*) set -- $_dru_line; _dru_uid=$2 ;;
        esac
    done < /proc/self/status
    [ -n "$_dru_uid" ] || return 1
    printf '%s\n' "$_dru_uid"
}

# deploy_mode_unsafe MODE -> 0 iff MODE (an octal mode from stat %a) is group-
# or world-writable without the sticky bit.
deploy_mode_unsafe() {
    _dmu_mode=$1
    # stat drops leading zeros (77 is 0077), so pad a short mode first.
    case "$_dmu_mode" in
        ?|??) _dmu_mode=00$_dmu_mode ;;
    esac
    _dmu_perm=${_dmu_mode#"${_dmu_mode%???}"}
    _dmu_group=${_dmu_perm#?}
    _dmu_group=${_dmu_group%?}
    _dmu_other=${_dmu_perm#??}
    _dmu_sticky=0
    case "$_dmu_mode" in
        ????) _dmu_sticky=${_dmu_mode%???} ;;
    esac
    case "$_dmu_group$_dmu_other" in
        *[2367]*)
            case "$_dmu_sticky" in
                1|3|5|7) return 1 ;;
                *) return 0 ;;
            esac
            ;;
    esac
    return 1
}

# deploy_ancestors_ok DIR -> 0 iff no directory above DIR (up to /) is group-
# or world-writable without the sticky bit, and each has root or the running uid
# as its owner: an owner can rename what lies in the folder, whatever its mode.
# A folder of any other owner is left in _dao_foreign for the message.
deploy_ancestors_ok() {
    _dao_path=$1
    _dao_foreign=""
    _dao_me=$(deploy_running_uid) || return 1
    case "$_dao_path" in
        /*) ;;
        *) _dao_path=$(cd "$_dao_path" 2>/dev/null && pwd -P) || return 1 ;;
    esac
    while :; do
        _dao_path=${_dao_path%/*}
        [ -n "$_dao_path" ] || _dao_path=/
        _dao_stat=$(stat -c '%a %u' "$_dao_path" 2>/dev/null) || return 1
        case "$_dao_stat" in
            [0-7]*' '[0-9]*) ;;
            *) return 1 ;;
        esac
        _dao_uid=${_dao_stat#* }
        if [ "$_dao_uid" != 0 ] && [ "$_dao_uid" != "$_dao_me" ]; then
            _dao_foreign=$_dao_path
            return 1
        fi
        if deploy_mode_unsafe "${_dao_stat% *}"; then
            return 1
        fi
        [ "$_dao_path" = / ] && break
    done
    return 0
}

# deploy_staging_above_ok PARENT GIVEN -> 0 iff PARENT has no ".." part and the
# nearest existing folder at or above it, and every folder above that one, has
# an owner and a mode that deploy_ancestors_ok accepts; else a line on stderr
# and 1. GIVEN is the value of --staging, empty for the default folder: it picks
# the advice. The callers run this before they create the PARENT of a given
# --staging, so nothing is made inside a folder of another user. The default
# PARENT is there before this check: deploy_staging_default makes it.
deploy_staging_above_ok() {
    _dsa_path=$1
    # The walk goes up by name, so ".." would lead it past the real folder.
    case "/$_dsa_path/" in
        */../*)
            deploy_fail "--staging must not have a .. part in its path; give the path without it"
            return 1
            ;;
    esac
    while [ ! -e "$_dsa_path" ]; do
        case "$_dsa_path" in
            */*) _dsa_path=${_dsa_path%/*} ;;
            *) _dsa_path="" ;;
        esac
        [ -n "$_dsa_path" ] || _dsa_path=/
    done
    # The walk starts above its argument, so a name inside the folder is given.
    deploy_ancestors_ok "$_dsa_path/x" && return 0
    if [ -n "$_dao_foreign" ] && [ -z "${2:-}" ]; then
        deploy_fail "the default staging folder lies in or under a folder owned by another user: $_dao_foreign; give --staging with a folder owned by the running user"
    elif [ -n "$_dao_foreign" ]; then
        deploy_fail "--staging lies in or under a folder owned by another user: $_dao_foreign; pick a folder owned by the running user or leave --staging out"
    else
        deploy_fail "STAGING_PARENT is not a writable directory"
    fi
}

# deploy_dir_writable DIR -> 0 iff DIR is a directory owned by the running uid,
# with its owner-write bit set, never group- or world-writable without the
# sticky bit, and with every directory above it passing deploy_ancestors_ok.
deploy_dir_writable() {
    [ -d "${1:-}" ] || return 1
    _ddw_stat=$(stat -c '%a %u' "$1" 2>/dev/null) || return 1
    _ddw_mode=${_ddw_stat% *}
    _ddw_uid=${_ddw_stat#* }
    [ -n "$_ddw_mode" ] && [ -n "$_ddw_uid" ] || return 1
    # The owner must be the running user: a directory another uid made is refused.
    _ddw_me=$(deploy_running_uid) || return 1
    [ "$_ddw_uid" = "$_ddw_me" ] || return 1
    _ddw_perm=${_ddw_mode#"${_ddw_mode%???}"}
    _ddw_owner=${_ddw_perm%??}
    case "$_ddw_owner" in
        2|3|6|7) ;;
        *) return 1 ;;
    esac
    deploy_mode_unsafe "$_ddw_mode" && return 1
    deploy_ancestors_ok "$1" || return 1
    return 0
}

# deploy_staging_strip DIR -> sets _dso_path to DIR without its trailing "/" and
# "/.".
deploy_staging_strip() {
    _dso_path=${1:-}
    while :; do
        case "$_dso_path" in
            */.) _dso_path=${_dso_path%.} ;;
            ?*/) _dso_path=${_dso_path%/} ;;
            *) break ;;
        esac
    done
}

# deploy_staging_parent DIR -> prints the folder that holds DIR. dirname alone
# answers DIR itself for "DIR/.", and the caller would then create the staging
# folder as its own parent. DIR must not start with "-": dirname would read it as
# an option. The scripts refuse a --staging that does not start with "/".
deploy_staging_parent() {
    deploy_staging_strip "${1:-}"
    dirname "$_dso_path"
}

# deploy_staging_ok DIR -> 0 iff DIR may be used as the staging folder: nothing
# at that name, or a real directory owned by the running uid that neither group
# nor world can write (the sticky bit is no excuse here). A link is refused, a
# dangling one too. A failing stat refuses. Sets _dso_path (the stripped name)
# and _dso_absent (1 iff nothing is at that name).
deploy_staging_ok() {
    # `[ -L name/ ]` follows the link, so trailing "/" and "/." come off first.
    deploy_staging_strip "${1:-}"
    _dso_absent=0
    case "$_dso_path" in
        ''|..|*/..) return 1 ;;
    esac
    [ -L "$_dso_path" ] && return 1
    [ -e "$_dso_path" ] || { _dso_absent=1; return 0; }
    [ -d "$_dso_path" ] || return 1
    _dso_stat=$(stat -c '%a %u' "$_dso_path" 2>/dev/null) || return 1
    _dso_mode=${_dso_stat% *}
    _dso_uid=${_dso_stat#* }
    [ -n "$_dso_mode" ] && [ -n "$_dso_uid" ] || return 1
    _dso_me=$(deploy_running_uid) || return 1
    [ "$_dso_uid" = "$_dso_me" ] || return 1
    # stat drops leading zeros, so pad before taking the group and world digits.
    _dso_mode=00$_dso_mode
    case "${_dso_mode#"${_dso_mode%??}"}" in
        *[2367]*) return 1 ;;
    esac
    return 0
}

# deploy_staging_make DIR -> 0 iff DIR passes deploy_staging_ok and is there
# afterwards. An absent DIR is created with mode 0700 whatever the umask. The
# callers check its parent with deploy_dir_writable first, so no other user but
# root can plant a link or a folder at that name before the pull. There is no -p
# and no second look: a name taken since the check makes mkdir fail.
deploy_staging_make() {
    deploy_staging_ok "${1:-}" || return 1
    [ "$_dso_absent" = 1 ] || return 0
    mkdir -m 0700 -- "$_dso_path"
}

# deploy_staging_default -> prints a fresh private staging path. The mktemp -d
# directory is created 0700 under BREAKER_STAGING_BASE (default /var/tmp) and
# is the staging parent; the staging tree itself is its child `stage`, so the
# schema record sits in that private directory, not in a shared parent.
deploy_staging_default() {
    _dsd_base=${BREAKER_STAGING_BASE:-/var/tmp}
    _dsd_dir=$(mktemp -d "$_dsd_base/breaker-deploy.XXXXXXXX") || return 1
    printf '%s/stage\n' "$_dsd_dir"
}

# deploy_env_value NAME -> the last NAME= value in ENV_FILE. Captured by the
# caller, never printed, so no value reaches a log or a message.
deploy_env_value() {
    sed -n "s/^$1=//p" "${ENV_FILE:-}" 2>/dev/null | tail -n 1
}

# deploy_required_names COMPOSE -> the union of the ${NAME:?...} names of the
# compose file and the NAME= lines of the .env.example beside it, one per
# line. A missing compose file contributes nothing; the caller still checks
# that the compose file exists.
deploy_required_names() {
    _drn_compose=${1:-}
    _drn_names=""
    if [ -n "$_drn_compose" ] && [ -f "$_drn_compose" ]; then
        _drn_names=$(deploy_interpolated_names "$_drn_compose")
    fi
    if [ -n "$_drn_compose" ]; then
        _drn_example=$(dirname "$_drn_compose")/.env.example
        if [ -f "$_drn_example" ]; then
            _drn_names=$(printf '%s\n%s\n' "$_drn_names" \
                "$(sed -n 's/^\([A-Za-z_][A-Za-z0-9_]*\)=.*/\1/p' "$_drn_example")" \
                | sort -u)
        fi
    fi
    printf '%s\n' "$_drn_names" | sort -u | grep -v '^$'
}

# deploy_interpolated_names FILE -> the ${NAME:?...} names of one compose file,
# one per line, sorted. Prints nothing for a file with none. A whole-line
# comment names nothing: compose never reads it.
deploy_interpolated_names() {
    awk '
        /^[[:space:]]*#/ { next }
        {
            s = $0
            while (match(s, /\$\{[A-Z][A-Z0-9_]*:\?[^}]*\}/)) {
                tok = substr(s, RSTART, RLENGTH)
                rest = substr(tok, 3)
                q = index(rest, ":?")
                if (q > 0) print substr(rest, 1, q - 1)
                s = substr(s, RSTART + RLENGTH)
            }
        }
    ' "$1" | sort -u
}

# deploy_training_mode -> `on` or `off` on stdout, from ENV_FILE's
# BREAKER_TRAINING. No line, an empty value or `off` is off; `on` is on. Any
# other value prints nothing and returns 1, so a typo never silently decides.
deploy_training_mode() {
    _dtm_value=$(deploy_env_value BREAKER_TRAINING)
    case "$_dtm_value" in
        ''|off) printf 'off\n' ;;
        on) printf 'on\n' ;;
        *) return 1 ;;
    esac
}

# deploy_training_profiles -> the compose profiles the switch selects, one per
# line: training-service (the training service) and training (the
# trainer-runner) when on, nothing when off. The two always go together.
# Compose profiles are the only training switch (one definition, in
# COMPOSE_FILE); there is no second compose file. Returns 1 only for a bad
# BREAKER_TRAINING.
deploy_training_profiles() {
    _dtp_mode=$(deploy_training_mode) || return 1
    if [ "$_dtp_mode" = "on" ]; then
        printf '%s\n' training-service training
    fi
    return 0
}

# deploy_training_build_task -> the Gradle task the training image COPYs (its
# installDist tree), printed only when training is on; nothing otherwise.
deploy_training_build_task() {
    _dtb_mode=$(deploy_training_mode) || return 1
    if [ "$_dtb_mode" = "on" ]; then
        printf '%s\n' ':server:modules:training:installDist'
    fi
    return 0
}

# deploy_training_images CONTEXT -> when training is on, build the training
# and trainer-runner images from CONTEXT (the checkout root, the same context
# the compose build blocks use) with their own recipes under
# server/modules/deploy/images, tagged with BREAKER_IMAGE_TAG. The compose file
# gives these two services no build block, so the scripts build them here,
# before compose starts the profiles. Never pulls: a failed build returns 1
# and the caller stops before anything starts. Off builds nothing.
deploy_training_images() {
    _dti_mode=$(deploy_training_mode) || {
        deploy_fail "BREAKER_TRAINING must be on or off"
        return 1
    }
    [ "$_dti_mode" = "on" ] || return 0
    for _dti_image in training trainer-runner; do
        if ! docker build --no-cache --pull=false \
                -f "$1/server/modules/deploy/images/$_dti_image/Dockerfile" \
                -t "breaker/$_dti_image:${BREAKER_IMAGE_TAG:-}" "$1"; then
            deploy_fail "training image build failed: breaker/$_dti_image (training is left off; nothing is pulled)"
            return 1
        fi
    done
    return 0
}

# The compose project name. deploy_compose passes it to docker and the data
# fact below looks for its volume. It is never read from the caller.
DEPLOY_PROJECT=breaker

# deploy_training_data_fact -> export BREAKER_SYNC_API_TRAINING_DATA for the
# `up` that follows. never: this server has never held a recording. maybe:
# there may be some. The sign is the volume of the training data: docker makes
# it the first time training runs, and keeps it. Every doubt is maybe, and a
# name or a list that can not be read is said on stderr. Always returns 0: a
# deploy does not stop for this.
deploy_training_data_fact() {
    BREAKER_SYNC_API_TRAINING_DATA=maybe
    export BREAKER_SYNC_API_TRAINING_DATA
    # On in the env file, or on in the caller's shell (compose prefers that).
    _dtd_mode=$(deploy_training_mode) || return 0
    [ "$_dtd_mode" = off ] || return 0
    case "${BREAKER_TRAINING:-off}" in
        off) ;;
        *) return 0 ;;
    esac
    _dtd_name=$(awk '/^name:[[:space:]]*/ { sub(/^name:[[:space:]]*/, ""); print; exit }' "${COMPOSE_FILE:-}" 2>/dev/null) || _dtd_name=''
    # The volume keeps the usual name only when its entry has no body.
    if [ -z "$DEPLOY_PROJECT" ] || [ "$_dtd_name" != "$DEPLOY_PROJECT" ] || ! awk '
            /^volumes:[[:space:]]*(#.*)?$/ { inside = 1; next }
            /^[^[:space:]#]/ { inside = 0; own = 0 }
            !inside || /^[[:space:]]*(#.*)?$/ { next }
            own && /^   / { body = 1 }
            { own = 0 }
            /^  breaker_training_data:[[:space:]]*(#.*)?$/ { found = 1; own = 1 }
            END { exit !(found && !body) }
        ' "${COMPOSE_FILE:-}" 2>/dev/null; then
        echo "deploy: the name of the training data volume is not certain; recordings may exist" >&2
        return 0
    fi
    if ! _dtd_list=$(docker volume ls --format '{{.Name}}' 2>/dev/null); then
        echo "deploy: the docker volumes could not be listed; recordings may exist" >&2
        return 0
    fi
    # A whole line, matched by the shell itself: a missing tool can not say never.
    case "
$_dtd_list
" in
        *"
${DEPLOY_PROJECT}_breaker_training_data
"*) return 0 ;;
    esac
    BREAKER_SYNC_API_TRAINING_DATA=never
    return 0
}

# deploy_compose ARGS... -> run docker compose on the stack: the env file, the
# fixed project name, the one compose file and, when training is on, the two
# training profiles. Every compose call of install, update and rollback goes
# through here, so build, up and stop always see the same services. A
# COMPOSE_PROFILES in the caller's environment is dropped, so the switch is the
# only thing that selects profiles. Returns docker's code, or 1 for a bad
# BREAKER_TRAINING.
deploy_compose() {
    _dc_mode=$(deploy_training_mode) || {
        deploy_fail "BREAKER_TRAINING must be on or off"
        return 1
    }
    if [ "$_dc_mode" = "on" ]; then
        (unset COMPOSE_PROFILES; docker compose --env-file "$ENV_FILE" -p "$DEPLOY_PROJECT" -f "$COMPOSE_FILE" --profile training-service --profile training "$@")
    else
        (unset COMPOSE_PROFILES; docker compose --env-file "$ENV_FILE" -p "$DEPLOY_PROJECT" -f "$COMPOSE_FILE" "$@")
    fi
}

# deploy_whisper_key_line KEYHOST -> make ENV_FILE's
# BREAKER_WHISPER_SYNC_API_SERVICE_KEY line match the release in COMPOSE_FILE.
#
# A release whose compose file still interpolates that name (an older tag)
# reads the key from the env file: an empty or missing line is FILLED from
# KEYHOST, and a set value that differs from KEYHOST is refused. A release that
# no longer names it reads the key FILE: a leftover line is REMOVED, so the
# value no longer sits in the env file. Anything else changes nothing. This is
# what lets update and rollback move between the two layouts in either
# direction.
#
# The decision reads COMPOSE_FILE alone, through its ${NAME:?...} names
# (deploy_interpolated_names). The .env.example beside it only documents the
# names and never decides here. A missing or unset COMPOSE_FILE names nothing,
# so a leftover line is removed.
#
# The key is never an argument or an environment value: awk reads it from
# KEYHOST with getline into a 0600 temp file beside ENV_FILE, which is then
# moved over ENV_FILE. An ENV_FILE that is not 0600 is left alone (preflight
# refuses it). One line on stdout when the file changed; never the value. A fill
# from an empty or unreadable key file is refused (exit 1) and writes nothing.
deploy_whisper_key_line() {
    _dwk_host=${1:-}
    _dwk_name=BREAKER_WHISPER_SYNC_API_SERVICE_KEY
    deploy_env_mode_ok "${ENV_FILE:-}" || return 0
    if deploy_interpolated_names "${COMPOSE_FILE:-}" 2>/dev/null | grep -qx "$_dwk_name"; then
        if [ ! -f "$_dwk_host" ]; then
            deploy_fail "BREAKER_SYNC_API_SERVICE_KEY_HOST is missing or not a regular file"
            return 1
        fi
        _dwk_env=$(deploy_env_value "$_dwk_name")
        if [ -n "$_dwk_env" ]; then
            _dwk_disk=$(cat "$_dwk_host") || _dwk_disk=''
            if [ "$_dwk_disk" != "$_dwk_env" ]; then
                deploy_fail "the service key file does not match $_dwk_name"
                return 1
            fi
            return 0
        fi
        _dwk_mode=fill
    else
        grep -q "^$_dwk_name=" "$ENV_FILE" || return 0
        _dwk_mode=drop
    fi
    _dwk_tmp="${ENV_FILE}.tmp.$$"
    if ! (umask 077; WHISPER_KEY_FILE="$_dwk_host" awk -v mode="$_dwk_mode" -v name="$_dwk_name" '
        BEGIN {
            key = ""; keyfile = ENVIRON["WHISPER_KEY_FILE"]
            if (mode == "fill") {
                while ((getline line < keyfile) > 0) { key = line; break }
                close(keyfile)
            }
            prefix = name "="
        }
        index($0, prefix) == 1 {
            if (mode == "fill" && !done) { print prefix key; done = 1 }
            next
        }
        { print }
        END { if (mode == "fill" && key == "") exit 3; if (mode == "fill" && !done) print prefix key }
    ' "$ENV_FILE" > "$_dwk_tmp"); then
        rm -f "$_dwk_tmp"
        if [ "$_dwk_mode" = fill ] && [ -z "$(head -n 1 "$_dwk_host" 2>/dev/null)" ]; then
            deploy_fail "the service key file is empty or unreadable: $_dwk_name cannot be filled"
        else
            deploy_fail "cannot rewrite the env file"
        fi
        return 1
    fi
    if ! chmod 600 "$_dwk_tmp" || ! mv "$_dwk_tmp" "$ENV_FILE"; then
        rm -f "$_dwk_tmp"
        deploy_fail "cannot replace the env file"
        return 1
    fi
    if [ "$_dwk_mode" = "fill" ]; then
        printf '%s\n' "deploy: $_dwk_name filled from the key file (this release reads it from the env file)"
    else
        printf '%s\n' "deploy: $_dwk_name removed from the env file (this release reads the key file)"
    fi
    return 0
}

# deploy_compose_version_ok ANSWER -> 0 iff the compose version named by a
# `docker compose version` ANSWER has a MAJOR component that is NUMERICALLY
# >= 2. The whole answer is read, so both "Docker Compose version v2.38.1" and
# a bare "v5.6.0" work and a leading "v" is optional. An empty answer, a 1.x
# version and any text with no parsable version number are refused (1). The
# caller runs `docker compose version` itself, so a docker that fails stays the
# caller's own hard failure and the two diagnostics ("not available" versus
# "not v2") remain distinct. One rule, shared: install.sh, update.sh and
# rollback.sh call this instead of keeping a copy.
deploy_compose_version_ok() {
    _dcv_answer=${1:-}
    _dcv_num=$(printf '%s\n' "$_dcv_answer" | sed -n \
        -e 's/^.*version[[:space:]][[:space:]]*v\{0,1\}\([0-9][0-9.]*\).*$/\1/p' \
        -e 's/^v\{0,1\}\([0-9][0-9.]*\)[[:space:]]*$/\1/p')
    [ -n "$_dcv_num" ] || return 1
    _dcv_major=${_dcv_num%%.*}
    case "$_dcv_major" in
        ''|*[!0-9]*) return 1 ;;
    esac
    [ "$_dcv_major" -ge 2 ]
}

# deploy_java_ok -> 0 when the Java the host build runs on is 25 or newer. It is
# found as gradlew finds it: JAVA_HOME when that is set, else java on PATH. The
# version is the first number of the quoted version text (1.8 counts as 1).
# Prints nothing.
deploy_java_ok() {
    if [ -n "${JAVA_HOME:-}" ]; then
        _djo_java=$JAVA_HOME/bin/java
    else
        _djo_java=java
    fi
    _djo_text=$("$_djo_java" -version 2>&1 </dev/null) || return 1
    _djo_major=$(printf '%s\n' "$_djo_text" |
        sed -n '/ version "[0-9]/{s/^.* version "\([0-9]*\).*$/\1/p;q;}')
    case "$_djo_major" in
        ''|*[!0-9]*|??????????*) return 1 ;;
    esac
    [ "$_djo_major" -ge 25 ]
}

# deploy_preflight reads the caller's globals ENV_FILE, COMPOSE_FILE and
# STAGING_PARENT. Each check prints one line and returns 1 on failure. The
# bind check runs before the required-NAME loop so an empty BREAKER_BIND_ADDR
# is reported as the verdict word "empty" (and so removing that arm alone is
# observable, which the addendum's mutant requires).
deploy_preflight() {
    _dp_env=${ENV_FILE:-}
    _dp_compose=${COMPOSE_FILE:-}
    _dp_staging=${STAGING_PARENT:-}

    # 1. the env file's mode is exactly 0600; deploy_env_mode_ok also refuses
    #    a missing or non-regular file, so this one guard decides both
    if ! deploy_env_mode_ok "$_dp_env"; then
        deploy_fail "ENV_FILE mode is not 0600"
        return 1
    fi
    # 2. the bind address class: private or loopback only
    _dp_bind=$(deploy_addr_class "$(deploy_env_value BREAKER_BIND_ADDR)") || true
    case "$_dp_bind" in
        private|loopback) ;;
        *)
            deploy_fail "BREAKER_BIND_ADDR is ${_dp_bind:-empty}"
            return 1
            ;;
    esac
    # 3. every required NAME of the compose file and .env.example is present
    #    with a non-empty value, except BREAKER_IMAGE_TAG (the caller sets it
    #    from the release tag)
    _dp_names=$(deploy_required_names "$_dp_compose")
    _dp_bad=""
    while IFS= read -r _dp_name; do
        [ -n "$_dp_name" ] || continue
        [ "$_dp_name" = "BREAKER_IMAGE_TAG" ] && continue
        if [ -z "$(deploy_env_value "$_dp_name")" ]; then
            _dp_bad=$_dp_name
            break
        fi
    done <<EOF
$_dp_names
EOF
    if [ -n "$_dp_bad" ]; then
        deploy_fail "$_dp_bad is missing or empty"
        return 1
    fi
    # 3b. the training switch: on or off, and the only one. Compose would
    #     also read a COMPOSE_PROFILES line from the env file, which would be a
    #     second switch, so such a line is refused. The training names are in
    #     the compose file itself, so step 3 already asked for them.
    deploy_training_mode >/dev/null || {
        deploy_fail "BREAKER_TRAINING must be on or off"
        return 1
    }
    if grep -Eq '^[[:space:]]*(export[[:space:]]+)?COMPOSE_PROFILES[[:space:]]*=' "$ENV_FILE"; then
        deploy_fail "COMPOSE_PROFILES must not be set in the env file (BREAKER_TRAINING is the only training switch)"
        return 1
    fi
    # 4. the required tools: only what the scripts really invoke. The sqlite3
    #    CLI is not one of them (every schema read goes through python3's
    #    sqlite3 module), so the module import is checked instead of a binary
    #    nothing calls. gradlew is checked later, in the checkout, by the build.
    for _dp_tool in git docker curl python3; do
        if ! command -v "$_dp_tool" >/dev/null 2>&1; then
            deploy_fail "required tool missing: $_dp_tool"
            return 1
        fi
    done
    if ! python3 -c 'import sqlite3' >/dev/null 2>&1; then
        deploy_fail "python3 cannot import the sqlite3 module"
        return 1
    fi
    # 5. docker compose must be v2 or newer: the MAJOR is compared
    #    numerically, so v2.38.1 and v5.6.0 pass while docker-compose v1
    #    (1.29.2) is refused. deploy_compose_version_ok owns the rule.
    _dp_cv=$(docker compose version 2>/dev/null) || {
        deploy_fail "docker compose version is not available (compose v2 is required)"
        return 1
    }
    if ! deploy_compose_version_ok "$_dp_cv"; then
        deploy_fail "docker compose version is not v2"
        return 1
    fi
    # 6. buildx is optional: missing buildx is a NOTE, not a failure
    if ! docker buildx version >/dev/null 2>&1; then
        echo "deploy: NOTE docker buildx is not available"
    fi
    # 7. the compose file exists
    if [ ! -f "$_dp_compose" ]; then
        deploy_fail "COMPOSE_FILE is missing or not a regular file"
        return 1
    fi
    # 8. the staging parent is a writable directory
    if ! deploy_dir_writable "$_dp_staging"; then
        deploy_fail "STAGING_PARENT is not a writable directory"
        return 1
    fi
    return 0
}

# deploy_check_health URL [URL...] -> health-check.sh --url U --url U ...
# --timeout "$TIMEOUT", retried until it passes or the wait bound is spent.
#
# A release that is still coming up must not false-fail the deploy, so the
# single-GET helper is called again every HEALTH_STEP seconds (default 2)
# until it returns 0 or the total budget of HEALTH_WAIT seconds (default 60)
# is used up; after the bound the LAST exit code is returned, so a permanently
# failing release still fails closed. HEALTH_STEP=0 spends the budget one try
# per unit and never sleeps, which is how the tests pin the exact try count.
# health-check.sh itself stays one GET per URL: the retry lives here only, so
# every caller (install, update, post-rollback, post-recovery) gets the wait.
deploy_check_health() {
    [ $# -ge 1 ] || {
        deploy_fail "deploy_check_health requires at least one URL"
        return 2
    }
    _dch_timeout=${TIMEOUT:-5}
    _dch_step=${HEALTH_STEP:-2}
    _dch_wait=${HEALTH_WAIT:-60}
    case "$_dch_step" in
        ''|*[!0-9]*) _dch_step=2 ;;
    esac
    case "$_dch_wait" in
        ''|*[!0-9]*) _dch_wait=60 ;;
    esac
    if [ "$_dch_step" -eq 0 ]; then
        _dch_max=$_dch_wait
    else
        _dch_max=$(( _dch_wait / _dch_step ))
    fi
    [ "$_dch_max" -ge 1 ] || _dch_max=1
    _dch_urls=""
    for _dch_u in "$@"; do
        _dch_urls="$_dch_urls --url $_dch_u"
    done
    # The URLs are caller-supplied literals; split them back into words.
    # shellcheck disable=SC2086
    set -- $_dch_urls
    _dch_rc=1
    _dch_try=0
    while [ "$_dch_try" -lt "$_dch_max" ]; do
        _dch_rc=0
        "$DEPLOY_SCRIPTS_DIR/health-check.sh" "$@" --timeout "$_dch_timeout" || _dch_rc=$?
        [ "$_dch_rc" -eq 0 ] && return 0
        _dch_try=$((_dch_try + 1))
        [ "$_dch_try" -lt "$_dch_max" ] || break
        sleep "$_dch_step"
    done
    return "$_dch_rc"
}

# deploy_record_schema OUTFILE DB [DB...] -> python3 backup-data.py
# --record-schema OUTFILE --db DB [--db DB...]; returns its exit code.
deploy_record_schema() {
    [ $# -ge 2 ] || {
        deploy_fail "deploy_record_schema requires OUTFILE and at least one DB"
        return 2
    }
    _drs_out=$1
    shift
    # The --db argv is positional parameters built from individually QUOTED
    # values, never a concatenated string word-split at the call site: a host
    # path containing a space must survive as ONE argument. POSIX sh has no
    # arrays, so each path is consumed from the FRONT of $@ while its flag
    # pair is appended at the BACK; the loop bound is the original count.
    _drs_n=$#
    _drs_i=0
    while [ "$_drs_i" -lt "$_drs_n" ]; do
        _drs_db=$1
        shift
        set -- "$@" --db "$_drs_db"
        _drs_i=$((_drs_i + 1))
    done
    python3 "$DEPLOY_SCRIPTS_DIR/backup-data.py" --record-schema "$_drs_out" "$@"
}

# deploy_has_data DB [DB...] -> python3 backup-data.py --has-data --db DB ...
# Returns its exit code: 0 at least one database exists as a regular file,
# 3 none does, 2 a refusal.
deploy_has_data() {
    [ $# -ge 1 ] || {
        deploy_fail "deploy_has_data requires at least one DB"
        return 2
    }
    # The --db argv is positional parameters built from individually QUOTED
    # values, never a concatenated string word-split at the call site: a host
    # path containing a space must survive as ONE argument. POSIX sh has no
    # arrays, so each path is consumed from the FRONT of $@ while its flag
    # pair is appended at the BACK; the loop bound is the original count.
    _dhd_n=$#
    _dhd_i=0
    while [ "$_dhd_i" -lt "$_dhd_n" ]; do
        _dhd_db=$1
        shift
        set -- "$@" --db "$_dhd_db"
        _dhd_i=$((_dhd_i + 1))
    done
    python3 "$DEPLOY_SCRIPTS_DIR/backup-data.py" --has-data "$@"
}

# deploy_db_paths -> one HOST database path per line (sync-api, whisper-server).
#
# The volume keys come from COMPOSE_FILE's top-level `volumes:` section; docker
# prefixes them with the compose project name (`name:`), so the real volume is
# PROJECT_KEY. Each service's own `volumes:` block says where that key is
# mounted and its `environment:` gives BREAKER_SYNC_API_DB / BREAKER_WHISPER_DB
# (ENV_FILE wins when it sets the name). The host path is the volume's
# Mountpoint from `docker volume inspect -f '{{.Mountpoint}}'` plus the part of
# the container path below the mount - never a hard-coded path. Existence is
# decided ONCE, up front, by `docker volume ls --format '{{.Name}}'` matched as
# a WHOLE LINE: this runs BEFORE `up` creates the volumes, so asking
# `inspect` first would make a first install fail forever. A volume NOT listed
# is ABSENT and prints an EMPTY line for its database; `inspect` is only called
# for a LISTED volume, and a listed volume whose inspect fails or answers no
# mountpoint stays a HARD failure naming that volume. A failing `ls` itself
# (daemon down, permission) is a HARD failure naming the cause - never "no
# such volume". Prints nothing else and never an environment VALUE.
deploy_db_paths() {
    _ddp_compose=${COMPOSE_FILE:-}
    if [ -z "$_ddp_compose" ] || [ ! -f "$_ddp_compose" ]; then
        deploy_fail "COMPOSE_FILE is missing or not a regular file"
        return 1
    fi
    _ddp_project=$(awk '/^name:[[:space:]]*/ { sub(/^name:[[:space:]]*/, ""); print; exit }' "$_ddp_compose")
    if [ -z "$_ddp_project" ]; then
        deploy_fail "COMPOSE_FILE declares no top-level name:"
        return 1
    fi
    _ddp_records=$(awk '
        function trim(s) { gsub(/^[[:space:]]+|[[:space:]]+$/, "", s); return s }
        BEGIN { sec = ""; attr = "" }
        /^#/ { next }
        /^[[:space:]]*$/ { next }
        /^services:[[:space:]]*$/ { sec = "services"; attr = ""; next }
        /^volumes:[[:space:]]*$/ { sec = "volumes"; next }
        /^[A-Za-z_][A-Za-z0-9_]*:[[:space:]]*$/ { sec = "other"; attr = ""; next }
        sec == "services" && /^  [A-Za-z0-9_.-]+:[[:space:]]*$/ {
            svc = $1; sub(/:$/, "", svc); attr = ""; next
        }
        sec == "services" && /^    [A-Za-z0-9_-]+:[[:space:]]*$/ {
            attr = $1; sub(/:$/, "", attr); next
        }
        sec == "services" && attr == "environment" && /^      [A-Za-z_][A-Za-z0-9_]*:/ {
            nm = $1; sub(/:$/, "", nm)
            val = substr($0, index($0, ":") + 1); val = trim(val)
            if (val ~ /^".*"$/) val = substr(val, 2, length(val) - 2)
            print "env\t" svc "\t" nm "\t" val
            next
        }
        sec == "services" && attr == "volumes" && /^      -[[:space:]]+/ {
            rest = $0; sub(/^      -[[:space:]]+/, "", rest)
            line = rest; sub(/[[:space:]].*$/, "", line)
            n = split(line, pp, ":")
            if (n >= 2) print "vmount\t" svc "\t" pp[1] "\t" pp[2]
            next
        }
        sec == "volumes" && /^  [A-Za-z0-9_.-]+:[[:space:]]*$/ {
            key = $1; sub(/:$/, "", key); print "topvol\t" key; next
        }
    ' "$_ddp_compose")
    # The daemon's volume list, cached once for both databases. `inspect`
    # cannot answer "absent", it only fails, and on a first install the
    # volumes genuinely do not exist yet - so it must not be asked first.
    _ddp_list=''
    if ! _ddp_list=$(docker volume ls --format '{{.Name}}'); then
        deploy_fail "cannot list docker volumes: docker volume ls failed"
        return 1
    fi
    _ddp_out=''
    for _ddp_spec in 'sync-api|BREAKER_SYNC_API_DB' 'whisper-server|BREAKER_WHISPER_DB'; do
        _ddp_svc=${_ddp_spec%%|*}
        _ddp_var=${_ddp_spec##*|}
        _ddp_db=$(deploy_env_value "$_ddp_var")
        if [ -z "$_ddp_db" ]; then
            _ddp_db=$(printf '%s\n' "$_ddp_records" | awk -F '\t' \
                -v s="$_ddp_svc" -v n="$_ddp_var" \
                '$1 == "env" && $2 == s && $3 == n { print $4; exit }')
        fi
        if [ -z "$_ddp_db" ]; then
            deploy_fail "$_ddp_var is set neither in ENV_FILE nor in the $_ddp_svc environment"
            return 1
        fi
        _ddp_key=''
        _ddp_at=''
        while IFS=$(printf '\t') read -r _ddp_kind _ddp_rsvc _ddp_rkey _ddp_rcont; do
            [ "$_ddp_kind" = "vmount" ] || continue
            [ "$_ddp_rsvc" = "$_ddp_svc" ] || continue
            case "$_ddp_db" in
                "$_ddp_rcont"|"$_ddp_rcont"/*) _ddp_key=$_ddp_rkey; _ddp_at=$_ddp_rcont; break ;;
            esac
        done <<EOF
$_ddp_records
EOF
        if [ -z "$_ddp_key" ]; then
            deploy_fail "no named volume mounts the $_ddp_svc database $_ddp_db"
            return 1
        fi
        _ddp_known=0
        while IFS=$(printf '\t') read -r _ddp_tkind _ddp_tkey; do
            [ "$_ddp_tkind" = "topvol" ] || continue
            [ "$_ddp_tkey" = "$_ddp_key" ] && _ddp_known=1
        done <<EOF
$_ddp_records
EOF
        if [ "$_ddp_known" -ne 1 ]; then
            deploy_fail "no top-level volume named $_ddp_key"
            return 1
        fi
        _ddp_real="${_ddp_project}_${_ddp_key}"
        _ddp_listed=0
        while IFS= read -r _ddp_vol; do
            [ "$_ddp_vol" = "$_ddp_real" ] && _ddp_listed=1
        done <<EOF
$_ddp_list
EOF
        if [ "$_ddp_listed" -ne 1 ]; then
            # ABSENT, not unresolvable: `up` has not created it yet (first
            # install) or it was removed. The caller reads an empty path and
            # treats it as "nothing to back up".
            _ddp_out="${_ddp_out}
"
            continue
        fi
        _ddp_host=$(docker volume inspect -f '{{.Mountpoint}}' "$_ddp_real") || {
            deploy_fail "cannot resolve volume $_ddp_real"
            return 1
        }
        [ -n "$_ddp_host" ] || {
            deploy_fail "volume $_ddp_real has no mountpoint"
            return 1
        }
        case "$_ddp_db" in
            "$_ddp_at"/*) _ddp_suffix=${_ddp_db#"$_ddp_at"/} ;;
            *) _ddp_suffix=${_ddp_db##*/} ;;
        esac
        _ddp_out="${_ddp_out}${_ddp_host}/${_ddp_suffix}
"
    done
    printf '%s' "$_ddp_out"
}

# deploy_running_image_tag -> the image tag of EVERY running breaker service.
#
# The compose project's RUNNING services are listed with `docker compose ps`
# (one `SERVICE IMAGE` line per running container; a service that is not
# running is absent, so "nothing running" is an empty list), and each image
# reference is reduced to its tag. The answer is:
#   - the one tag, when every running service agrees (exit 0);
#   - `mixed: sync-api=1.2.0, web-fe=1.1.0` (services sorted by name) when
#     they DIFFER - the running tag is then UNKNOWN for a recovery decision
#     (exit 1);
#   - `unknown` when nothing is running, when the project name cannot be read
#     from COMPOSE_FILE, when `ps` fails, or when ANY service's image carries
#     no readable tag (exit 1).
# model-mirror is left out: it holds no data that the version check protects,
# and a rollback to a release without it leaves its container running with the
# newer tag. Counted in, it would make the answer `mixed`, and an update that
# fails its health check would not go back to the release that ran.
# One container is never guessed from: the whole running set is read. The
# caller separates "a tag" from "unknown" by the EXIT CODE, never by parsing
# the answer. Prints nothing else; the tag is a release tag, not a secret.
deploy_running_image_tag() {
    _drit_compose=${COMPOSE_FILE:-}
    if [ -z "$_drit_compose" ] || [ ! -f "$_drit_compose" ]; then
        printf 'unknown\n'
        return 1
    fi
    _drit_project=$(awk '/^name:[[:space:]]*/ { sub(/^name:[[:space:]]*/, ""); print; exit }' "$_drit_compose")
    if [ -z "$_drit_project" ]; then
        printf 'unknown\n'
        return 1
    fi
    # The same env file, compose file and training profiles as deploy_compose,
    # so the read sees every service the switch selects.
    _drit_mode=$(deploy_training_mode) || {
        printf 'unknown\n'
        return 1
    }
    set -- --env-file "$ENV_FILE" -p "$_drit_project" -f "$_drit_compose"
    if [ "$_drit_mode" = "on" ]; then
        set -- "$@" --profile training-service --profile training
    fi
    _drit_ps=$(unset COMPOSE_PROFILES; docker compose "$@" ps --format '{{.Service}} {{.Image}}' 2>/dev/null) || {
        printf 'unknown\n'
        return 1
    }
    _drit_pairs=''
    while IFS= read -r _drit_line; do
        [ -n "$_drit_line" ] || continue
        _drit_svc=${_drit_line%% *}
        [ "$_drit_svc" != model-mirror ] || continue
        _drit_img=${_drit_line#* }
        # The tag is what follows the LAST colon, and only when that colon is
        # after the last slash (a registry port is not a tag). A digest-pinned
        # reference (@sha256:...) carries no tag at all.
        _drit_base=${_drit_img##*/}
        _drit_tag=''
        case "$_drit_img" in
            *@*) : ;;
            *)
                case "$_drit_base" in
                    *:*) _drit_tag=${_drit_base##*:} ;;
                esac
                ;;
        esac
        # A service whose tag cannot be read makes the WHOLE answer unknown:
        # the services that did answer are never used to guess.
        [ -n "$_drit_tag" ] || {
            printf 'unknown\n'
            return 1
        }
        _drit_pairs="$_drit_pairs$_drit_svc=$_drit_tag
"
    done <<EOF
$_drit_ps
EOF
    [ -n "$_drit_pairs" ] || {
        printf 'unknown\n'
        return 1
    }
    _drit_sorted=$(printf '%s\n' "$_drit_pairs" | sort -u | grep -v '^$')
    _drit_tags=$(printf '%s\n' "$_drit_sorted" | sed -n 's/^[^=]*=//p')
    _drit_first=$(printf '%s\n' "$_drit_tags" | sed -n '1p')
    _drit_all=1
    while IFS= read -r _drit_t; do
        [ -n "$_drit_t" ] || continue
        [ "$_drit_t" = "$_drit_first" ] || _drit_all=0
    done <<EOF
$_drit_tags
EOF
    if [ "$_drit_all" -eq 1 ]; then
        printf '%s\n' "$_drit_first"
        return 0
    fi
    _drit_detail=$(printf '%s\n' "$_drit_sorted" | awk '{ if (NR > 1) printf ", "; printf "%s", $0 } END { printf "\n" }')
    printf 'mixed: %s\n' "$_drit_detail"
    return 1
}

# The web-release trust anchor. The state file lives OUTSIDE the git checkout
# (/etc/breaker), so a pull cannot change it, and it is not writable by the web
# stack, which runs as an unprivileged account inside the container. It records
# what was actually installed: the manifest version and the sha256 of the key
# file that verified that release. An update refuses when the incoming key file
# differs from the recorded one, and refuses a manifest older than the recorded
# version.
deploy_web_state_read() {
    _dwsr_path=$1
    [ ! -L "$_dwsr_path" ] || return 1
    if [ ! -e "$_dwsr_path" ]; then
        return 0
    fi
    if [ ! -f "$_dwsr_path" ] || [ ! -r "$_dwsr_path" ]; then
        return 1
    fi
    _dwsr_ver=$(sed -n '1p' "$_dwsr_path" 2>/dev/null) || return 1
    _dwsr_sha=$(sed -n '2p' "$_dwsr_path" 2>/dev/null) || return 1
    case "$_dwsr_ver" in
        *[!0-9.]*|"") return 1 ;;
    esac
    case "$_dwsr_sha" in
        *[!0-9a-f]*|"") return 1 ;;
    esac
    [ "${#_dwsr_sha}" -eq 64 ] || return 1
    printf '%s\n%s\n' "$_dwsr_ver" "$_dwsr_sha"
    return 0
}

deploy_web_state_write() {
    _dwsw_path=$1
    _dwsw_ver=$2
    _dwsw_sha=$3
    _dwsw_tmp="$_dwsw_path.write.$$"
    (umask 077; printf '%s\n%s\n' "$_dwsw_ver" "$_dwsw_sha" > "$_dwsw_tmp") || return 1
    chmod 600 "$_dwsw_tmp" 2>/dev/null || true
    mv "$_dwsw_tmp" "$_dwsw_path" || return 1
    return 0
}

# Run verify-web-manifest.sh with the anchor flags that apply. Arguments 5-8 are
# the installed version, the installed key sha, and the two escape hatches; an
# EMPTY one simply omits its flag. set -- inside a function sets the FUNCTION's
# positional parameters, not the caller's, so a path carrying a space survives
# as one argument.
deploy_verify_web() {
    _dvw_image=$1
    _dvw_manifest=$2
    _dvw_signature=$3
    _dvw_keys=$4
    _dvw_ver=$5
    _dvw_sha=$6
    _dvw_unsigned=$7
    _dvw_keychange=$8
    set -- --image "$_dvw_image" --manifest "$_dvw_manifest" \
           --signature "$_dvw_signature" --keys "$_dvw_keys"
    [ -n "$_dvw_ver" ] && set -- "$@" --installed-version "$_dvw_ver"
    [ -n "$_dvw_sha" ] && set -- "$@" --installed-key-sha "$_dvw_sha"
    [ "$_dvw_unsigned" = 1 ] && set -- "$@" --allow-unsigned-web
    [ "$_dvw_keychange" = 1 ] && set -- "$@" --allow-web-key-change
    "$SCRIPT_DIR/verify-web-manifest.sh" "$@"
}

# deploy_public_url_base URL -> prints URL without one trailing slash; exit 1
# unless URL is http or https, a host and an optional port, and nothing else:
# no path, user part, query or fragment, and a port from 1 to 65535.
deploy_public_url_base() {
    _dpub_base=${1:-}
    _dpub_base=${_dpub_base%/}
    if ! python3 -I -c 'import re, sys; m = re.fullmatch(r"https?://(\[[0-9A-Fa-f:.]+\]|[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)*)(:([0-9]{1,5}))?", sys.argv[1]); sys.exit(0 if m and (m.group(4) is None or 0 < int(m.group(4)) <= 65535) else 1)' "$_dpub_base" 2>/dev/null; then
        return 1
    fi
    printf '%s\n' "$_dpub_base"
}

# A web key list that holds no key, in this release and in the installed state,
# leaves nothing to check a website signature against. install.sh, update.sh and
# rollback.sh then go on without one and log DEPLOY_WEB_KEYLESS_LINE. A key on
# either side keeps the whole check, and so does an emptied list: that is a key
# change. A list of blank lines holds no key and is recorded as an empty one.
DEPLOY_WEB_KEYLESS_LINE='this release and the installed one name no key for the website, so the website files are used without a signature check'

# deploy_web_list_blank KEYS -> 0 iff KEYS is a readable regular file of blanks.
deploy_web_list_blank() {
    [ -f "$1" ] && [ -r "$1" ] && [ ! -L "$1" ] &&
        [ "$(LC_ALL=C tr -d ' \t\r\n' < "$1" | wc -c)" -eq 0 ]
}

# deploy_web_keys_sha KEYS -> print the sha256 the state file records for KEYS:
# that of an empty list for a list without a key, else that of the file.
deploy_web_keys_sha() {
    if deploy_web_list_blank "$1"; then
        printf '' | sha256sum | cut -d' ' -f1
    else
        sha256sum "$1" | cut -d' ' -f1
    fi
}

# deploy_web_keyless KEYS SHA HAVE_STATE -> 0 iff KEYS holds no key and none is
# installed: HAVE_STATE is 0 (a first install), or SHA, the recorded one, is that
# of an empty list or of the same bytes as KEYS.
deploy_web_keyless() {
    deploy_web_list_blank "$1" || return 1
    [ "$3" != 0 ] || return 0
    [ "$2" = "$(deploy_web_keys_sha "$1")" ] || [ "$2" = "$(sha256sum "$1" | cut -d' ' -f1)" ]
}

# deploy_web_no_manifest MANIFEST SIGNATURE -> 0 iff neither of the two is there.
# With one of them there the verifier runs and has its say.
deploy_web_no_manifest() {
    [ ! -e "$1" ] && [ ! -L "$1" ] && [ ! -e "$2" ] && [ ! -L "$2" ]
}

# deploy_web_version_ok MANIFEST -> 0 iff line 1, which becomes the version on
# record, is four numeric parts: the state file takes nothing else.
deploy_web_version_ok() {
    case "$(sed -n '1p' "$1")" in
        *[!0-9.]*|.*|*.|*..*|*.*.*.*.*) return 1 ;;
        *.*.*.*) return 0 ;;
        *) return 1 ;;
    esac
}

# deploy_public_url_keep URL -> make BREAKER_PUBLIC_URL=URL the one line of that
# name in ENV_FILE, so that later runs use it too. URL comes from
# deploy_public_url_base. Every other line stays as it is, the mode is 0600, and
# the file is replaced by one rename. The same value again writes nothing. After
# a failure ENV_FILE keeps its content and the temp file beside it is left empty.
deploy_public_url_keep() {
    [ "$(deploy_env_value BREAKER_PUBLIC_URL)" != "$1" ] || return 0
    _dpk_tmp="${ENV_FILE}.tmp.$$"
    if ! (umask 077; awk -v line="BREAKER_PUBLIC_URL=$1" '
            /^BREAKER_PUBLIC_URL=/ { if (!done) print line; done = 1; next }
            { print }
            END { if (!done) print line }
        ' "$ENV_FILE" > "$_dpk_tmp" && chmod 600 "$_dpk_tmp" && mv "$_dpk_tmp" "$ENV_FILE"); then
        (umask 077; : > "$_dpk_tmp") 2>/dev/null || true
        deploy_fail "BREAKER_PUBLIC_URL cannot be kept in the env file"
        return 1
    fi
    printf 'deploy: BREAKER_PUBLIC_URL is set in the env file\n'
}

# deploy_phone_base BIND PORT -> print the address the phones and the browser
# use, without a trailing slash: ENV_FILE's BREAKER_PUBLIC_URL when it is set,
# else http://BIND:PORT. Returns 1 when that line is not a bare origin
# (deploy_public_url_base), or when BIND and PORT make no address.
deploy_phone_base() {
    _dpb_public=$(deploy_env_value BREAKER_PUBLIC_URL)
    if [ -n "$_dpb_public" ]; then
        deploy_public_url_base "$_dpb_public" && return 0
        deploy_fail "BREAKER_PUBLIC_URL must be an http or https URL with a host and an optional port, and no path, user part, query or fragment"
        return 1
    fi
    _dpb_host=$(deploy_url_host "$1")
    case "$2" in
        ''|*[!0-9]*) _dpb_host='' ;;
    esac
    if [ -z "$_dpb_host" ]; then
        deploy_fail "the bind address and the proxy port could not be used in the app address"
        return 1
    fi
    printf 'http://%s:%s\n' "$_dpb_host" "$2"
}

# deploy_stamp_address -> print the address that goes into the app as
# assets/server_address.txt: deploy_phone_base of the bind address and the proxy port in
# ENV_FILE. Prints nothing for a wildcard or loopback bind address without a
# BREAKER_PUBLIC_URL, because a phone cannot reach it, and for an ENV_FILE that gives no
# address. Always returns 0. fetch-release-apk.sh puts the answer into the app and
# deploy_publish_own compares the served app with it, so it reads ENV_FILE and nothing else:
# two sources would publish the same version again on every run.
deploy_stamp_address() {
    _dst_bind=$(deploy_env_value BREAKER_BIND_ADDR)
    if [ -z "$(deploy_env_value BREAKER_PUBLIC_URL)" ]; then
        case "$(deploy_addr_class "$_dst_bind")" in
            wildcard|loopback|empty) return 0 ;;
        esac
    fi
    deploy_phone_base "$_dst_bind" "$(deploy_env_value BREAKER_PROXY_PORT)" 2>/dev/null || return 0
}

# deploy_publish_release APK SIG_FILE VERSION_NAME VERSION_CODE BIND PORT [PUBLIC_URL] ->
# publish one app release where the stack serves it, after the swap is healthy.
#
# The APK and its release-time signature are the operator's; this helper never
# reads, copies or prints a key. It stages the APK under the name serve-release
# requires (breaker-A.B.C.D.apk), writes the manifest with write-manifest.sh in
# signature-file mode, and serves the release with serve-release.sh into the
# release volume. The apk_url is composed from BIND and PORT through the proxy,
# or from PUBLIC_URL (see deploy_public_url_base) when it is given. Every
# failure returns non-zero and names the part that failed; nothing is half
# served and the temp directory is always removed.
deploy_publish_release() {
    _dpr_apk=${1:-}
    _dpr_sig=${2:-}
    _dpr_vname=${3:-}
    _dpr_vcode=${4:-}
    _dpr_bind=${5:-}
    _dpr_port=${6:-}
    _dpr_public=${7:-}
    _dpr_tmp=''
    _dpr_rc=0

    if [ -z "$_dpr_apk" ] || [ -z "$_dpr_sig" ] || [ -z "$_dpr_vname" ] \
        || [ -z "$_dpr_vcode" ] || [ -z "$_dpr_bind" ] || [ -z "$_dpr_port" ]; then
        deploy_fail "publish needs the apk, the signature file, the version name, the version code, the bind address and the proxy port"
        return 1
    fi
    if [ -n "$_dpr_public" ]; then
        if ! _dpr_public_base=$(deploy_public_url_base "$_dpr_public"); then
            deploy_fail "--public-url must be an http or https URL with a host and an optional port, and no path, user part, query or fragment"
            return 1
        fi
    fi
    if [ ! -f "$_dpr_apk" ] || [ -L "$_dpr_apk" ]; then
        deploy_fail "the apk is missing or not a regular file"
        return 1
    fi
    if [ ! -f "$_dpr_sig" ] || [ -L "$_dpr_sig" ]; then
        deploy_fail "the apk signature file is missing or not a regular file"
        return 1
    fi

    # Validate the release identity and the published address before anything
    # is staged, so a bad value fails before the APK is copied.
    if ! python3 -I -c 'import re, sys; sys.exit(0 if re.fullmatch(r"[0-9]{1,9}(\.[0-9]{1,9}){3}", sys.argv[1]) else 1)' "$_dpr_vname" 2>/dev/null; then
        deploy_fail "the version name must be four dot-separated numeric parts"
        return 1
    fi
    if ! python3 -I -c 'import re, sys; sys.exit(0 if re.fullmatch(r"[1-9][0-9]{0,17}", sys.argv[1]) else 1)' "$_dpr_vcode" 2>/dev/null; then
        deploy_fail "the version code must be a number of 1 to 18 digits"
        return 1
    fi
    case "$_dpr_port" in
        ''|*[!0-9]*)
            deploy_fail "the proxy port must be a number"
            return 1
            ;;
    esac
    _dpr_host=$(deploy_url_host "$_dpr_bind")
    if [ -z "$_dpr_host" ]; then
        deploy_fail "the bind address could not be used as a host"
        return 1
    fi

    _dpr_tmp=$(mktemp -d "${TMPDIR:-/tmp}/breaker-publish.XXXXXX") || {
        deploy_fail "the publish temp directory could not be created"
        return 1
    }

    _dpr_staged="$_dpr_tmp/breaker-${_dpr_vname}.apk"
    if ! cp -- "$_dpr_apk" "$_dpr_staged"; then
        deploy_fail "the apk could not be staged"
        _dpr_rc=1
    fi
    if [ "$_dpr_rc" -eq 0 ]; then
        if ! printf 'breaker app release\n' > "$_dpr_tmp/notes.txt"; then
            deploy_fail "the notes file could not be written"
            _dpr_rc=1
        fi
    fi
    if [ "$_dpr_rc" -eq 0 ]; then
        if [ -n "$_dpr_public" ]; then
            _dpr_url="$_dpr_public_base/releases/${_dpr_vname}-${_dpr_vcode}/breaker.apk"
        else
            _dpr_url="http://$_dpr_host:$_dpr_port/releases/${_dpr_vname}-${_dpr_vcode}/breaker.apk"
        fi
        if ! sh "$DEPLOY_SCRIPTS_DIR/write-manifest.sh" \
                --apk "$_dpr_staged" \
                --version-name "$_dpr_vname" \
                --version-code "$_dpr_vcode" \
                --apk-url "$_dpr_url" \
                --notes-file "$_dpr_tmp/notes.txt" \
                --signature-file "$_dpr_sig" \
                --out "$_dpr_tmp/latest.json" >/dev/null; then
            deploy_fail "the update manifest could not be written"
            _dpr_rc=1
        fi
    fi
    if [ "$_dpr_rc" -eq 0 ]; then
        if ! deploy_serve_release --apk "$_dpr_staged" --manifest "$_dpr_tmp/latest.json"; then
            deploy_fail "the release could not be served"
            _dpr_rc=1
        fi
    fi

    if [ -n "$_dpr_tmp" ]; then
        rm -rf -- "$_dpr_tmp" 2>/dev/null || true
    fi
    return "$_dpr_rc"
}

# deploy_serve_release ARG... -> run serve-release.sh with ARG... to its end: no Ctrl-C and no
# lost session stops it. On a signal it removes the folder it made, and in the moment right
# after its last rename `current` names that folder already.
deploy_serve_release() {
    (
        trap '' HUP INT TERM
        sh "$DEPLOY_SCRIPTS_DIR/serve-release.sh" "$@" >/dev/null
    )
}

# deploy_app_release_base REMOTE -> print the address the app releases are
# under, without a trailing slash: ENV_FILE's BREAKER_APP_RELEASE_BASE when it
# is set, else the release downloads of the GitHub repository REMOTE names.
# Prints nothing and returns 0 when there is neither. Returns 1 when the env
# file line is not an http or https address with a host, or has a user part, a
# query or a fragment. A user part of REMOTE never reaches the output. Both
# values can hold a password, so they go to python3 on stdin, the env file line
# first: every local user can read an argument list.
deploy_app_release_base() {
    _dab_set=$(deploy_env_value BREAKER_APP_RELEASE_BASE)
    printf '%s\n%s' "$_dab_set" "${1:-}" | python3 -I -c 'import re, sys
base, _, remote = sys.stdin.read().partition("\n")
if base:
    base = base.rstrip("/")
    if not re.fullmatch(r"https?://(\[[0-9A-Fa-f:.]+\]|[A-Za-z0-9.-]+)(:[0-9]{1,5})?(/[A-Za-z0-9._~%/-]*)?", base):
        sys.exit(1)
    print(base)
    sys.exit(0)
part = r"([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)(?:\.git)?/?"
found = re.fullmatch(r"(?:https://(?:[^@/\s]+@)?github\.com/|(?:ssh://)?git@github\.com[:/])" + part, remote)
if found:
    print("https://github.com/%s/%s/releases/download" % found.groups())' 2>/dev/null
}

# deploy_app_version CHECKOUT -> print `NAME CODE`, the two version literals of
# the app in CHECKOUT, read by the rules of build-apk.sh: each is assigned
# exactly once, the name is four numeric parts and the code a whole number of 1
# or more. Prints nothing and returns 1 for anything else.
deploy_app_version() {
    python3 -I -c 'import re, sys
try:
    with open(sys.argv[1], encoding="utf-8") as handle:
        text = handle.read()
except (OSError, ValueError):
    sys.exit(1)
names = re.findall(r"(?m)^[ \t]*versionName[ \t]*=(.*)$", text)
codes = re.findall(r"(?m)^[ \t]*versionCode[ \t]*=(.*)$", text)
if len(names) != 1 or len(codes) != 1:
    sys.exit(1)
name = re.fullmatch(r"\"([0-9]{1,9}(?:\.[0-9]{1,9}){3})\"", names[0].strip())
code = re.fullmatch(r"[1-9][0-9]{0,17}", codes[0].strip())
if not name or not code:
    sys.exit(1)
print(name.group(1), code.group(0))' "$1/android/app/build.gradle.kts" 2>/dev/null
}

# deploy_served_own MANIFEST KEYS -> 0 when the served MANIFEST is signed with
# KEYS/manifest.key. Ed25519 gives the same signature each time, so the version and
# the sha256 of MANIFEST are signed once more and the two signatures compared.
deploy_served_own() {
    [ -f "$2/manifest.key" ] || return 1
    _dso_said=$(python3 -I -c 'import json, re, sys
with open(sys.argv[1], encoding="utf-8") as handle:
    doc = json.load(handle)
for name, form in (("version", r"[0-9.]{7,39}"), ("sha256", r"[0-9a-f]{64}"), ("signature", r"[A-Za-z0-9+/]{86}==")):
    if not re.fullmatch(form, doc[name]):
        sys.exit(1)
    print(doc[name])' "$1" 2>/dev/null) || return 1
    _dso_made=$(sh "$DEPLOY_SCRIPTS_DIR/sign-manifest.sh" --key-file "$2/manifest.key" \
        --version "$(printf '%s\n' "$_dso_said" | sed -n 1p)" \
        --sha256 "$(printf '%s\n' "$_dso_said" | sed -n 2p)" 2>/dev/null) || return 1
    [ "$_dso_made" = "$(printf '%s\n' "$_dso_said" | sed -n 3p)" ]
}

# deploy_apk_signer IMAGE APK -> print the SHA-256 of each certificate that signed
# APK, sorted, as apksigner in IMAGE reads them. Returns 1 when there is none.
deploy_apk_signer() {
    _das_dir=$(cd -P -- "$(dirname "$2")" && pwd -P) || return 1
    _das_said=$(docker run --rm --pull never --network none \
        --memory 512m --memory-swap 512m --pids-limit 256 --user "$(id -u):$(id -g)" \
        -v "$_das_dir:/work:ro" "$1" /usr/bin/apksigner verify --print-certs \
        "/work/$(basename "$2")" 2>/dev/null </dev/null) || return 1
    printf '%s\n' "$_das_said" | sed -n 's/^.*certificate SHA-256 digest: \([0-9a-f]\{64\}\)$/\1/p' |
        sort -u | grep .
}

# deploy_not_published SERVED PHONE KEYS WHY -> the end of a run that publishes no
# app and has no failure: one line with WHY on stderr. SERVED is the manifest that is
# served, or empty: the line then says that this app stays, and a changed
# address of the phones is written into it. One more line when the app itself holds
# another server address than it should. NEW_APP_KEYS=1 gets one more line, because
# no keys are made. Always returns 0.
deploy_not_published() {
    if [ -n "$1" ]; then
        printf 'deploy: no new app is published: %s; the app that is served stays\n' "$4" >&2
        deploy_served_address "$1" "$2" "$3" || true
        if deploy_served_stale "$1" "$3"; then
            printf 'deploy: the app that is served still holds no server address, or an old one; a phone that installs it now does not start with the right one\n' >&2
        fi
    else
        printf 'deploy: no app is published: %s\n' "$4" >&2
    fi
    deploy_no_new_keys
}

# deploy_no_new_keys -> with NEW_APP_KEYS=1, the line that no keys are made.
deploy_no_new_keys() {
    if [ "${NEW_APP_KEYS:-0}" = 1 ]; then
        printf 'deploy: --new-app-keys changed nothing: the release keys are changed together with a newer app version; do not ask anybody to install the app again before that\n' >&2
    fi
}

# deploy_served_address MANIFEST BASE KEYS -> make the served MANIFEST name an app
# address under BASE, and say so in one line. Only apk_url changes: the signature
# covers the version name and the sha256 (write-manifest.sh). The file is replaced
# by one rename. The same address writes and says nothing. An app that is not signed
# with the keys in KEYS comes from elsewhere, so its address stays, with one line.
deploy_served_address() {
    _dsa_rc=0
    _dsa_own=0
    ! deploy_served_own "$1" "$3" || _dsa_own=1
    python3 -I -c 'import json, os, sys, tempfile
path, base, write = sys.argv[1:]
with open(path, encoding="utf-8") as handle:
    doc = json.load(handle)
head, mark, tail = doc["apk_url"].rpartition("/releases/")
if not mark:
    sys.exit(1)
if head == base:
    sys.exit(3)
if write != "1":
    sys.exit(4)
doc["apk_url"] = base + mark + tail
fd, new = tempfile.mkstemp(prefix=".latest.json.", dir=os.path.dirname(path))
with os.fdopen(fd, "wb") as out:
    out.write((json.dumps(doc, ensure_ascii=True, separators=(",", ":")) + "\n").encode("ascii"))
    out.flush()
    os.fchmod(out.fileno(), 0o644)
    os.fsync(out.fileno())
os.replace(new, path)' "$1" "$2" "$_dsa_own" 2>/dev/null || _dsa_rc=$?
    case "$_dsa_rc" in
        0) printf 'deploy: the app that is served has a new address: %s\n' "$2" ;;
        3) ;;
        4) printf 'deploy: the app that is served names another address than the phones are to use; it is not signed with the release keys of this server, so it stays\n' ;;
        *)
            deploy_fail "the address of the app that is served could not be changed"
            return 1
            ;;
    esac
}

# deploy_apk_address_is APK ADDRESS -> 0 when the bytes of assets/server_address.txt in APK
# are ADDRESS, 3 when they differ, 1 when APK cannot be read as a zip. No such entry and an
# empty ADDRESS are the same.
deploy_apk_address_is() {
    python3 -I -c 'import sys, zipfile
held, name = b"", "assets/server_address.txt"
with zipfile.ZipFile(sys.argv[1]) as apk:
    if name in apk.namelist():
        with apk.open(name) as entry:
            held = entry.read(256)
sys.exit(0 if held == sys.argv[2].encode() else 3)' "$1" "$2" 2>/dev/null
}

# deploy_served_stale MANIFEST KEYS -> 0 when the app beside the served MANIFEST is signed
# with KEYS and holds another server address than deploy_stamp_address gives now, else 1. An
# app that cannot be read is left alone, with one line on stderr when there is an address
# to put into it.
deploy_served_stale() {
    _dss_want=$(deploy_stamp_address)
    _dss_rc=0
    deploy_apk_address_is "$(dirname "$1")/breaker.apk" "$_dss_want" || _dss_rc=$?
    if [ "$_dss_rc" -eq 0 ] || ! deploy_served_own "$1" "$2"; then
        return 1
    fi
    [ "$_dss_rc" -ne 3 ] || return 0
    if [ -n "$_dss_want" ]; then
        printf 'deploy: the app that is served cannot be read, so the server address in it is not checked; it stays\n' >&2
    fi
    return 1
}

# deploy_kept_name NAME -> print the first free name .unfinished-NAME.<n> below releases,
# for a release folder that is moved aside and kept.
deploy_kept_name() {
    _dkn_n=1
    while [ -e "$_dpo_root/releases/.unfinished-$1.$_dkn_n" ] ||
            [ -L "$_dpo_root/releases/.unfinished-$1.$_dkn_n" ]; do
        _dkn_n=$((_dkn_n + 1))
    done
    printf '.unfinished-%s.%s\n' "$1" "$_dkn_n"
}

# deploy_served_back -> give the served app its folder releases/<version>-<code> back, the one
# its address names, under the lock. Two states:
#   `current` names that folder and it is gone: a run was killed between the two renames of
#     deploy_serve_again. .served.aside names the folder that was served.
#   `current` names releases/.unfinished-<version>-<code>.<n>: a link made by hand. Another
#     folder that has the name is not served; it is moved aside and kept.
# One line on stderr says that something was put right. Returns 0 when there is nothing to do,
# 1 when a step fails; the next run then goes on from there.
deploy_served_back() {
    _dsb_to=$(readlink "$_dpo_root/current" 2>/dev/null) || return 0
    _dsb_all=$_dpo_root/releases
    case "$_dsb_to" in
        releases/.unfinished-*-*.*)
            _dsb_name=${_dsb_to#releases/.unfinished-}
            _dsb_name=${_dsb_name%.*}
            if [ ! -d "$_dpo_root/$_dsb_to" ] && [ ! -d "$_dsb_all/$_dsb_name" ]; then
                return 0
            fi
            (
                trap '' HUP INT TERM
                ln -sfn "releases/$_dsb_name" "$_dpo_root/.current.own" || exit 1
                if [ -d "$_dpo_root/$_dsb_to" ]; then
                    if [ -e "$_dsb_all/$_dsb_name" ] || [ -L "$_dsb_all/$_dsb_name" ]; then
                        mv -T "$_dsb_all/$_dsb_name" "$_dsb_all/$(deploy_kept_name "$_dsb_name")" || exit 1
                    fi
                    mv -T "$_dpo_root/$_dsb_to" "$_dsb_all/$_dsb_name" || exit 1
                fi
                mv -T "$_dpo_root/.current.own" "$_dpo_root/current" || exit 1
            ) || return 1
            ;;
        releases/*)
            _dsb_name=${_dsb_to#releases/}
            _dsb_kept=$(readlink "$_dpo_root/.served.aside" 2>/dev/null) || return 0
            case "$_dsb_kept" in
                "releases/.unfinished-$_dsb_name".*) ;;
                *) return 0 ;;
            esac
            if [ -e "$_dsb_all/$_dsb_name" ] || [ ! -d "$_dpo_root/$_dsb_kept" ]; then
                return 0
            fi
            mv -T "$_dpo_root/$_dsb_kept" "$_dsb_all/$_dsb_name" || return 1
            ;;
        *) return 0 ;;
    esac
    printf 'deploy: the app that is served had lost its release folder; it is back as releases/%s\n' "$_dsb_name" >&2
}

# deploy_serve_again -> serve the signed app of _dpo_work in the place of the served folder of
# the same version. serve-release.sh checks, copies and hashes it into releases/.tmp-again, on
# the same disk, so a failure up to there has moved nothing. Then two renames: the served
# folder becomes _dpo_kept, and the new one takes its name. `current` names that folder all
# the time, so an app and its latest.json only ever change together. No signal is let
# through between the two; after a kill or a power cut there, deploy_served_back reads
# .served.aside. The new bytes are on the disk before the first rename (sync).
deploy_serve_again() {
    _dsg_name=$_dpo_vname-$_dpo_vcode
    _dsg_new=$_dpo_root/releases/.tmp-again
    _dpo_kept=$(deploy_kept_name "$_dsg_name")
    if rm -rf -- "${_dsg_new:?}" && mkdir "$_dsg_new" &&
            sh "$DEPLOY_SCRIPTS_DIR/serve-release.sh" --apk "$_dpo_apk" \
                --manifest "$_dpo_work/latest.json" --root "$_dsg_new" >/dev/null &&
            sync -- "$_dsg_new/releases/$_dsg_name" "$_dsg_new/releases/$_dsg_name"/* &&
            (
                trap '' HUP INT TERM
                ln -sfn "releases/$_dpo_kept" "$_dpo_root/.served.aside" || exit 1
                mv -T "$_dpo_root/releases/$_dsg_name" "$_dpo_root/releases/$_dpo_kept" || exit 1
                if ! mv -T "$_dsg_new/releases/$_dsg_name" "$_dpo_root/releases/$_dsg_name"; then
                    mv -T "$_dpo_root/releases/$_dpo_kept" "$_dpo_root/releases/$_dsg_name"
                    exit 1
                fi
                rm -f -- "$_dpo_root/.served.aside"
                rm -rf -- "${_dsg_new:?}"
                exit 0
            ); then
        return 0
    fi
    deploy_fail "the release could not be served"
    rm -rf -- "${_dsg_new:?}" 2>/dev/null || true
    if [ -e "$_dpo_root/releases/$_dsg_name" ]; then
        rm -f -- "$_dpo_root/.served.aside" 2>/dev/null || true
    else
        deploy_fail "no app is served now: the folder of the served app is releases/$_dpo_kept and did not get its name back; run this again"
    fi
    return 1
}

# deploy_signer_image CHECKOUT -> print the name of the signer image of CHECKOUT:
# breaker-apk-signer: and the first 12 hex digits of the sha256 of its recipe. A changed
# recipe so gets an image of its own, also on a server that has one of another recipe.
# Prints nothing and returns 1 when the recipe is a link or no readable regular file.
deploy_signer_image() {
    _dsi_recipe=$1/server/modules/deploy/images/apk-signer/Dockerfile
    if [ -L "$_dsi_recipe" ] || [ ! -f "$_dsi_recipe" ] || [ ! -r "$_dsi_recipe" ]; then
        return 1
    fi
    # Read from stdin: sha256sum quotes an unusual file name in its output.
    _dsi_sum=$(sha256sum < "$_dsi_recipe" 2>/dev/null) || return 1
    _dsi_sum=${_dsi_sum%% *}
    [ "${#_dsi_sum}" -eq 64 ] || return 1
    printf 'breaker-apk-signer:%.12s\n' "$_dsi_sum"
}

# deploy_publish_own REMOTE CHECKOUT KEY_HOST BIND PORT -> publish the app
# release of the pulled tree, signed with the keys of THIS server, after the
# swap is healthy. install.sh and update.sh call it when no --apk is given.
#
# The release is app-v<versionName> of CHECKOUT under deploy_app_release_base.
# Steps, in order: the signer image (named after CHECKOUT's recipe by
# deploy_signer_image, and built when there is none of that name),
# server-keys.sh (the keys are in release-keys beside KEY_HOST),
# fetch-release-apk.sh (checks the unsigned APK and stamps this server's update
# key into it), sign-apk.sh, write-manifest.sh and serve-release.sh. The apk
# url is under deploy_phone_base: the public address in ENV_FILE, else BIND and
# PORT. The app takes an update only from the address that is set on the phone.
#
# Returns 0 with one line, and publishes nothing, when there is no release address, when
# the tag has no app release (asked first, with --probe), and when the app that is served
# has the same version code or a higher one. The app that is served then gets the address
# of deploy_phone_base in its latest.json, when it is signed with the keys of this server.
#
# The same version is published again, with one line before it, when the served app is signed
# with the keys of this server and holds another server address (deploy_stamp_address) than a
# new one would, or none. An app the owner gave with --apk is no exception. Its version code
# stays, so no phone sees an update. A release that cannot be fetched is then one line and no
# failure. The new folder is whole before the served one is moved aside, and the served one
# gets its name back when the last step fails (deploy_serve_again). What a killed run left is
# put right at the start of the next one, also when that one publishes nothing
# (deploy_served_back).
#
# A phone takes an update only from the keys it knows. So when an app is served, the
# release-keys folder must be there and belong to that app: manifest.key must give the
# signature that is served, and the certificate of the new APK must be the one of the
# served APK. If not, it returns 1 and serves nothing, unless the caller sets
# NEW_APP_KEYS=1 (its --new-app-keys option): then the keys that are there are used, or
# made when there are none. Every other failure returns 1 and names the part that failed;
# the release that is served stays as it is.
#
# When no app is served and there is no release-keys folder, the keys are made. A caller
# that sets APP_KEYS_NEED_OPTION=1 gets a stop in that case, before the image and the keys,
# unless NEW_APP_KEYS=1 (deploy_keys_withheld). install.sh sets it over existing data: that
# can be a restored server, whose keys are in the backup copy of the owner. In that case
# every failure returns 3, so that the caller does not send the owner to update.sh, which
# makes new keys, and a run without an app release says so in one more line.
#
# A lock on the release volume keeps two runs apart. A release folder of this version that
# is not served is moved aside to releases/.unfinished-<version>-<code>.<n>, right before
# the new one takes its place.
#
# The work folder (mode 0700, beside CHECKOUT) holds the two APKs, the notes
# and the manifest, never a key. It is removed after a run without a failure; after a
# failure it stays, and one line names it. The folder of another run is never touched.
deploy_publish_own() {
    _dpo_keys=$(dirname "$3")/release-keys
    _dpo_served=''
    _dpo_again=0
    _dpo_end=0
    deploy_publish_steps "$@" || _dpo_end=$?
    if deploy_keys_withheld; then
        [ "$_dpo_end" -eq 0 ] || return 3
        # With the word none update.sh makes no keys either.
        if [ "$(deploy_env_value BREAKER_APP_RELEASE_BASE)" != none ]; then
            printf 'deploy: this server has data, but no release keys at %s; when an app of this server is on a phone, put your backup copy of the folder back before update.sh runs, because update.sh makes new keys when it publishes an app\n' "$_dpo_keys" >&2
        fi
        return 0
    fi
    return "$_dpo_end"
}

# deploy_keys_withheld -> 0 when deploy_publish_own makes no release keys by itself: the
# caller wants the option for them (APP_KEYS_NEED_OPTION=1), it is not given, nothing has
# the name of the folder, and no app is served. _dpo_served is empty too when what is served
# cannot be told; that counts as no app, because a needless stop costs less than new keys.
deploy_keys_withheld() {
    [ "${APP_KEYS_NEED_OPTION:-0}" = 1 ] && [ "${NEW_APP_KEYS:-0}" != 1 ] &&
        [ -z "$_dpo_served" ] && [ ! -e "$_dpo_keys" ] && [ ! -L "$_dpo_keys" ]
}

# deploy_publish_steps -> the part of deploy_publish_own up to its lock, with the same
# arguments; _dpo_keys is set.
deploy_publish_steps() {
    _dpo_checkout=$2

    _dpo_phone=$(deploy_phone_base "$4" "$5") || return 1

    # The release that is served: the volume serve-release.sh writes to.
    _dpo_root=$(docker volume inspect -f '{{.Mountpoint}}' breaker_breaker_releases 2>/dev/null) || _dpo_root=''
    # Before every end of this step, but not while another run holds the lock.
    if [ -d "$_dpo_root" ] && [ -r "$_dpo_root" ]; then
        {
            if flock -n 8 2>/dev/null && ! deploy_served_back; then
                printf 'deploy: the app that is served has lost its release folder and could not get it back; phones cannot download it; run this again\n' >&2
            fi
        } 8<"$_dpo_root"
    fi
    if [ -n "$_dpo_root" ] && { [ -e "$_dpo_root/current" ] || [ -L "$_dpo_root/current" ]; }; then
        _dpo_served=$_dpo_root/current/latest.json
    fi

    if [ "$(deploy_env_value BREAKER_APP_RELEASE_BASE)" = none ]; then
        deploy_not_published "$_dpo_served" "$_dpo_phone" "$_dpo_keys" "BREAKER_APP_RELEASE_BASE is none"
        return 0
    fi
    if ! _dpo_base=$(deploy_app_release_base "$1"); then
        deploy_fail "BREAKER_APP_RELEASE_BASE must be an http or https address with a host, and no user part, query or fragment"
        return 1
    fi
    if [ -z "$_dpo_base" ]; then
        deploy_not_published "$_dpo_served" "$_dpo_phone" "$_dpo_keys" \
            "BREAKER_APP_RELEASE_BASE is not set and --remote is not a GitHub repository"
        return 0
    fi
    if ! _dpo_version=$(deploy_app_version "$_dpo_checkout"); then
        deploy_fail "the app version cannot be read from the checkout"
        return 1
    fi
    _dpo_vname=${_dpo_version% *}
    _dpo_vcode=${_dpo_version#* }
    if [ -z "$_dpo_root" ] || [ ! -d "$_dpo_root" ] || [ ! -r "$_dpo_root" ]; then
        deploy_fail "the release volume could not be read"
        return 1
    fi
    if ! command -v flock >/dev/null 2>&1; then
        deploy_fail "flock is not available"
        return 1
    fi
    # The lock is on the open volume folder and ends with this block.
    { deploy_publish_locked; } 8<"$_dpo_root"
}

# deploy_publish_locked -> the part of deploy_publish_own that runs under its lock
# (descriptor 8), with the _dpo_ values set before it.
deploy_publish_locked() {
    if ! flock -n 8; then
        deploy_fail "another run is publishing the app; run this again when it has ended"
        return 1
    fi
    if [ -n "$_dpo_served" ]; then
        if ! _dpo_served_code=$(python3 -I -c 'import json, sys
with open(sys.argv[1], encoding="utf-8") as handle:
    doc = json.load(handle)
code = doc["version_code"]
if type(code) is not int:
    sys.exit(1)
print(code, ascii(doc.get("version")))' "$_dpo_served" 2>/dev/null); then
            deploy_fail "the manifest that is served cannot be read: $_dpo_served; make the link $_dpo_root/current name a whole folder below $_dpo_root/releases, or, when there is none, move the link aside, and run this again"
            # What is served cannot be told, so deploy_keys_withheld counts it as no app:
            # with the link moved aside update.sh finds none and makes new keys.
            _dpo_served=''
            return 1
        fi
        _dpo_served_name=${_dpo_served_code#* }
        _dpo_served_code=${_dpo_served_code%% *}
        if [ "$_dpo_served_code" = "$_dpo_vcode" ]; then
            if [ "$_dpo_served_name" = "'$_dpo_vname'" ] && deploy_served_stale "$_dpo_served" "$_dpo_keys"; then
                _dpo_again=1
            else
                printf 'deploy: app %s (%s) is the release that is served; nothing to publish\n' "$_dpo_vname" "$_dpo_vcode"
                deploy_no_new_keys
            fi
            # Also before the app is published again: a failure after this leaves the
            # served app with the address the phones are to use.
            _dpo_rc=0
            deploy_served_address "$_dpo_served" "$_dpo_phone" "$_dpo_keys" || _dpo_rc=$?
            if [ "$_dpo_again" = 0 ] || [ "$_dpo_rc" -ne 0 ]; then
                return "$_dpo_rc"
            fi
        fi
        if [ "$_dpo_served_code" -gt "$_dpo_vcode" ]; then
            deploy_not_published "$_dpo_served" "$_dpo_phone" "$_dpo_keys" "the app that is served is newer than the one of this tag"
            return 0
        fi
    fi

    # Asked before the image and the keys: without an app release nothing is made.
    _dpo_rc=0
    sh "$DEPLOY_SCRIPTS_DIR/fetch-release-apk.sh" --tag "app-v$_dpo_vname" \
        --release-base "$_dpo_base" --probe >/dev/null || _dpo_rc=$?
    if [ "$_dpo_rc" -eq 4 ]; then
        deploy_not_published "$_dpo_served" "$_dpo_phone" "$_dpo_keys" \
            "the app release app-v$_dpo_vname, or one of its two files, is not at the release address"
        return 0
    fi
    if [ "$_dpo_rc" -ne 0 ]; then
        deploy_fetch_failed || return 1
        return 0
    fi
    if [ "$_dpo_again" = 1 ]; then
        printf 'deploy: app %s (%s) is served with no server address in it, or with an old one: the same version is published again from the app release, also in the place of an app that was given with --apk\n' "$_dpo_vname" "$_dpo_vcode"
    fi
    if [ -n "$_dpo_served" ] && [ ! -e "$_dpo_keys" ] && [ ! -L "$_dpo_keys" ] && [ "${NEW_APP_KEYS:-0}" != 1 ]; then
        deploy_fail "an app is served, but this server has no release keys at $_dpo_keys; put your backup copy back. With new keys every phone must install the app again; to make them, run this again with --new-app-keys"
        return 1
    fi
    if deploy_keys_withheld; then
        deploy_fail "this server has data, but no release keys at $_dpo_keys; when an app of this server is on a phone, put your backup copy of the folder back. New keys make every such phone install the app again; to make them, or when no phone has the app yet, run this again with --new-app-keys"
        return 1
    fi

    if ! _dpo_image=$(deploy_signer_image "$_dpo_checkout"); then
        deploy_fail "the recipe of the signer image cannot be read"
        return 1
    fi
    if ! docker image inspect "$_dpo_image" >/dev/null 2>&1; then
        # Without the cache: a cached layer would bring the packages of an earlier build.
        if ! docker build --no-cache --pull=false \
                -f "$_dpo_checkout/server/modules/deploy/images/apk-signer/Dockerfile" \
                -t "$_dpo_image" "$_dpo_checkout"; then
            deploy_fail "the signer image could not be built"
            return 1
        fi
    fi
    # The backup note of new keys is on stderr and reaches the owner.
    if ! sh "$DEPLOY_SCRIPTS_DIR/server-keys.sh" --dir "$_dpo_keys" \
            --signer-image "$_dpo_image" >/dev/null; then
        deploy_fail "the release keys of this server could not be used"
        return 1
    fi
    _dpo_other="With other keys every phone must install the app again; to go on with the keys that are there, run this again with --new-app-keys"
    if [ "$_dpo_again" = 1 ]; then
        _dpo_other="The same version is never published with other keys"
    fi
    if [ -n "$_dpo_served" ] && [ "${NEW_APP_KEYS:-0}" != 1 ] && ! deploy_served_own "$_dpo_served" "$_dpo_keys"; then
        deploy_fail "the app that is served is not signed with the release keys at $_dpo_keys; put the keys of that app back. $_dpo_other"
        return 1
    fi
    if ! _dpo_work=$(mktemp -d "$(deploy_staging_parent "$_dpo_checkout")/breaker-publish.XXXXXX"); then
        deploy_fail "the publish work folder could not be created"
        return 1
    fi
    if ! deploy_publish_work; then
        printf 'deploy: the work of this run is kept in %s; it holds copies of the app and no key\n' "$_dpo_work" >&2
        return 1
    fi
    deploy_publish_work_remove
}

# deploy_fetch_failed -> the end of a run whose release could not be fetched and checked: a
# failure, but only a line when the same version was to be published again, because the
# server then serves what it served before.
deploy_fetch_failed() {
    if [ "$_dpo_again" = 1 ]; then
        deploy_not_published "$_dpo_served" "$_dpo_phone" "$_dpo_keys" \
            "the app release app-v$_dpo_vname could not be fetched and checked"
        return 0
    fi
    deploy_fail "the app release could not be fetched and checked"
}

# deploy_publish_work_remove -> remove _dpo_work, the work folder of this run, and nothing
# else. It comes after a run without a failure, so a folder that cannot be removed is one
# note on stderr and no failure. Always returns 0.
deploy_publish_work_remove() {
    case "${_dpo_work##*/}" in
        breaker-publish.??????)
            if [ ! -L "$_dpo_work" ] && [ -d "$_dpo_work" ] && rm -rf -- "$_dpo_work" 2>/dev/null; then
                return 0
            fi
            ;;
    esac
    printf 'deploy: the work folder of this run could not be removed: %s; it holds copies of the app and no key, and may be deleted\n' "$_dpo_work" >&2
    return 0
}

# deploy_publish_work -> the part of deploy_publish_locked that works in _dpo_work: fetch,
# sign and serve the app. Returns 0 when the app is served, and when the release is not
# there at the download. ENV_FILE is handed to fetch-release-apk.sh, which reads the address
# of this server from it: the callers do not export it.
deploy_publish_work() {
    _dpo_rc=0
    _dpo_apk=$(ENV_FILE="${ENV_FILE:-}" sh "$DEPLOY_SCRIPTS_DIR/fetch-release-apk.sh" --tag "app-v$_dpo_vname" \
        --release-base "$_dpo_base" --keys "$_dpo_keys/update_keys.txt" \
        --out-dir "$_dpo_work/unsigned" --signer-image "$_dpo_image") || _dpo_rc=$?
    if [ "$_dpo_rc" -eq 4 ]; then
        deploy_not_published "$_dpo_served" "$_dpo_phone" "$_dpo_keys" \
            "the app release app-v$_dpo_vname, or one of its two files, is not at the release address"
        return 0
    fi
    if [ "$_dpo_rc" -ne 0 ]; then
        deploy_fetch_failed || return 1
        return 0
    fi
    if ! _dpo_apk=$(sh "$DEPLOY_SCRIPTS_DIR/sign-apk.sh" --in "$_dpo_apk" \
            --keystore "$_dpo_keys/keystore.p12" --alias breaker \
            --pass-file "$_dpo_keys/keystore.pass" --out-dir "$_dpo_work/signed" \
            --builder-image "$_dpo_image" --apksigner /usr/bin/apksigner); then
        deploy_fail "the app could not be signed"
        return 1
    fi
    # Stamping, padding and signing add bytes to what fetch-release-apk.sh measured.
    if [ "$(wc -c < "$_dpo_apk")" -gt 268435456 ]; then
        deploy_fail "the signed app is larger than a phone downloads (268435456 bytes)"
        return 1
    fi

    # manifest.key belongs to the served app; the keystore must as well.
    if [ "$_dpo_again" = 1 ] || { [ -n "$_dpo_served" ] && [ "${NEW_APP_KEYS:-0}" != 1 ]; }; then
        if ! _dpo_signer=$(deploy_apk_signer "$_dpo_image" "$_dpo_root/current/breaker.apk") \
            || ! _dpo_signer_new=$(deploy_apk_signer "$_dpo_image" "$_dpo_apk"); then
            deploy_fail "the signer of the app that is served and of the new one could not be compared"
            return 1
        fi
        if [ "$_dpo_signer" != "$_dpo_signer_new" ]; then
            deploy_fail "the app that is served is not signed with keystore.p12 at $_dpo_keys; put the keys of that app back. $_dpo_other"
            return 1
        fi
    fi

    if ! printf 'breaker app release\n' > "$_dpo_work/notes.txt"; then
        deploy_fail "the notes file could not be written"
        return 1
    fi
    set -- --apk "$_dpo_apk" --version-name "$_dpo_vname" --version-code "$_dpo_vcode" \
        --apk-url "$_dpo_phone/releases/${_dpo_vname}-${_dpo_vcode}/breaker.apk" \
        --notes-file "$_dpo_work/notes.txt" --key-file "$_dpo_keys/manifest.key" \
        --out "$_dpo_work/latest.json"
    # write-manifest.sh takes only a higher version code than that of the current manifest.
    if [ -n "$_dpo_served" ] && [ "$_dpo_again" = 0 ]; then
        set -- "$@" --current-manifest "$_dpo_served"
    fi
    if ! sh "$DEPLOY_SCRIPTS_DIR/write-manifest.sh" "$@" >/dev/null; then
        deploy_fail "the update manifest could not be written"
        return 1
    fi
    # Moved at this point, with the new release ready to take its place.
    _dpo_left=$_dpo_root/releases/$_dpo_vname-$_dpo_vcode
    _dpo_kept=''
    if [ "$_dpo_again" = 1 ] && [ -d "$_dpo_left" ] &&
            [ "$(cd -P -- "$_dpo_left" && pwd -P)" = "$(cd -P -- "$_dpo_root/current" && pwd -P)" ]; then
        deploy_serve_again || return 1
    else
        # There, but not served: a run cut short left it, or an older release is served again.
        if [ -e "$_dpo_left" ] || [ -L "$_dpo_left" ]; then
            _dpo_aside=$(deploy_kept_name "$_dpo_vname-$_dpo_vcode")
            if ! mv -T "$_dpo_left" "$_dpo_root/releases/$_dpo_aside"; then
                deploy_fail "the release folder that is not served could not be moved aside"
                return 1
            fi
            printf 'deploy: a release folder of this version is there and not served; it is kept as releases/%s\n' \
                "$_dpo_aside" >&2
        fi
        if ! deploy_serve_release --apk "$_dpo_apk" --manifest "$_dpo_work/latest.json"; then
            deploy_fail "the release could not be served"
            return 1
        fi
    fi
    printf 'deploy: app %s (%s) is published\n' "$_dpo_vname" "$_dpo_vcode"
    if [ -n "$_dpo_kept" ]; then
        printf 'deploy: the release folder with the old app is kept as releases/%s\n' "$_dpo_kept" >&2
    fi
    if [ "$_dpo_again" = 1 ]; then
        deploy_no_new_keys
    fi
}
