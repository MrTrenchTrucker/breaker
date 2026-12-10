#!/bin/sh
# prove_trainer_runner.sh: checks a built trainer-runner image against the isolation rules
# of docker-compose.yml (the trainer-runner service), and runs the kill proof.
#
# Usage:
#   prove_trainer_runner.sh <image>       run the proof against a built image (needs docker)
#   prove_trainer_runner.sh --selftest    run every check function on good and planted-bad
#                                         evidence (needs no docker and no network)
#
# Output: one `PASS <check>` or `FAIL <check>` line per check; exit non-zero on any FAIL.
#
# Every run starts with a precheck: the container must be running and PID 1 must be the
# supervisor. If either is not so, the run stops there (ARM-ABORTED <flag> for an ARM run)
# and no later check runs.
#
# ARM=<flag> changes one thing about the container and expects exactly one FAIL, named for
# that flag. It prints one verdict line and exits 0 only for ARM-OK:
#   ARM-OK <flag>          exactly one FAIL, and it is the expected check
#   ARM-NOT-RED <flag>     no FAIL: the change was not seen
#   ARM-MULTI-RED <flag>   two or more FAILs: the red cannot be attributed
#   ARM-WRONG-RED <flag>   one FAIL, but another check (or the container never started)
# The flags: network, read-only, noexec, cap-drop, no-new-privileges.
#
# Docker commands used: run, exec, inspect, logs, history, rm, volume rm. No socket is
# mounted. Every wait has a timeout (PROVE_WAIT_S, default 60 seconds). PEAK_RSS_BYTES <n> is
# the kill-case runner's cgroup peak (memory.peak): the container's peak, not the trainer's RSS.
set -eu
set -f

# ---------------------------------------------------------------------------------------
# Pure checks: evidence in as arguments, exit status out (0 = PASS). Nothing here calls
# docker. --selftest runs these on planted evidence.
# ---------------------------------------------------------------------------------------

# ok_equals <evidence> <expected>
ok_equals() { [ "$1" = "$2" ]; }

# /proc/1/cmdline (NULs turned into spaces): the last argument is a path ending in /runner.py.
# set -f (top of the script) keeps the word split below from globbing.
ok_pid1_is_runner() {
    last=''
    for tok in $1; do last=$tok; done
    case "$last" in
        */runner.py) return 0 ;;
        *) return 1 ;;
    esac
}

# /proc/1/status: PID 1 (the supervisor) holds exactly SETGID (bit 6), SETUID (bit 7) and KILL
# (bit 5) as its effective and bounding sets: 0xe0. The trainer's process holds none: 0.
ok_pid1_capeff()       { printf '%s\n' "$1" | grep -q '^CapEff:[[:space:]]*00000000000000e0$'; }
ok_pid1_capbnd()       { printf '%s\n' "$1" | grep -q '^CapBnd:[[:space:]]*00000000000000e0$'; }
ok_trainer_capeff_zero() { printf '%s\n' "$1" | grep -q '^CapEff:[[:space:]]*0000000000000000$'; }
ok_nnp()    { printf '%s\n' "$1" | grep -q '^NoNewPrivs:[[:space:]]*1$'; }

# The trainer's kill of PID 1 must fail with a permission error (not "no such process").
ok_kill_denied() { printf '%s\n' "$1" | grep -q 'Operation not permitted'; }

# The published archive (publish case): mode exactly 0640, so no world bit is set.
# A FIFO planted as a result part is not checked here: the python unit tests of runner.py cover it.
ok_archive_mode() { [ "$1" = 640 ] && [ "$(printf '%s' "$1" | cut -c3)" = 0 ]; }

# A read of the archive, as uid 10001, returns a byte count above zero.
ok_archive_read() {
    case "$1" in
        ''|*[!0-9]*|0) return 1 ;;
        *) return 0 ;;
    esac
}

# A read of the archive, as the trainer uid 10004, is refused: the evidence is "denied".
ok_trainer_denied() { [ "$1" = denied ]; }

# The trainer's own scanner on the pinned base checkpoint: the marker line, exactly (anything else fails).
ok_pinned_scan() { [ "$1" = 'PINNED-SCAN-OK' ]; }

# The trainer's write into /spool/out and its listing of /spool/in: "refused" is the only answer.
ok_trainer_cannot_write_out() { ok_equals "$1" refused; }
ok_trainer_cannot_list_in() { ok_equals "$1" refused; }

# The publish job's status: state done and exit 0 (the runner writes sorted JSON, exit first).
ok_status_done_zero() { ok_status_state "$1" done && printf '%s\n' "$1" | grep -Eq '"exit": *0'; }

# /proc/net/dev from line 3 on: the only interface is lo.
ok_only_lo() {
    names=$(printf '%s\n' "$1" | cut -d: -f1 | tr -d ' ' | sed '/^$/d')
    [ "$names" = lo ]
}

# /proc/self/mountinfo: the line whose mount point is / has ro among its per-mount options.
ok_root_ro() {
    printf '%s\n' "$1" | awk '$5 == "/" { n = split($6, a, ","); for (i = 1; i <= n; i++) if (a[i] == "ro") f = 1 } END { exit f ? 0 : 1 }'
}

# The exit status of running a copied binary from /tmp: 126 means exec was refused.
ok_tmp_exec_denied() { ok_equals "$1" 126; }

# The job status file names the expected terminal state, exactly (failed never passes).
ok_status_state() { printf '%s\n' "$1" | grep -Eq "\"state\": *\"$2\""; }

# The sleeper pid is a non-empty decimal number.
ok_sleeper_pid() {
    case "$1" in
        ''|*[!0-9]*) return 1 ;;
        *) return 0 ;;
    esac
}

# The supervisor logs the kill line, and the reap line comes after it.
ok_reap_order() {
    kline=$(printf '%s\n' "$1" | grep -n 'kill(-1, SIGKILL), then reap until ECHILD' | head -n 1 | cut -d: -f1) || true
    rline=$(printf '%s\n' "$1" | grep -n 'reaped: ECHILD' | head -n 1 | cut -d: -f1) || true
    [ -n "$kline" ] && [ -n "$rline" ] && [ "$kline" -lt "$rline" ]
}

# The service key name, and the dummy value used as a canary, are absent from the environment.
ok_no_service_key() {
    ! printf '%s\n' "$1" | grep -q 'BREAKER_WHISPER_SYNC_API_SERVICE_KEY\|prove-dummy'
}

# The image history has no ADD of a url, and the history was read at all.
ok_no_url_add() {
    [ -n "$1" ] && ! printf '%s\n' "$1" | grep -q 'ADD http'
}

# The check an ARM flag is expected to turn red.
arm_expected() {
    case "$1" in
        network) echo 'only lo interface' ;;
        read-only) echo 'root mounted read-only' ;;
        noexec) echo '/tmp exec denied' ;;
        cap-drop) echo 'pid1-cap-bnd' ;;
        no-new-privileges) echo 'NoNewPrivs is set' ;;
        *) echo '' ;;
    esac
}

# arm_verdict <flag> <fail-count> <failed-check-name>: prints the verdict; 0 only for ARM-OK.
arm_verdict() {
    if [ "$2" = 0 ]; then echo "ARM-NOT-RED $1"; return 1; fi
    if [ "$2" -gt 1 ]; then echo "ARM-MULTI-RED $1"; return 1; fi
    if [ "$3" = "$(arm_expected "$1")" ]; then echo "ARM-OK $1"; return 0; fi
    echo "ARM-WRONG-RED $1"
    return 1
}

# ---------------------------------------------------------------------------------------
# Selftest: each check on a good input (must PASS) and planted bad inputs (must FAIL).
# ---------------------------------------------------------------------------------------

ST_MISS=0
ST_BEFORE=0

st_begin() { ST_BEFORE=$ST_MISS; }

# st_case <expect: pass|fail> <fn> <args...>: records a miss when the result is not what was expected
st_case() {
    expect=$1
    fn=$2
    shift 2
    if "$fn" "$@" >/dev/null 2>&1; then got=pass; else got=fail; fi
    if [ "$got" != "$expect" ]; then
        ST_MISS=$((ST_MISS + 1))
        echo "SELFTEST-MISS expected $expect got $got: $fn $*"
    fi
}

st_end() {
    if [ "$ST_MISS" = "$ST_BEFORE" ]; then
        echo "SELFTEST-OK $1"
    else
        echo "SELFTEST-FAIL $1"
    fi
}

# st_text <expected-output> <fn> <args...>: the printed line must be exactly the expected text
st_text() {
    want=$1
    shift
    got=$("$@" 2>/dev/null || true)
    if [ "$got" != "$want" ]; then
        ST_MISS=$((ST_MISS + 1))
        echo "SELFTEST-MISS expected output '$want' got '$got': $*"
    fi
}

selftest() {
    ST_MISS=0
    NL='
'
    TAB=$(printf '\t')

    st_begin
    st_case pass ok_pid1_is_runner '/opt/breaker/trainer-venv/bin/python -I /opt/breaker/runner/runner.py '
    st_case fail ok_pid1_is_runner 'sleep 1000 '
    st_case fail ok_pid1_is_runner 'sh -c sleep 1000'
    st_case fail ok_pid1_is_runner ''
    st_case fail ok_pid1_is_runner '/bin/sh /opt/breaker/stub/stub.sh /spool/in /spool/out/x'
    st_case fail ok_pid1_is_runner '/opt/breaker/runner/runner.py.bak'
    st_case fail ok_pid1_is_runner 'runner.py'
    st_end pid1-is-runner-py

    GOOD_STATUS="Name:${TAB}runner${NL}CapEff:${TAB}00000000000000e0${NL}CapBnd:${TAB}00000000000000e0${NL}NoNewPrivs:${TAB}1"
    st_begin
    st_case pass ok_pid1_capeff "$GOOD_STATUS"
    st_case fail ok_pid1_capeff "CapEff:${TAB}00000000000000ff"
    st_case fail ok_pid1_capeff "CapEff:${TAB}0000000000000000"
    st_case fail ok_pid1_capeff "CapEff:${TAB}0000000000000001"
    st_end pid1-cap-eff

    st_begin
    st_case pass ok_pid1_capbnd "$GOOD_STATUS"
    st_case fail ok_pid1_capbnd "CapBnd:${TAB}00000000a80425fb"
    st_case fail ok_pid1_capbnd "CapBnd:${TAB}0000000000000000"
    st_case fail ok_pid1_capbnd "CapBnd:${TAB}00000000000000ff"
    st_end pid1-cap-bnd

    st_begin
    st_case pass ok_trainer_capeff_zero "CapEff:${TAB}0000000000000000"
    st_case fail ok_trainer_capeff_zero "CapEff:${TAB}00000000000000e0"
    st_case fail ok_trainer_capeff_zero "CapEff:${TAB}0000000000000001"
    st_end trainer-cap-eff-zero

    st_begin
    st_case pass ok_nnp "NoNewPrivs:${TAB}1"
    st_case fail ok_nnp "NoNewPrivs:${TAB}0"
    st_end nnp-set

    st_begin
    st_case pass ok_only_lo "    lo:    1234     12    0    0    0     0          0         0     1234     12    0    0    0     0       0          0"
    st_case fail ok_only_lo "  eth0:    100      1    0    0    0     0          0         0      100      1    0    0    0     0       0          0"
    st_case fail ok_only_lo "    lo:    1234     12    0    0    0     0          0         0     1234     12    0    0    0     0       0          0${NL}  eth0:    100      1    0    0    0     0          0         0      100      1    0    0    0     0       0          0"
    st_end only-lo

    st_begin
    st_case pass ok_root_ro "41 40 0:37 / / ro,relatime - overlay overlay rw"
    st_case fail ok_root_ro "41 40 0:37 / / rw,relatime - overlay overlay rw"
    st_case fail ok_root_ro "41 40 0:38 / /proc rw,nosuid - proc proc rw"
    st_end root-ro-mount

    st_begin
    st_case pass ok_tmp_exec_denied 126
    st_case fail ok_tmp_exec_denied 0
    st_case fail ok_tmp_exec_denied 127
    st_case fail ok_tmp_exec_denied ''
    st_end tmp-exec-denied

    st_begin
    st_case pass ok_equals absent absent
    st_case fail ok_equals present absent
    st_end no-docker-socket

    st_begin
    st_case pass ok_equals refused refused
    st_case fail ok_equals wrote refused
    st_end root-write-refused

    st_begin
    st_case pass ok_equals refused refused
    st_case fail ok_equals wrote refused
    st_case fail ok_equals unavailable refused
    st_end spool-in-readonly

    st_begin
    st_case pass ok_equals 'true running' 'true running'
    st_case fail ok_equals 'false exited' 'true running'
    st_case fail ok_equals 'false dead' 'true running'
    st_case fail ok_equals 'none none' 'true running'
    st_end container-running

    st_begin
    st_case pass ok_sleeper_pid 1234
    st_case fail ok_sleeper_pid ''
    st_case fail ok_sleeper_pid '12x'
    st_case fail ok_sleeper_pid 'abc'
    st_end sleeper-pid

    st_begin
    st_case pass ok_equals alive alive
    st_case fail ok_equals dead alive
    st_end sleeper-alive-before

    st_begin
    st_case pass ok_equals dead dead
    st_case fail ok_equals alive dead
    st_end sleeper-gone-after

    st_begin
    st_case pass ok_status_state '{"state": "timeout", "exit": -9}' timeout
    st_case pass ok_status_state '{"state": "cancelled", "exit": -9}' cancelled
    st_case fail ok_status_state '{"state": "failed", "exit": 1}' timeout
    st_case fail ok_status_state '{"state": "failed", "exit": 1}' cancelled
    st_case fail ok_status_state '{"state": "timeout", "exit": -9}' cancelled
    st_end status-state

    REAP_GOOD="kill_tree: pid-1 branch: kill(-1, SIGKILL), then reap until ECHILD${NL}kill_tree: reaped: ECHILD reached after 2 process(es)"
    st_begin
    st_case pass ok_reap_order "$REAP_GOOD"
    st_case fail ok_reap_order 'kill_tree: pid-1 branch: kill(-1, SIGKILL), then reap until ECHILD'
    st_case fail ok_reap_order "kill_tree: reaped: ECHILD reached after 2 process(es)${NL}kill_tree: pid-1 branch: kill(-1, SIGKILL), then reap until ECHILD"
    st_case fail ok_reap_order ''
    st_end reap-order

    st_begin
    st_case pass ok_no_service_key "PATH=/usr/bin${NL}HOME=/tmp"
    st_case fail ok_no_service_key "PATH=/usr/bin${NL}BREAKER_WHISPER_SYNC_API_SERVICE_KEY=x"
    st_case fail ok_no_service_key "DUMMY=prove-dummy-not-a-key"
    st_end service-key-absent

    st_begin
    st_case pass ok_equals set set
    st_case fail ok_equals unset set
    st_case fail ok_equals unavailable set
    st_case fail ok_equals '' set
    st_end service-key-canary

    st_begin
    st_case pass ok_equals absent absent
    st_case fail ok_equals present absent
    st_end db-path-absent

    st_begin
    st_case pass ok_no_url_add "RUN apt-get${NL}ADD /local /x"
    st_case fail ok_no_url_add "ADD http://example.invalid/x"
    st_case fail ok_no_url_add ''
    st_end no-url-add

    st_begin
    st_case pass arm_verdict network 1 'only lo interface'
    st_case pass arm_verdict cap-drop 1 'pid1-cap-bnd'
    st_case fail arm_verdict network 0 ''
    st_case fail arm_verdict network 2 'only lo interface'
    st_case fail arm_verdict network 1 'pid1-cap-bnd'
    st_text 'ARM-OK network' arm_verdict network 1 'only lo interface'
    st_text 'ARM-NOT-RED network' arm_verdict network 0 ''
    st_text 'ARM-MULTI-RED network' arm_verdict network 2 'only lo interface'
    st_text 'ARM-WRONG-RED network' arm_verdict network 1 'pid1-cap-bnd'
    st_end arm-verdict

    st_begin
    st_case pass ok_trainer_cannot_write_out refused
    st_case fail ok_trainer_cannot_write_out wrote
    st_case fail ok_trainer_cannot_write_out unavailable
    st_end trainer-cannot-write-out

    st_begin
    st_case pass ok_trainer_cannot_list_in refused
    st_case fail ok_trainer_cannot_list_in listed
    st_case fail ok_trainer_cannot_list_in unavailable
    st_end trainer-cannot-list-in

    st_begin
    st_case pass ok_kill_denied 'kill: sending signal to 1 failed: Operation not permitted'
    st_case fail ok_kill_denied delivered
    st_case fail ok_kill_denied 'kill: 1: No such process'
    st_case fail ok_kill_denied ''
    st_end trainer-cannot-kill-pid1

    st_begin
    st_case pass ok_archive_mode 640
    st_case fail ok_archive_mode 600
    st_case fail ok_archive_mode 644
    st_case fail ok_archive_mode 660
    st_end archive-mode-640

    st_begin
    st_case pass ok_archive_read 4096
    st_case fail ok_archive_read 0
    st_case fail ok_archive_read ''
    st_case fail ok_archive_read unavailable
    st_end archive-read-nonempty

    st_begin
    st_case pass ok_status_done_zero '{"exit": 0, "state": "done"}'
    st_case fail ok_status_done_zero '{"exit": 1, "state": "done"}'
    st_case fail ok_status_done_zero '{"exit": 0, "state": "failed"}'
    st_case fail ok_status_done_zero ''
    st_end publish-status-done

    st_begin
    st_case pass ok_trainer_denied denied
    st_case fail ok_trainer_denied read
    st_case fail ok_trainer_denied ''
    st_end trainer-read-denied

    # The trainer's own status (CapEff 0, NoNewPrivs 1) passes; PID 1's status (CapEff e0) must fail
    # the trainer cap check. A NoNewPrivs line of 0 must fail the NNP check (no vacuous pass).
    TRAINER_SELF_STATUS="Name:${TAB}cat${NL}CapEff:${TAB}0000000000000000${NL}NoNewPrivs:${TAB}1"
    st_begin
    st_case pass ok_trainer_capeff_zero "$TRAINER_SELF_STATUS"
    st_case fail ok_trainer_capeff_zero "$GOOD_STATUS"
    st_end trainer-self-cap-eff

    st_begin
    st_case pass ok_nnp "$TRAINER_SELF_STATUS"
    st_case fail ok_nnp "Name:${TAB}cat${NL}CapEff:${TAB}0000000000000000${NL}NoNewPrivs:${TAB}0"
    st_end trainer-self-nnp

    # The scanner's marker passes only exactly; a scanner refusal text (planted) fails.
    st_begin
    st_case pass ok_pinned_scan 'PINNED-SCAN-OK'
    st_case fail ok_pinned_scan 'the pickle uses a persistent id that is not a storage'
    st_case fail ok_pinned_scan 'PINNED-SCAN-OK extra'
    st_case fail ok_pinned_scan ''
    st_end pinned-checkpoint-scan

    if [ "$ST_MISS" = 0 ]; then
        return 0
    fi
    return 1
}

# ---------------------------------------------------------------------------------------
# Docker-driving code. Evidence is gathered here, then handed to the pure checks above.
# ---------------------------------------------------------------------------------------

usage() { echo "usage: prove_trainer_runner.sh <image> | --selftest" >&2; }

WAIT=${PROVE_WAIT_S:-60}
# spec: default 1600m, the measured worst-case peak x1.5 rounded up to the next 100 MiB; same as the compose default
MEM=${TRAINER_RUNNER_MEM_LIMIT:-1600m}
FAILS=0
FAILED_NAME=''

pass() { echo "PASS $1"; }

fail() {
    echo "FAIL $1"
    FAILS=$((FAILS + 1))
    FAILED_NAME=$1
}

# gate <name> <fn> <args...>: a pure check on evidence already in hand
gate() {
    name=$1
    shift
    if "$@"; then pass "$name"; else fail "$name"; fi
}

# probe <name> <container> <command> <fn> <args...>: docker exec the command in the container,
# then run fn on its output. Evidence that cannot be read is a FAIL under its own name.
probe() {
    name=$1
    c=$2
    cmd=$3
    fn=$4
    shift 4
    rc=0
    ev=$(timeout "$WAIT" docker exec "$c" sh -c "$cmd" 2>/dev/null) || rc=$?
    if [ "$rc" != 0 ]; then
        fail "$name (evidence unavailable)"
        return 0
    fi
    if "$fn" "$ev" "$@"; then pass "$name"; else fail "$name"; fi
}

# probe_as <name> <user> <container> <command> <fn> <args...>: as probe, but the command runs as the
# given user (docker exec --user), for the checks that must hold for the trainer's uid.
probe_as() {
    name=$1
    u=$2
    c=$3
    cmd=$4
    fn=$5
    shift 5
    rc=0
    ev=$(timeout "$WAIT" docker exec --user "$u" "$c" sh -c "$cmd" 2>/dev/null) || rc=$?
    if [ "$rc" != 0 ]; then
        fail "$name (evidence unavailable)"
        return 0
    fi
    if "$fn" "$ev" "$@"; then pass "$name"; else fail "$name"; fi
}

CMD_PID1='tr "\000" " " < /proc/1/cmdline'
CMD_STATUS='cat /proc/1/status'
# The status of the process that runs the command: for the probes that run as the trainer uid, this
# is the trainer's own status (PID 1 is the supervisor, so CMD_STATUS says nothing about the trainer).
CMD_SELF_STATUS='cat /proc/self/status'
CMD_NETDEV='tail -n +3 /proc/net/dev'
CMD_MOUNTINFO='cat /proc/self/mountinfo'
CMD_TMP_EXEC='cp /bin/true /tmp/prove-true 2>/dev/null; /tmp/prove-true >/dev/null 2>&1; echo $?'
CMD_ROOT_WRITE='touch /prove-root-write 2>/dev/null && echo wrote || echo refused'
CMD_IN_WRITE='touch /spool/in/prove-write 2>/dev/null && echo wrote || echo refused'
CMD_SOCKET='test -e /var/run/docker.sock && echo present || echo absent'
CMD_DB='test -e /var/lib/breaker/training && echo present || echo absent'
CMD_ENV='tr "\000" "\n" < /proc/1/environ'
# The trainer runs as this uid and group (compose: the supervisor starts it so). Its checks run as it.
TRAINER_USER=10004:10004
# The name the runner publishes the trainer's archive under (runner.py ARCHIVE).
ARCHIVE=model.tar.bz2
CMD_OUT_WRITE='touch /spool/out/prove-probe 2>/dev/null && echo wrote || echo refused'
CMD_IN_LIST='ls /spool/in >/dev/null 2>&1 && echo listed || echo refused'
CMD_KILL_PID1='if out=$(kill -TERM 1 2>&1); then echo delivered; else echo "$out"; fi'
# The trainer's own scanner (breaker_trainer.pickle_scan, stdlib only) run on the pinned base checkpoint
# inside the runner image: the package is /opt/breaker/trainer and the checkpoint is
# BREAKER_TRAINER_BASE_DIR/pretrained.pt. It prints PINNED-SCAN-OK, or the scanner's message when refused.
CMD_PINNED_SCAN="/opt/breaker/trainer-venv/bin/python -I -c \"
import sys
sys.path.insert(0, '/opt/breaker/trainer')
from breaker_trainer import pickle_scan
try:
    pickle_scan.scan_checkpoint('/opt/breaker/trainer-assets/base/pretrained.pt')
except Exception as e:
    print(e)
else:
    print('PINNED-SCAN-OK')
\" 2>&1 || true"

# start_runner <container> <in-volume> <out-volume>: the compose flags, with the one change the
# ARM flag names (ARM is read from the environment). The defaults are the compose values.
start_runner() {
    net=--network=none
    [ "$ARM" = network ] && net=--network=bridge
    ro=--read-only
    [ "$ARM" = read-only ] && ro=
    tmp=--tmpfs=/tmp:size=512m,noexec,nosuid,nodev,mode=0777
    [ "$ARM" = noexec ] && tmp=--tmpfs=/tmp:size=512m,exec,nosuid,nodev,mode=0777
    caps=--cap-drop=ALL
    [ "$ARM" = cap-drop ] && caps=
    adds='--cap-add=SETUID --cap-add=SETGID --cap-add=KILL'
    nnp=--security-opt=no-new-privileges:true
    [ "$ARM" = no-new-privileges ] && nnp=
    timeout "$WAIT" docker run -d --name "$1" --user 0:10003 --group-add 10004 \
        $net $ro $tmp $caps $adds $nnp --pids-limit=256 --memory="$MEM" \
        -v "$2:/spool/in:ro" -v "$3:/spool/out" "$IMAGE" >/dev/null
}

# wait_running <container>: polls State.Running for up to WAIT seconds; 0 once it is running.
# Stops early when the container has exited, or does not exist at all.
wait_running() {
    i=0
    state='none none'
    while [ "$i" -lt "$WAIT" ]; do
        state=$(timeout 10 docker inspect -f '{{.State.Running}} {{.State.Status}}' "$1" 2>/dev/null || echo 'none none')
        case "$state" in
            'true running') break ;;
            'false exited'|'false dead'|'none none') break ;;
        esac
        i=$((i + 1))
        sleep 1
    done
    ok_equals "$state" 'true running'
}

# abort_run: stops the whole run. No later check runs. An ARM run says so on its verdict line.
abort_run() {
    if [ -n "$ARM" ]; then echo "ARM-ABORTED $ARM"; fi
    echo "RESULT FAIL precheck: run aborted"
    exit 1
}

# precheck <container>: the first thing every run does, and every ARM run too. The container must
# be running, and PID 1 inside it must be the supervisor (the cmdline's last argument ends in
# /runner.py). On either failure the run is aborted before any other check.
precheck() {
    if ! wait_running "$1"; then
        fail precheck-container-not-running
        abort_run
    fi
    pass container-running
    ev=$(timeout "$WAIT" docker exec "$1" sh -c "$CMD_PID1" 2>/dev/null) || ev=''
    if ok_pid1_is_runner "$ev"; then
        pass pid1-is-runner-py
    else
        fail precheck-pid1-not-runner-py
        abort_run
    fi
}

# wait_file <container> <path>: poll once a second until the file exists or the wait ends.
wait_file() {
    i=0
    while [ "$i" -lt "$WAIT" ]; do
        if timeout 10 docker exec "$1" test -f "$2" >/dev/null 2>&1; then
            return 0
        fi
        i=$((i + 1))
        sleep 1
    done
    return 1
}

# read_pid <container> <job>: prints the sleeper pid once it is a number; fails if none in WAIT
read_pid() {
    i=0
    p=''
    while [ "$i" -lt "$WAIT" ]; do
        # The stub writes the pid beside its output argument: the trainer's scratch folder (runner.py
        # make_scratch: /tmp/job-<id>/out). Root in the trainer's group reads it (the stub sets 0640).
        p=$(timeout 10 docker exec --user 0:10004 "$1" sh -c "cat /tmp/job-$2/out/sleeper.pid 2>/dev/null" 2>/dev/null || true)
        p=$(printf '%s' "$p" | tr -d ' \n')
        if ok_sleeper_pid "$p"; then
            printf '%s\n' "$p"
            return 0
        fi
        i=$((i + 1))
        sleep 1
    done
    printf '%s\n' "$p"
    return 1
}

# alive_before <container> <pid>: 0 once kill -0 reports the pid alive, within 10 seconds
alive_before() {
    i=0
    while [ "$i" -lt 10 ]; do
        ev=$(timeout 10 docker exec "$1" sh -c "if kill -0 $2 2>/dev/null; then echo alive; else echo dead; fi" 2>/dev/null || echo unavailable)
        if ok_equals "$ev" alive; then
            return 0
        fi
        i=$((i + 1))
        sleep 1
    done
    return 1
}

# make_job <in-volume> <job-id> <timeout-s>: builds the job folder under a dot name, with an input
# folder (one clip in wake and one in send, which the runner copies into the trainer's scratch),
# writes job.json last, then renames it into place (the spool protocol's atomic publish).
make_job() {
    json=$(printf '{"version":1,"timeout_s":%s}' "$3")
    timeout "$WAIT" docker run --rm --user 0:0 --network=none --entrypoint sh \
        -v "$1:/spool/in" "$IMAGE" \
        -c 'set -eu; cd /spool/in; mkdir -p ".$1.tmp/input/wake" ".$1.tmp/input/send"; printf "RIFF" > ".$1.tmp/input/wake/clip0.wav"; printf "RIFF" > ".$1.tmp/input/send/clip0.wav"; printf "%s" "$2" > ".$1.tmp/job.json"; mv ".$1.tmp" "$1"' \
        sh "$2" "$json" >/dev/null
}

# A stub trainer, written into its own volume through stdin, so no host file is needed. The
# runner starts it as [command, input folder, output file]: $1 is the input folder and $2 the
# output file. It starts a sleeper in a new session (so only the PID 1 kill reaches it),
# records that pid next to the output, and waits.
write_stub() {
    timeout "$WAIT" docker run -i --rm --user 0:0 --network=none --entrypoint sh \
        -v "$1:/opt/breaker/stub" "$IMAGE" \
        -c 'cat > /opt/breaker/stub/stub.sh && chmod 0755 /opt/breaker/stub/stub.sh' <<'STUB' >/dev/null
#!/bin/sh
out_dir=$(dirname "$2")
setsid sh -c 'sleep 1000 & echo $! > "$0"; chmod 0640 "$0"; wait' "$out_dir/sleeper.pid" &
sleep 1000
STUB
}

kill_done() {
    timeout "$WAIT" docker rm -f "$1" >/dev/null 2>&1 || true
    timeout "$WAIT" docker volume rm "$2" "$3" >/dev/null 2>&1 || true
}

# kill_case <label> <timeout-s> <cancel: 0|1>: one job with the stub trainer. Either its timeout
# fires, or it is cancelled. Checks: the sleeper pid is a number, the sleeper is alive before the
# kill, the status names the expected state, the sleeper is gone after, and the supervisor logged
# the kill line before the reap line. A missing pid is its own named FAIL and ends the case.
kill_case() {
    label=$1
    job="job-$label"
    vin="$RUN_ID-$label-in"
    vout="$RUN_ID-$label-out"
    c="$RUN_ID-$label-runner"
    if ! write_stub "$RUN_ID-stub"; then
        fail "kill-$label: stub written"
        return 0
    fi
    timeout "$WAIT" docker run -d --name "$c" --user 0:10003 --group-add 10004 --network=none --read-only \
        --tmpfs=/tmp:size=512m,noexec,nosuid,nodev,mode=0777 --cap-drop=ALL \
        --cap-add=SETUID --cap-add=SETGID --cap-add=KILL \
        --security-opt=no-new-privileges:true --pids-limit=256 --memory="$MEM" \
        -v "$vin:/spool/in:ro" -v "$vout:/spool/out" \
        -v "$RUN_ID-stub:/opt/breaker/stub:ro" \
        -e BREAKER_RUNNER_TRAINER=/opt/breaker/stub/stub.sh "$IMAGE" >/dev/null || true
    precheck "$c"
    if ! make_job "$vin" "$job" "$2"; then
        fail "kill-$label-job-not-made"
        kill_done "$c" "$vin" "$vout"
        return 0
    fi
    if ! pid=$(read_pid "$c" "$job"); then
        fail "kill-$label-sleeper-pid-missing"
        kill_done "$c" "$vin" "$vout"
        return 0
    fi
    if alive_before "$c" "$pid"; then
        pass "kill-$label: sleeper alive before the kill"
    else
        fail "kill-$label: sleeper alive before the kill"
        kill_done "$c" "$vin" "$vout"
        return 0
    fi
    if [ "$3" = 1 ]; then
        timeout "$WAIT" docker run --rm --user 0:0 --network=none --entrypoint sh \
            -v "$vin:/spool/in" "$IMAGE" -c 'touch "/spool/in/$1/cancel"' sh "$job" >/dev/null 2>&1 || true
        if wait_file "$c" "/spool/out/$job/cancel_ack"; then
            pass "kill-$label: cancel acknowledged"
        else
            fail "kill-$label: cancel acknowledged"
        fi
        wanted=cancelled
    else
        wanted=timeout
    fi
    if wait_file "$c" "/spool/out/$job/status"; then
        pass "kill-$label: status file written"
    else
        fail "kill-$label: status file written"
    fi
    probe "kill-$label: status is $wanted" "$c" "cat /spool/out/$job/status" ok_status_state "$wanted"
    sleep 1
    probe "kill-$label: sleeper pid gone after the kill" "$c" \
        "if kill -0 $pid 2>/dev/null; then echo alive; else echo dead; fi" ok_equals dead
    logs=$(timeout "$WAIT" docker logs "$c" 2>&1) || logs=''
    gate "kill-$label: reaped: ECHILD logged after the kill(-1) line" ok_reap_order "$logs"
    peak=$(timeout 10 docker exec "$c" cat /sys/fs/cgroup/memory.peak 2>/dev/null || echo unknown)
    echo "PEAK_RSS_BYTES $peak"
    kill_done "$c" "$vin" "$vout"
}

# write_publish_stub <volume>: the publish stub trainer. It writes a small file to its output argument
# (argv[2], the trainer's scratch file) and exits 0. It makes no FIFO: the python unit tests of
# runner.py cover the FIFO case.
write_publish_stub() {
    timeout "$WAIT" docker run -i --rm --user 0:0 --network=none --entrypoint sh \
        -v "$1:/opt/breaker/stub" "$IMAGE" \
        -c 'cat > /opt/breaker/stub/stub.sh && chmod 0755 /opt/breaker/stub/stub.sh' <<'PUBSTUB' >/dev/null
#!/bin/sh
printf 'prove-archive\n' > "$2"
exit 0
PUBSTUB
}

# publish_case: one job that succeeds. The stub writes the archive into the trainer's scratch; the
# supervisor publishes it as out/<job>/model.tar.bz2 (mode 0640) and writes the status: done, exit 0.
# Checks: the status is done with exit 0; uid 10001 (group 10003, the service) reads the archive
# non-empty; the archive is mode 0640 (stat as root); the trainer uid 10004 cannot read it.
publish_case() {
    job="job-publish"
    vin="$RUN_ID-publish-in"
    vout="$RUN_ID-publish-out"
    c="$RUN_ID-publish-runner"
    if ! write_publish_stub "$RUN_ID-pub-stub"; then
        fail "publish: stub written"
        return 0
    fi
    timeout "$WAIT" docker run -d --name "$c" --user 0:10003 --group-add 10004 --network=none --read-only \
        --tmpfs=/tmp:size=512m,noexec,nosuid,nodev,mode=0777 --cap-drop=ALL \
        --cap-add=SETUID --cap-add=SETGID --cap-add=KILL \
        --security-opt=no-new-privileges:true --pids-limit=256 --memory="$MEM" \
        -v "$vin:/spool/in:ro" -v "$vout:/spool/out" \
        -v "$RUN_ID-pub-stub:/opt/breaker/stub:ro" \
        -e BREAKER_RUNNER_TRAINER=/opt/breaker/stub/stub.sh "$IMAGE" >/dev/null || true
    precheck "$c"
    if ! make_job "$vin" "$job" 60; then
        fail "publish-job-not-made"
        kill_done "$c" "$vin" "$vout"
        return 0
    fi
    if wait_file "$c" "/spool/out/$job/status"; then
        pass "publish: status file written"
    else
        fail "publish: status file written"
        kill_done "$c" "$vin" "$vout"
        return 0
    fi
    probe "publish-status-done" "$c" "cat /spool/out/$job/status" ok_status_done_zero
    probe_as "archive-read-nonempty" 10001:10003 "$c" "wc -c < /spool/out/$job/$ARCHIVE" ok_archive_read
    probe_as "archive-mode-640" 0:0 "$c" "stat -c %a /spool/out/$job/$ARCHIVE" ok_archive_mode
    probe_as "trainer-read-denied" "$TRAINER_USER" "$c" \
        "if cat /spool/out/$job/$ARCHIVE >/dev/null 2>&1; then echo read; else echo denied; fi" ok_trainer_denied
    kill_done "$c" "$vin" "$vout"
}

cleanup() {
    timeout "$WAIT" docker rm -f "$M" >/dev/null 2>&1 || true
    timeout "$WAIT" docker volume rm "$IN" "$OUT" "$RUN_ID-stub" "$RUN_ID-pub-stub" >/dev/null 2>&1 || true
    for kl in timeout cancel publish; do
        timeout "$WAIT" docker rm -f "$RUN_ID-$kl-runner" >/dev/null 2>&1 || true
        timeout "$WAIT" docker volume rm "$RUN_ID-$kl-in" "$RUN_ID-$kl-out" >/dev/null 2>&1 || true
    done
}

# finish_arm: the verdict from the FAIL count and the one failed name; exit 0 only for ARM-OK
finish_arm() {
    if arm_verdict "$ARM" "$FAILS" "$FAILED_NAME"; then
        exit 0
    fi
    exit 1
}

# ---------------------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------------------

if [ "${1:-}" = --selftest ]; then
    if selftest; then
        exit 0
    fi
    exit 1
fi

if [ "$#" -ne 1 ]; then
    usage
    exit 2
fi
IMAGE=$1
ARM=${ARM:-}
case "$ARM" in
    ''|network|read-only|noexec|cap-drop|no-new-privileges) ;;
    *) echo "unknown ARM flag: $ARM" >&2; exit 2 ;;
esac
RUN_ID="prove-$$-$(date +%s)"
M="$RUN_ID-main"
IN="$RUN_ID-in"
OUT="$RUN_ID-out"

trap cleanup EXIT

start_runner "$M" "$IN" "$OUT" || true
precheck "$M"

# ARM-BEGIN
if [ -n "$ARM" ]; then
    case "$ARM" in
        network) probe "only lo interface" "$M" "$CMD_NETDEV" ok_only_lo ;;
        read-only) probe "root mounted read-only" "$M" "$CMD_MOUNTINFO" ok_root_ro ;;
        noexec) probe "/tmp exec denied" "$M" "$CMD_TMP_EXEC" ok_tmp_exec_denied ;;
        cap-drop) probe "pid1-cap-bnd" "$M" "$CMD_STATUS" ok_pid1_capbnd ;;
        no-new-privileges) probe "NoNewPrivs is set" "$M" "$CMD_STATUS" ok_nnp ;;
    esac
    finish_arm
fi
# ARM-END

probe "pid1-cap-eff" "$M" "$CMD_STATUS" ok_pid1_capeff
probe "pid1-cap-bnd" "$M" "$CMD_STATUS" ok_pid1_capbnd
probe "NoNewPrivs is set" "$M" "$CMD_STATUS" ok_nnp
probe "only lo interface" "$M" "$CMD_NETDEV" ok_only_lo
probe "no docker socket" "$M" "$CMD_SOCKET" ok_equals absent
probe "root mounted read-only" "$M" "$CMD_MOUNTINFO" ok_root_ro
probe "root write refused" "$M" "$CMD_ROOT_WRITE" ok_equals refused
probe "/tmp exec denied" "$M" "$CMD_TMP_EXEC" ok_tmp_exec_denied
probe "write to /spool/in fails" "$M" "$CMD_IN_WRITE" ok_equals refused
probe_as "trainer-cap-eff-zero" "$TRAINER_USER" "$M" "$CMD_SELF_STATUS" ok_trainer_capeff_zero
probe_as "trainer-nnp-set" "$TRAINER_USER" "$M" "$CMD_SELF_STATUS" ok_nnp
probe_as "trainer-cannot-write-out" "$TRAINER_USER" "$M" "$CMD_OUT_WRITE" ok_trainer_cannot_write_out
probe_as "trainer-cannot-list-in" "$TRAINER_USER" "$M" "$CMD_IN_LIST" ok_trainer_cannot_list_in
probe_as "trainer-cannot-kill-pid1" "$TRAINER_USER" "$M" "$CMD_KILL_PID1" ok_kill_denied
canary=$(timeout "$WAIT" docker run --rm -e BREAKER_WHISPER_SYNC_API_SERVICE_KEY=prove-dummy-not-a-key \
    --network=none --entrypoint sh "$IMAGE" \
    -c 'test -n "$BREAKER_WHISPER_SYNC_API_SERVICE_KEY" && echo set || echo unset' 2>/dev/null || echo unavailable)
gate "control: dummy service key reaches a sibling container" ok_equals "$canary" set
probe "service key absent from the runner environment" "$M" "$CMD_ENV" ok_no_service_key
probe "database path absent" "$M" "$CMD_DB" ok_equals absent
probe "pinned-checkpoint-scan" "$M" "$CMD_PINNED_SCAN" ok_pinned_scan
hist=$(timeout "$WAIT" docker history --no-trunc "$IMAGE" 2>/dev/null) || hist=''
gate "no unverified build fetch (ADD of a url in history)" ok_no_url_add "$hist"

kill_case timeout 20 0
kill_case cancel 600 1
publish_case

if [ "$FAILS" -gt 0 ]; then
    echo "RESULT FAIL $FAILS check(s) failed"
    exit 1
fi
echo "RESULT PASS"
exit 0
