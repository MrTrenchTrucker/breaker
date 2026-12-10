#!/bin/sh
# prove_training_e2e.sh: one end-to-end run on the built images. The training service stages a
# real job, the trainer runner trains it, and the service checks the archive and serves it.
#
# Usage:
#   prove_training_e2e.sh <service-image> <runner-image>   run the proof (needs docker)
#   prove_training_e2e.sh --selftest                        run the pure checks on planted
#                                                           evidence (no docker, no network)
#
# Output: one PASS <check> or FAIL <check> line per check, then RESULT PASS or RESULT FAIL.
# Exit status 0 only for RESULT PASS.
#
# Isolation: one private network made with --internal (no route out), no host port, no docker
# socket, no privileged container, no host network. The service key reaches the service only as a
# key file (BREAKER_TRAINING_SYNC_API_SERVICE_KEY_FILE) in a read-only volume. Every object the
# script makes carries this run's id; cleanup removes only those objects, also on failure.
#
# Gates after the health gate: the service /tmp is mounted noexec and holds no native library (the
# SQLite library is loaded from the image, never unpacked into /tmp). Then two negative controls, run
# after the passing run: each starts the same image with one wrong JVM option (a library path, a
# library name). Each must refuse to start: its health route must not answer 200 within 20 s, it must
# not be running, its exit code must be non-zero, and its log must name the loader's failure. The
# first matching log line is printed as CAUSE, so the cause is visible in the output.
#
# Environment: E2E_WAIT_S (default 900) bounds the wait for the job; E2E_CALL_S (default 60) bounds
# one docker call; E2E_STEP_S (default 60) bounds the wait for a service to answer;
# TRAINER_RUNNER_MEM_LIMIT (default 1600m) as in docker-compose.yml.
set -eu
set -f

# ---------------------------------------------------------------------------------------
# Fixed values. The user token and the service key are dummies for this run only.
# ---------------------------------------------------------------------------------------

E2E_TOKEN=e2e-user-session-token-fixed-0001
PORT=8080
CALL_S=${E2E_CALL_S:-60}
STEP_S=${E2E_STEP_S:-60}
WAIT_S=${E2E_WAIT_S:-900}
MEM=${TRAINER_RUNNER_MEM_LIMIT:-1600m}
# The loader's own failure text, as the SQLite loader prints it on a real run ("Caused by:
# org.sqlite.NativeLibraryNotFoundException: No native library found ..."). The generic wrapper line
# ("java.sql.SQLException: Error opening connection") is left out on purpose: the service prints it for
# any database-open failure, so it does not show the native library was the cause.
LOADER_ERR='NativeLibraryNotFoundException|No native library found'
FAILS=0
RUN_ID=''
SVC_IMAGE=''
RUNNER_IMAGE=''
KEY=''

# The four model files of the phone's user-keyword layout (ArchiveCheck.kt:50-54).
# The kind wire words are wake and send (openapi.yaml:4284-4285).

# Checks a model archive on its stdin. Runs under the runner image's stdlib python (-I). Prints
# SIZE, SHA256, BZ2TAR OK|BAD and LAYOUT OK|BAD. The layout rule is ArchiveCheck.kt:126-127 and
# :147 (one folder deep, one top folder, each model file once).
PY_CHECK='import hashlib, io, sys, tarfile
data = sys.stdin.buffer.read()
print("SIZE " + str(len(data)))
print("SHA256 " + hashlib.sha256(data).hexdigest())
try:
    tf = tarfile.open(fileobj=io.BytesIO(data), mode="r:bz2")
    members = tf.getmembers()
    tf.close()
except Exception:
    print("BZ2TAR BAD")
    sys.exit(0)
print("BZ2TAR OK")
need = ["encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx", "decoder-epoch-12-avg-2-chunk-16-left-64.onnx", "joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx", "tokens.txt"]
tops = set()
found = []
for m in members:
    name = m.name[2:] if m.name.startswith("./") else m.name
    if m.isdir():
        name = name.rstrip("/")
    parts = name.split("/")
    tops.add(parts[0])
    if m.isfile() and len(parts) == 2 and parts[1] in need:
        found.append(parts[1])
missing = [n for n in need if found.count(n) != 1]
if len(tops) != 1 or missing:
    print("LAYOUT BAD " + str(sorted(tops)) + " missing-or-repeated " + str(missing))
else:
    print("LAYOUT OK")'

# Generates one 0.5 s, 16 kHz mono 16-bit PCM WAV tone on stdout (stdlib wave module). The
# argument is the tone frequency in Hz. The sample format is the one the phone records.
WAV_SRC='import io, math, struct, sys, wave
freq = float(sys.argv[1])
rate = 16000
buf = io.BytesIO()
w = wave.open(buf, "wb")
w.setnchannels(1)
w.setsampwidth(2)
w.setframerate(rate)
w.writeframes(b"".join(struct.pack("<h", int(8000 * math.sin(2 * math.pi * freq * i / rate))) for i in range(rate // 2)))
w.close()
sys.stdout.buffer.write(buf.getvalue())'

# The token stub: the sync-api token check, answering only the shape the service's client uses.
# Path and method: TokenCheck.kt:62-64 (POST to /internal/v1/token/use or /peek, no body).
# Headers read: TokenCheck.kt:84-85 (X-Service-Key, X-Presented-Token).
# 200 body: ServiceCheckRoutes.kt:48 (account_id, kind, role; the box_pubkey member is left out,
#   the client does not read it: TokenCheck.kt:96-97).
# 401 body: ServiceCheckRoutes.kt:42 and :54-56 (not_live).
# 403 body: ServiceCheckRoutes.kt:87-89 (bad_service_key), checked before the token.
# argv: 1 = key file path, 2 = the one fixed test token. The key file is read once at start.
STUB_SRC='import http.server, sys
key_path = sys.argv[1]
token = sys.argv[2]
with open(key_path) as f:
    key = f.read().strip()
class Handler(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def reply(self, status, body):
        data = body.encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)
    def do_POST(self):
        length = int(self.headers.get("Content-Length") or 0)
        if length:
            self.rfile.read(length)
        if self.path not in ("/internal/v1/token/use", "/internal/v1/token/peek"):
            return self.reply(404, "{\"error\":\"not_found\"}")
        if self.headers.get("X-Service-Key") != key:
            return self.reply(403, "{\"error\":\"bad_service_key\"}")
        if self.headers.get("X-Presented-Token") == token:
            return self.reply(200, "{\"account_id\":4242,\"kind\":\"session\",\"role\":\"user\"}")
        return self.reply(401, "{\"error\":\"not_live\"}")
    def log_message(self, fmt, *args):
        pass
http.server.ThreadingHTTPServer(("0.0.0.0", 8080), Handler).serve_forever()'

# ---------------------------------------------------------------------------------------
# Pure checks: evidence in as arguments, exit status out (0 = PASS). Nothing here calls
# docker. --selftest runs these on planted evidence.
# ---------------------------------------------------------------------------------------

# ok_equals <evidence> <expected>
ok_equals() { [ "$1" = "$2" ]; }

# header_value <headers-text> <name>: the value of the named response header, CR removed; empty
# when the header is absent.
header_value() {
    printf '%s\n' "$1" | tr -d '\r' | grep -i "^$2:" | head -n 1 | sed 's/^[^:]*:[[:space:]]*//' || true
}

# line_of <prefix> <text>: the first line of the text that starts with the prefix.
line_of() {
    printf '%s\n' "$2" | grep "^$1" | head -n 1 || true
}

# ok_http_200 <status>: the service (or the stub) answered 200.
ok_http_200() { ok_equals "$1" 200; }

# ok_job_started <status>: 202 for a new job, 200 for one already running (openapi.yaml:3309-3326).
ok_job_started() { [ "$1" = 202 ] || [ "$1" = 200 ]; }

# ok_job_id <id>: 1 to 64 letters, digits, underscore and hyphen (openapi.yaml:3392).
ok_job_id() { printf '%s' "$1" | grep -Eq '^[A-Za-z0-9_-]{1,64}$'; }

# ok_key_shape <key>: exactly 43 characters of the URL-safe alphabet (ServiceKeyFileReader.kt:21, :87-88).
ok_key_shape() {
    [ "$(printf '%s' "$1" | wc -c | tr -d ' ')" -eq 43 ] && ! printf '%s' "$1" | grep -q '[^A-Za-z0-9_-]'
}

# ok_header_present <headers-text> <name>: the named header is there with a value.
ok_header_present() { [ -n "$(header_value "$1" "$2")" ]; }

# ok_sha <sha-of-body> <X-Model-Sha256 header>: equal, and the header is not empty.
ok_sha() { [ -n "$2" ] && ok_equals "$1" "$2"; }

# ok_size <size-of-body> <X-Model-Size-Bytes header>: equal, and the header is not empty.
ok_size() { [ -n "$2" ] && ok_equals "$1" "$2"; }

# ok_job_done <job status json>: the state is done, exactly (failed never passes). The service
# writes the state as "state":"done" (TrainingRoutes.kt:215-218).
ok_job_done() { printf '%s\n' "$1" | grep -Eq '"state": *"done"'; }

# ok_bzip2 <verdict line>: the archive opened as a bzip2 tar (the checker's verdict).
ok_bzip2() { ok_equals "$1" "BZ2TAR OK"; }

# ok_layout <verdict line>: the archive has the user-keyword layout (the checker's verdict).
ok_layout() { ok_equals "$1" "LAYOUT OK"; }

# ok_token_refused <status>: the stub answers 401 to a token it does not know (ServiceCheckRoutes.kt:42).
ok_token_refused() { ok_equals "$1" 401; }

# ok_key_refused <status>: the stub answers 403 to a wrong service key (ServiceCheckRoutes.kt:89).
ok_key_refused() { ok_equals "$1" 403; }

# ok_running <inspect text>: the container is running.
ok_running() { ok_equals "$1" true; }

# ok_tmp_noexec <mount line>: the /proc/mounts line of /tmp is a tmpfs, and noexec is one whole option
# of it (the type is the 3rd field, the comma-separated options the 4th; a substring does not count).
ok_tmp_noexec() { [ "$(printf '%s\n' "$1" | awk '{print $3}')" = tmpfs ] && printf '%s\n' "$1" | awk '{print $4}' | tr ',' '\n' | grep -qx noexec; }

# ok_tmp_has_no_native <listing>: no entry of the service /tmp listing starts with the sqlite-jdbc
# library name or contains a .so file.
ok_tmp_has_no_native() { ! printf '%s\n' "$1" | grep -Eq '^libsqlitejdbc|\.so'; }

# ok_start_failed <health code> <running flag> <exit code> <log text>: a negative control refused to
# start cleanly. Its health route did not answer 200, it is not running, its exit code is non-zero, and
# its log is not empty and holds the loader's failure (LOADER_ERR).
ok_start_failed() { [ "$1" != 200 ] && [ "$2" = false ] && printf '%s\n' "$3" | grep -Eq '^[1-9][0-9]*$' && [ -n "$4" ] && printf '%s\n' "$4" | grep -Eq "$LOADER_ERR"; }

# ---------------------------------------------------------------------------------------
# Selftest: each check on good evidence (must pass) and on planted bad evidence (must fail).
# A planted case prints SELFTEST-OK <name> only when the check fails on it.
# ---------------------------------------------------------------------------------------

ST_MISS=0
HDR_OK=$(printf 'HTTP/1.1 200 OK\r\nX-Model-Sha256: abc\r\nX-Model-Size-Bytes: 16044\r\n')
HDR_NO_SIZE=$(printf 'HTTP/1.1 200 OK\r\nX-Model-Sha256: abc\r\n')
# A control's log as the service prints it on a real run: the generic line, then the loader's cause.
NEG_GENERIC_LOG='Exception in thread "main" java.sql.SQLException: Error opening connection'
NEG_REAL_LOG=$(printf '%s\n%s' "$NEG_GENERIC_LOG" 'Caused by: org.sqlite.NativeLibraryNotFoundException: No native library found for os.name=Linux, os.arch=x86_64, paths=[/opt/breaker/training/native:/usr/java/packages/lib]')

# st_good <fn> <args...>: the check must pass.
st_good() {
    fn=$1
    shift
    if "$fn" "$@" >/dev/null 2>&1; then :; else
        ST_MISS=$((ST_MISS + 1))
        echo "SELFTEST-MISS good case failed: $fn $*"
    fi
}

# st_planted <name> <fn> <args...>: the check must fail; it prints SELFTEST-OK <name> when it does.
st_planted() {
    name=$1
    fn=$2
    shift 2
    if "$fn" "$@" >/dev/null 2>&1; then
        ST_MISS=$((ST_MISS + 1))
        echo "SELFTEST-MISS planted case passed: $name"
    else
        echo "SELFTEST-OK $name"
    fi
}

selftest() {
    ST_MISS=0

    st_good ok_sha abc abc
    st_planted planted-wrong-sha ok_sha abc abd

    st_good ok_size 16044 16044
    st_planted planted-wrong-size ok_size 16044 16045

    st_good ok_job_done '{"job_id":"j1","state":"done"}'
    st_planted planted-job-not-done ok_job_done '{"job_id":"j1","state":"failed","failure":"training_error"}'

    st_good ok_bzip2 'BZ2TAR OK'
    st_planted planted-body-not-bzip2 ok_bzip2 'BZ2TAR BAD'

    st_good ok_header_present "$HDR_OK" X-Model-Size-Bytes
    st_planted planted-missing-size-header ok_header_present "$HDR_NO_SIZE" X-Model-Size-Bytes

    st_good ok_token_refused 401
    st_planted planted-token-accepts-wrong-token ok_token_refused 200

    st_good ok_http_200 200
    st_planted planted-http-not-200 ok_http_200 404

    st_good ok_layout 'LAYOUT OK'
    st_planted planted-layout-bad ok_layout 'LAYOUT BAD [] missing-or-repeated []'

    st_good ok_key_refused 403
    st_planted planted-key-accepted ok_key_refused 401

    st_good ok_tmp_noexec 'tmpfs /tmp tmpfs rw,nosuid,nodev,noexec,relatime,size=262144k 0 0'
    st_planted planted-tmp-not-noexec ok_tmp_noexec 'tmpfs /tmp tmpfs rw,nosuid,nodev,relatime,size=262144k 0 0'
    st_planted planted-tmp-noexec-substring ok_tmp_noexec 'tmpfs /tmp tmpfs rw,noexec2 0 0'

    st_good ok_tmp_has_no_native 'work'
    st_planted planted-tmp-holds-native ok_tmp_has_no_native 'libsqlitejdbc-123.so'

    st_good ok_start_failed 000 false 1 'No native library found for os.name=Linux'
    st_good ok_start_failed 000 false 1 "$NEG_REAL_LOG"
    st_planted planted-neg-generic-open-error ok_start_failed 000 false 1 "$NEG_GENERIC_LOG"
    st_planted planted-neg-still-healthy ok_start_failed 200 true 1 'No native library found for os.name=Linux'
    st_planted planted-neg-running-no-health ok_start_failed 000 true 1 'No native library found for os.name=Linux'
    st_planted planted-neg-never-started ok_start_failed 000 false 125 ''
    st_planted planted-neg-other-failure ok_start_failed 000 false 1 'Address already in use'

    if [ "$ST_MISS" = 0 ]; then
        return 0
    fi
    return 1
}

# ---------------------------------------------------------------------------------------
# Docker-driving code. Every call into the stack is a docker exec; nothing is published.
# ---------------------------------------------------------------------------------------

usage() { echo "usage: prove_training_e2e.sh <service-image> <runner-image> | --selftest" >&2; }

pass() { echo "PASS $1"; }

fail() {
    echo "FAIL $1"
    FAILS=$((FAILS + 1))
}

# gate <name> <fn> <args...>: a pure check on evidence already in hand
gate() {
    name=$1
    shift
    if "$@"; then pass "$name"; else fail "$name"; fi
}

# finish: the final verdict; exit 0 only when no check failed.
finish() {
    if [ "$FAILS" -gt 0 ]; then
        echo "RESULT FAIL $FAILS check(s) failed"
        exit 1
    fi
    echo "RESULT PASS"
    exit 0
}

# stop_run <name>: a precondition failed; no later check can mean anything.
stop_run() {
    fail "$1"
    echo "RESULT FAIL precondition: $1; run stopped"
    exit 1
}

# svc <args...>: a command inside the service container (docker exec, no stdin).
svc() { timeout "$CALL_S" docker exec "$RUN_ID-svc" "$@"; }

# svc_in <args...>: a command inside the service container with its stdin passed through.
svc_in() { timeout "$CALL_S" docker exec -i "$RUN_ID-svc" "$@"; }

# gen_wav <frequency>: one WAV tone on stdout, made by the runner image's stdlib python.
gen_wav() {
    timeout "$CALL_S" docker run --rm --network none --user 10002:10003 --read-only \
        --cap-drop ALL --security-opt no-new-privileges:true \
        --entrypoint /opt/breaker/trainer-venv/bin/python "$RUNNER_IMAGE" -I -c "$WAV_SRC" "$1" 2>/dev/null
}

# api_status <method> <path>: one call to the service's API, from inside its container, with the
# test user's token (TrainingRoutes.kt:59-61 health; the Authorization Bearer header is read at
# TrainingRoutes.kt:180-185). The body is left at /tmp/resp and the headers at /tmp/hdr inside the
# service container. Prints the status code.
api_status() {
    svc sh -c 'curl -sS -X "$1" -H "Authorization: Bearer $2" -o /tmp/resp -D /tmp/hdr -w "%{http_code}" "http://127.0.0.1:$3$4" 2>/dev/null || true' \
        sh "$1" "$E2E_TOKEN" "$PORT" "$2" || true
}

# put_sample <kind> <sample-id> <frequency>: uploads one generated WAV. The route, the headers and
# the body: TrainingRoutes.kt:63-64 (PUT /v1/training/samples/{kind}/{sample_id}), the body is the
# WAV bytes (openapi.yaml:3133-3139, octet-stream, 1 to 131072 bytes; TrainingContract.kt:10). The
# 200 answer is the receipt (TrainingRoutes.kt:81). Prints the status code.
put_sample() {
    gen_wav "$3" | svc_in sh -c 'curl -sS -X PUT -H "Authorization: Bearer $1" -H "Content-Type: application/octet-stream" --data-binary @- -o /tmp/resp -w "%{http_code}" "http://127.0.0.1:$2/v1/training/samples/$3/$4" 2>/dev/null || true' \
        sh "$E2E_TOKEN" "$PORT" "$1" "$2" || true
}

# svc_health: the service answers its health route (TrainingRoutes.kt:59-61).
svc_health() {
    [ "$(svc sh -c 'curl -sS -o /dev/null -w "%{http_code}" "http://127.0.0.1:$1/health" 2>/dev/null || true' sh "$PORT")" = 200 ]
}

# stub_code <service-key> <token>: the stub's answer to one token check, from the service container
# (the same POST the client makes: TokenCheck.kt:84-88). Prints the status code.
stub_code() {
    svc sh -c 'curl -sS -o /dev/null -w "%{http_code}" -X POST -H "X-Service-Key: $1" -H "X-Presented-Token: $2" "http://$3:8080/internal/v1/token/use" 2>/dev/null || true' \
        sh "$1" "$2" "$RUN_ID-tokstub"
}

# stub_ready: the stub answers a probe with the right key and a token it does not know (401).
stub_ready() { [ "$(stub_code "$KEY" probe-not-a-token)" = 401 ]; }

# container_running <name>: prints true or false, and none when the container does not exist.
container_running() {
    timeout "$CALL_S" docker inspect -f '{{.State.Running}}' "$1" 2>/dev/null || echo none
}

# health_code_in <container>: the health route's status code, asked from inside the named container;
# 000 when there is no answer or the container is not running.
health_code_in() {
    hc=$(timeout "$CALL_S" docker exec "$1" sh -c 'curl -sS -o /dev/null -w "%{http_code}" "http://127.0.0.1:$1/health" 2>/dev/null || true' sh "$PORT" 2>/dev/null || true)
    [ -n "$hc" ] || hc=000
    printf '%s' "$hc"
}

# health_ok_in <container>: the container answers its health route with 200.
health_ok_in() { [ "$(health_code_in "$1")" = 200 ]; }

# container_exit <container>: the exit code of the container, or none when it does not exist.
container_exit() { timeout "$CALL_S" docker inspect -f '{{.State.ExitCode}}' "$1" 2>/dev/null || echo none; }

# container_log <container>: the last 200 lines of its log, stdout and stderr together.
container_log() { timeout "$CALL_S" docker logs --tail 200 "$1" 2>&1 || true; }

# log_cause <log text>: the first line that holds the loader's failure; empty when there is none.
log_cause() { printf '%s\n' "$1" | grep -E "$LOADER_ERR" | head -n 1 || true; }

# wait_bounded <seconds> <fn> <args...>: runs the check every second until it passes or the seconds
# have gone. The exit status is 0 when it passed.
wait_bounded() {
    bound=$1
    shift
    i=0
    while [ "$i" -lt "$bound" ]; do
        if "$@" >/dev/null 2>&1; then return 0; fi
        i=$((i + 1))
        sleep 1
    done
    return 1
}

# wait_until <fn>: runs the check every second until it passes or STEP_S seconds have gone.
wait_until() { wait_bounded "$STEP_S" "$@"; }

# write_key: the key goes to a key file in a volume, written as root and handed to the service's
# user (uid 10001, mode 0600: ServiceKeyFileReader.kt:21 and :57-72 owner-only). The key comes in on
# stdin, not in the argument list. The key is passed to the service only as a file.
write_key() {
    printf '%s' "$KEY" | timeout "$CALL_S" docker run -i --rm --name "$RUN_ID-keygen" --network none --user 0:0 \
        --entrypoint sh -v "$RUN_ID-keys:/k" "$SVC_IMAGE" \
        -c 'umask 077; cat > /k/key && chown 10001:10001 /k/key && chmod 0600 /k/key'
}

# start_runner: the trainer-runner with the flags of its compose block (docker-compose.yml:148-178,
# the working-tree block: user 0:10003, group 10004, tmpfs mode 0777, cap_add SETUID SETGID KILL,
# json-file logging, memory and memory-swap equal).
start_runner() {
    timeout "$CALL_S" docker run -d --name "$RUN_ID-runner" --user 0:10003 --group-add 10004 --network none \
        --read-only --tmpfs /tmp:size=512m,noexec,nosuid,nodev,mode=0777 \
        --cap-drop ALL --cap-add SETUID --cap-add SETGID --cap-add KILL \
        --security-opt no-new-privileges:true --pids-limit 256 \
        --log-driver json-file --log-opt max-size=10m --log-opt max-file=3 \
        --memory "$MEM" --memory-swap "$MEM" \
        -v "$RUN_ID-in:/spool/in:ro" -v "$RUN_ID-out:/spool/out" \
        "$RUNNER_IMAGE" >/dev/null
}

# start_service [name_suffix [extra docker run args...]]: the training service with the flags of its
# compose block (docker-compose.yml:113-141) and every setting TrainingConfig needs (TrainingConfig.kt:44-54).
# The name is "$RUN_ID-<name_suffix>", default suffix svc. The extra args go before the image, so a
# control can add a JVM option to JAVA_OPTS without changing the production flags above them.
# The key is a file (TrainingConfig.kt:50, :95-101); no env var carries the key.
start_service() {
    svc_name_suffix=svc
    if [ "$#" -gt 0 ]; then
        svc_name_suffix=$1
        shift
    fi
    timeout "$CALL_S" docker run -d --name "$RUN_ID-$svc_name_suffix" --network "$RUN_ID-net" \
        --read-only --tmpfs /tmp:size=256m,rw,nosuid,nodev,noexec \
        --cap-drop ALL --security-opt no-new-privileges:true --group-add 10003 \
        -v "$RUN_ID-in:/var/lib/breaker/spool/in" \
        -v "$RUN_ID-out:/var/lib/breaker/spool/out" \
        -v "$RUN_ID-data:/var/lib/breaker/training" \
        -v "$RUN_ID-keys:/run/breaker/keys:ro" \
        -e BREAKER_TRAINING_HOST=0.0.0.0 \
        -e BREAKER_TRAINING_PORT="$PORT" \
        -e BREAKER_TRAINING_DB=/var/lib/breaker/training/training.db \
        -e BREAKER_TRAINING_WORK_DIR=/tmp/work \
        -e "BREAKER_TRAINING_SYNC_API_URL=http://$RUN_ID-tokstub:8080" \
        -e BREAKER_TRAINING_SYNC_API_SERVICE_KEY_FILE=/run/breaker/keys/key \
        -e BREAKER_TRAINING_SPOOL_IN=/var/lib/breaker/spool/in \
        -e BREAKER_TRAINING_SPOOL_OUT=/var/lib/breaker/spool/out \
        "$@" \
        "$SVC_IMAGE" >/dev/null
}

# start_stub: the token stub, from the runner image's stdlib python, on the private network only.
# It runs as uid 10001 so it can read the key file (0600, owned by 10001), and reads the key
# from the same read-only volume.
start_stub() {
    timeout "$CALL_S" docker run -d --name "$RUN_ID-tokstub" --network "$RUN_ID-net" \
        --user 10001:10001 --read-only --tmpfs /tmp:size=16m,nosuid,nodev \
        --cap-drop ALL --security-opt no-new-privileges:true \
        -v "$RUN_ID-keys:/run/breaker/keys:ro" \
        --entrypoint /opt/breaker/trainer-venv/bin/python "$RUNNER_IMAGE" \
        -I -c "$STUB_SRC" /run/breaker/keys/key "$E2E_TOKEN" >/dev/null
}

# cleanup: removes only the objects whose names carry this run's id, on exit and on a signal.
cleanup() {
    timeout "$CALL_S" docker rm -f "$RUN_ID-svc" "$RUN_ID-runner" "$RUN_ID-tokstub" "$RUN_ID-keygen" "$RUN_ID-neg-path" "$RUN_ID-neg-name" >/dev/null 2>&1 || true
    timeout "$CALL_S" docker network rm "$RUN_ID-net" >/dev/null 2>&1 || true
    timeout "$CALL_S" docker volume rm "$RUN_ID-in" "$RUN_ID-out" "$RUN_ID-data" "$RUN_ID-keys" >/dev/null 2>&1 || true
}

# run_e2e: the whole run, in order.
run_e2e() {
    RUN_ID="prove-e2e-$$-$(date +%s)"
    trap cleanup EXIT
    trap 'exit 130' INT
    trap 'exit 143' TERM

    # The private network, with no route out, and the volumes.
    if timeout "$CALL_S" docker network create --internal "$RUN_ID-net" >/dev/null 2>&1; then
        pass "private network made"
    else
        stop_run "private network made"
    fi
    gate "private network has no route out" ok_equals \
        "$(timeout "$CALL_S" docker network inspect -f '{{.Internal}}' "$RUN_ID-net" 2>/dev/null || true)" true
    for v in in out data keys; do
        timeout "$CALL_S" docker volume create "$RUN_ID-$v" >/dev/null 2>&1 || stop_run "volume $v made"
    done
    pass "volumes made"

    # The service key: a dummy, 43 characters, written as a key file.
    KEY=$(head -c 512 /dev/urandom | tr -dc 'A-Za-z0-9_-' | head -c 43 || true)
    gate "dummy service key has the key shape" ok_key_shape "$KEY"
    if write_key; then pass "service key file written"; else stop_run "service key file written"; fi

    # The token stub, then the trainer runner, then the training service.
    start_stub || stop_run "token stub started"
    start_runner || stop_run "trainer-runner container started"
    start_service || stop_run "training service container started"

    wait_until container_running_true "$RUN_ID-runner" || true
    gate "trainer-runner is running" ok_running "$(container_running "$RUN_ID-runner")"
    if wait_until svc_health; then pass "training service answers its health route"; else stop_run "training service answers its health route"; fi

    # The service /tmp, read from inside the running service: its mount line, then its listing.
    MOUNT_LINE=$(svc sh -c 'grep " /tmp " /proc/mounts' 2>/dev/null | head -n 1 || true)
    echo "MOUNT $MOUNT_LINE"
    gate "service /tmp is mounted noexec" ok_tmp_noexec "$MOUNT_LINE"
    TMP_LIST=$(svc ls -A /tmp 2>/dev/null || true)
    gate "service /tmp holds no native library" ok_tmp_has_no_native "$TMP_LIST"
    if wait_until stub_ready; then pass "token stub is up"; else stop_run "token stub is up"; fi

    gate "token stub answers the fixed test token (200)" ok_http_200 "$(stub_code "$KEY" "$E2E_TOKEN")"
    gate "token stub refuses a token it does not know (401)" ok_token_refused "$(stub_code "$KEY" wrong-token)"
    gate "token stub refuses a wrong service key (403)" ok_key_refused "$(stub_code wrong-key "$E2E_TOKEN")"
    gate "service refuses an unknown user token (401)" ok_token_refused \
        "$(svc sh -c 'curl -sS -o /dev/null -w "%{http_code}" -H "Authorization: Bearer wrong-token" "http://127.0.0.1:$1/v1/training/jobs/e2e-probe" 2>/dev/null || true' sh "$PORT")"

    # Samples: 10 wake and 10 send, through the service's sample route.
    wake_ok=0
    i=1
    while [ "$i" -le 10 ]; do
        code=$(put_sample wake "$(printf 'w%02d' "$i")" $((440 + i * 10)))
        if ok_http_200 "$code"; then wake_ok=$((wake_ok + 1)); fi
        i=$((i + 1))
    done
    gate "10 wake samples stored (200 each)" ok_equals "$wake_ok" 10
    send_ok=0
    i=1
    while [ "$i" -le 10 ]; do
        code=$(put_sample send "$(printf 's%02d' "$i")" $((660 + i * 10)))
        if ok_http_200 "$code"; then send_ok=$((send_ok + 1)); fi
        i=$((i + 1))
    done
    gate "10 send samples stored (200 each)" ok_equals "$send_ok" 10

    # The job: start it, then poll its state, bounded by WAIT_S (TrainingRoutes.kt:92-111).
    code=$(api_status POST /v1/training/jobs)
    gate "job starts (202, or 200 for a running job)" ok_job_started "$code"
    JOB=$(svc cat /tmp/resp 2>/dev/null | grep -o '"job_id":"[^"]*"' | head -n 1 | cut -d'"' -f4 || true)
    gate "job id returned" ok_job_id "$JOB"

    STATUS=''
    waited=0
    while [ "$waited" -lt "$WAIT_S" ]; do
        api_status GET "/v1/training/jobs/$JOB" >/dev/null
        STATUS=$(svc cat /tmp/resp 2>/dev/null || true)
        if ok_job_done "$STATUS" || printf '%s\n' "$STATUS" | grep -Eq '"state": *"failed"'; then
            break
        fi
        waited=$((waited + 5))
        sleep 5
    done
    gate "job reaches done" ok_job_done "$STATUS"
    echo "DETAIL last job status: $STATUS"

    # The model: status, headers, and the archive itself (TrainingRoutes.kt:113-130).
    code=$(api_status GET "/v1/training/jobs/$JOB/model")
    gate "model answers HTTP 200" ok_http_200 "$code"
    HDR=$(svc cat /tmp/hdr 2>/dev/null || true)
    gate "X-Model-Sha256 header present" ok_header_present "$HDR" X-Model-Sha256
    gate "X-Model-Size-Bytes header present" ok_header_present "$HDR" X-Model-Size-Bytes
    SHA_HDR=$(header_value "$HDR" X-Model-Sha256)
    SIZE_HDR=$(header_value "$HDR" X-Model-Size-Bytes)

    CHECK=$(svc cat /tmp/resp 2>/dev/null | timeout "$CALL_S" docker run -i --rm --network none \
        --user 10002:10003 --read-only --cap-drop ALL --security-opt no-new-privileges:true \
        --entrypoint /opt/breaker/trainer-venv/bin/python "$RUNNER_IMAGE" -I -c "$PY_CHECK" 2>/dev/null || true)
    SHA_GOT=$(line_of SHA256 "$CHECK" | sed 's/^SHA256 //')
    SIZE_GOT=$(line_of SIZE "$CHECK" | sed 's/^SIZE //')
    gate "body sha256 equals X-Model-Sha256" ok_sha "$SHA_GOT" "$SHA_HDR"
    gate "body size equals X-Model-Size-Bytes" ok_size "$SIZE_GOT" "$SIZE_HDR"
    gate "body is a bzip2 tar" ok_bzip2 "$(line_of BZ2TAR "$CHECK")"
    gate "model has the user-keyword layout" ok_layout "$(line_of LAYOUT "$CHECK")"

    # Negative controls, after the passing run. Each starts the same image with one wrong JVM option
    # appended to JAVA_OPTS. The launcher appends JAVA_OPTS after its baked defaults, so each -D flag
    # overrides the baked value (the launcher prints DEFAULT_JVM_OPTS, then JAVA_OPTS, then the application options).
    # A control must refuse to start: no 200 from its health route within 20 s, not running, a non-zero
    # exit code, and the loader's failure in its log. The precheck is the unbroken service's own answer.
    gate "precheck: unbroken service answered its health route" ok_http_200 "$(health_code_in "$RUN_ID-svc")"
    start_service neg-path -e "JAVA_OPTS=-Dorg.sqlite.lib.path=/nonexistent-dir" || fail "control path container created"
    wait_bounded 20 health_ok_in "$RUN_ID-neg-path" || true
    NEG_LOG=$(container_log "$RUN_ID-neg-path")
    echo "CAUSE neg-path: $(log_cause "$NEG_LOG")"
    gate "wrong lib.path refuses to start" ok_start_failed "$(health_code_in "$RUN_ID-neg-path")" \
        "$(container_running "$RUN_ID-neg-path")" "$(container_exit "$RUN_ID-neg-path")" "$NEG_LOG"

    start_service neg-name -e "JAVA_OPTS=-Dorg.sqlite.lib.name=libnonexistent.so" || fail "control name container created"
    wait_bounded 20 health_ok_in "$RUN_ID-neg-name" || true
    NEG_LOG=$(container_log "$RUN_ID-neg-name")
    echo "CAUSE neg-name: $(log_cause "$NEG_LOG")"
    gate "wrong lib.name refuses to start" ok_start_failed "$(health_code_in "$RUN_ID-neg-name")" \
        "$(container_running "$RUN_ID-neg-name")" "$(container_exit "$RUN_ID-neg-name")" "$NEG_LOG"

    finish
}

# container_running_true <name>: a wait condition for wait_until.
container_running_true() { ok_running "$(container_running "$1")"; }

# ---------------------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------------------

if [ "${1:-}" = --selftest ]; then
    if selftest; then
        echo "SELFTEST RESULT PASS"
        exit 0
    fi
    echo "SELFTEST RESULT FAIL"
    exit 1
fi

if [ "$#" -ne 2 ]; then
    usage
    exit 2
fi
SVC_IMAGE=$1
RUNNER_IMAGE=$2
run_e2e
