"""Stub tool texts for rotate_service_key_fixture.py: a fake docker, curl, stat, chown,
mv, cp, chmod and rm. Each stub logs its call and whether the host key is present, then
runs the real tool, or fails on request. The fixture imports these names."""
import os
import shutil

REAL_STAT = shutil.which("stat")
REAL_MV = shutil.which("mv")
REAL_CP = shutil.which("cp")
REAL_CHMOD = shutil.which("chmod")
# /bin/rm, not the first rm on PATH: a shell wrapper named rm can re-enter the stub below.
REAL_RM = "/bin/rm" if os.path.exists("/bin/rm") else shutil.which("rm")
REAL_CAT = shutil.which("cat")
REAL_TR = shutil.which("tr")

STUB_DOCKER = r"""#!/bin/sh
printf 'docker %s\n' "$*" >> "$STUB_LOG"
if [ -e "$STUB_HOST_KEY" ]; then printf 'host-key present\n' >> "$STUB_LOG"; else printf 'host-key absent\n' >> "$STUB_LOG"; fi
case "$*" in
    *" ps "*) [ -n "${STUB_PS_OUT:-}" ] && printf '%s\n' "$STUB_PS_OUT"; exit "${STUB_PS_RC:-0}" ;;
esac
if [ -n "${STUB_FAIL:-}" ] && [ ! -e "$STUB_MARK" ]; then
    case "$*" in
        *"$STUB_FAIL"*) : > "$STUB_MARK"; exit 1 ;;
    esac
fi
if [ -n "${STUB_BLOCK:-}" ] && [ ! -e "$STUB_BLOCK_MARK" ]; then
    case "$*" in
        *"$STUB_BLOCK"*) : > "$STUB_BLOCK_MARK"; sleep "${STUB_BLOCK_SECS:-5}"; exit 0 ;;
    esac
fi
exit 0
"""

STUB_CURL = r"""#!/bin/sh
printf 'curl %s\n' "$*" >> "$STUB_LOG"
printf '{"status":"ok"} 200\n'
exit "${STUB_CURL_RC:-0}"
"""

STUB_STAT = r"""#!/bin/sh
fmt=""
prev=""
last=""
for arg in "$@"; do
    if [ "$prev" = "-c" ]; then fmt=$arg; fi
    prev=$arg
    last=$arg
done
case "$fmt" in
    '%u:%g'|'%u'|'%g') ;;
    *) exec "@REAL_STAT@" "$@" ;;
esac
ino=$("@REAL_STAT@" -c %i "$last") || exit 1
line=$(awk -v i="$ino" '$1 == i { u = $2; g = $3 } END { if (u != "") print u, g }' "$STUB_OWNERS")
if [ -z "$line" ]; then line=$("@REAL_STAT@" -c '%u %g' "$last") || exit 1; fi
set -- $line
case "$fmt" in
    '%u:%g') printf '%s:%s\n' "$1" "$2" ;;
    '%u') printf '%s\n' "$1" ;;
    '%g') printf '%s\n' "$2" ;;
esac
exit 0
"""

STUB_CHOWN = r"""#!/bin/sh
printf 'chown %s\n' "$*" >> "$STUB_LOG"
if [ -e "$STUB_HOST_KEY" ]; then printf 'host-key present\n' >> "$STUB_LOG"; else printf 'host-key absent\n' >> "$STUB_LOG"; fi
spec=$1
path=$2
if [ -n "${STUB_CHOWN_FAIL:-}" ] && [ ! -e "$STUB_CHOWN_MARK" ]; then
    case "$path" in
        *"$STUB_CHOWN_FAIL"*) : > "$STUB_CHOWN_MARK"; exit 1 ;;
    esac
fi
# STUB_CHOWN_BLOCK sleeps on the first chown whose path holds this text (a signal lands there).
if [ -n "${STUB_CHOWN_BLOCK:-}" ] && [ ! -e "$STUB_BLOCK_MARK" ]; then
    case "$path" in
        *"$STUB_CHOWN_BLOCK"*) : > "$STUB_BLOCK_MARK"; sleep "${STUB_BLOCK_SECS:-5}" ;;
    esac
fi
case "$spec" in
    *:*) uid=${spec%%:*}; gid=${spec#*:} ;;
    *) uid=$spec; gid=$("@REAL_STAT@" -c %g "$path") || exit 1 ;;
esac
ino=$("@REAL_STAT@" -c %i "$path") || exit 1
printf '%s %s %s\n' "$ino" "$uid" "$gid" >> "$STUB_OWNERS"
exit 0
"""

STUB_MV = r"""#!/bin/sh
printf 'mv %s\n' "$*" >> "$STUB_LOG"
if [ -e "$STUB_HOST_KEY" ]; then printf 'host-key present\n' >> "$STUB_LOG"; else printf 'host-key absent\n' >> "$STUB_LOG"; fi
if [ -n "${STUB_MV_BLOCK:-}" ] && [ ! -e "$STUB_BLOCK_MARK" ]; then
    case "$*" in
        *"$STUB_MV_BLOCK"*) : > "$STUB_BLOCK_MARK"; sleep "${STUB_BLOCK_SECS:-5}"; exit 1 ;;
    esac
fi
if [ -n "${STUB_MV_FAIL:-}" ]; then
    case "${1##*/}" in
        *"$STUB_MV_FAIL"*) exit 1 ;;
    esac
fi
exec "@REAL_MV@" "$@"
"""

STUB_CP = r"""#!/bin/sh
printf 'cp %s\n' "$*" >> "$STUB_LOG"
if [ -e "$STUB_HOST_KEY" ]; then printf 'host-key present\n' >> "$STUB_LOG"; else printf 'host-key absent\n' >> "$STUB_LOG"; fi
exec "@REAL_CP@" "$@"
"""

# STUB_CHMOD_FAIL: a chmod whose arguments hold this text fails.
STUB_CHMOD = r"""#!/bin/sh
printf 'chmod %s\n' "$*" >> "$STUB_LOG"
if [ -e "$STUB_HOST_KEY" ]; then printf 'host-key present\n' >> "$STUB_LOG"; else printf 'host-key absent\n' >> "$STUB_LOG"; fi
if [ -n "${STUB_CHMOD_FAIL:-}" ]; then
    case "$*" in
        *"$STUB_CHMOD_FAIL"*) exit 1 ;;
    esac
fi
exec "@REAL_CHMOD@" "$@"
"""

# STUB_RM_FAIL fails an rm whose arguments hold its text; STUB_RM_BLOCK sleeps on the first.
STUB_RM = r"""#!/bin/sh
printf 'rm %s\n' "$*" >> "$STUB_LOG"
if [ -e "$STUB_HOST_KEY" ]; then printf 'host-key present\n' >> "$STUB_LOG"; else printf 'host-key absent\n' >> "$STUB_LOG"; fi
if [ -n "${STUB_RM_FAIL:-}" ]; then
    case "$*" in
        *"$STUB_RM_FAIL"*) exit 1 ;;
    esac
fi
if [ -n "${STUB_RM_BLOCK:-}" ] && [ ! -e "$STUB_BLOCK_MARK" ]; then
    case "$*" in
        *"$STUB_RM_BLOCK"*) : > "$STUB_BLOCK_MARK"; sleep "${STUB_BLOCK_SECS:-5}" ;;
    esac
fi
exec "@REAL_RM@" "$@"
"""


# STUB_CAT_FAIL: a cat whose arguments hold this text fails (the rotate side reads the key with cat).
STUB_CAT = r"""#!/bin/sh
if [ -n "${STUB_CAT_FAIL:-}" ]; then
    case "$*" in
        *"$STUB_CAT_FAIL"*) exit 1 ;;
    esac
fi
exec "@REAL_CAT@" "$@"
"""


# STUB_TR_FAIL: a tr whose arguments hold this text fails with no output (the key read of the check).
STUB_TR = r"""#!/bin/sh
if [ -n "${STUB_TR_FAIL:-}" ]; then
    case "$*" in
        *"$STUB_TR_FAIL"*) exit 1 ;;
    esac
fi
exec "@REAL_TR@" "$@"
"""


def stub(text):
    return (text.replace("@REAL_STAT@", REAL_STAT).replace("@REAL_MV@", REAL_MV)
            .replace("@REAL_CP@", REAL_CP).replace("@REAL_CHMOD@", REAL_CHMOD)
            .replace("@REAL_RM@", REAL_RM).replace("@REAL_CAT@", REAL_CAT).replace("@REAL_TR@", REAL_TR))
