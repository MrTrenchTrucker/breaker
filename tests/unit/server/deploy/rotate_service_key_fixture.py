"""Shared harness for test_rotate_service_key.py: stub docker, curl, stat, chown and mv,
a temp deploy tree, an owner ledger keyed by inode, and the signal runner.
Keys are built at run time; no failure message prints a key value.
"""
import os
import re
import shutil
import signal
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[4]
SCRIPTS = REPO_ROOT / "server" / "modules" / "deploy" / "scripts"
ROTATE = Path(os.environ.get("ROTATE_SRC", str(SCRIPTS / "rotate-service-key.sh")))
COMMON = SCRIPTS / "deploy-common.sh"
HEALTH = SCRIPTS / "health-check.sh"
REAL_STAT = shutil.which("stat")
REAL_MV = shutil.which("mv")
WHISPER = "BREAKER_WHISPER_SYNC_API_SERVICE_KEY"
OLD_KEY = ("Qo_-" * 11)[:43]
KEY_UID = 10001
ENV_OWNER = (10002, 10003)
TAILS = ["stop whisper-server", "stop sync-api",
         "up -d --pull never --force-recreate sync-api", "up -d --pull never whisper-server"]
RECREATE = "up -d --pull never --force-recreate sync-api"
TOOLS = ("sh", "dirname", "sed", "awk", "sort", "grep", "tail", "cat", "basename",
         "cut", "tr", "wc", "cp", "rm", "chmod", "mkdir", "sleep", "head", "id", "python3")

STUB_DOCKER = r"""#!/bin/sh
printf 'docker %s\n' "$*" >> "$STUB_LOG"
if [ -e "$STUB_HOST_KEY" ]; then printf 'host-key present\n' >> "$STUB_LOG"; else printf 'host-key absent\n' >> "$STUB_LOG"; fi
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
spec=$1
path=$2
if [ -n "${STUB_CHOWN_FAIL:-}" ] && [ ! -e "$STUB_CHOWN_MARK" ]; then
    case "$path" in
        *"$STUB_CHOWN_FAIL"*) : > "$STUB_CHOWN_MARK"; exit 1 ;;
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
if [ -n "${STUB_MV_FAIL:-}" ]; then
    case "$1" in
        *"$STUB_MV_FAIL"*) exit 1 ;;
    esac
fi
exec "@REAL_MV@" "$@"
"""


def stub(text):
    return text.replace("@REAL_STAT@", REAL_STAT).replace("@REAL_MV@", REAL_MV)


class RotateHarness(unittest.TestCase):

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="rotate-service-key-"))
        self.addCleanup(shutil.rmtree, str(self.tmp), True)
        self.bin = self.tmp / "bin"
        self.bin.mkdir()
        self.deploy = self.tmp / "deploy"
        self.scripts = self.deploy / "scripts"
        self.scripts.mkdir(parents=True)
        self.script = self.scripts / "rotate-service-key.sh"
        if ROTATE.is_file():
            shutil.copyfile(str(ROTATE), str(self.script))
            os.chmod(str(self.script), 0o755)
        os.symlink(str(COMMON), str(self.scripts / "deploy-common.sh"))
        os.symlink(str(HEALTH), str(self.scripts / "health-check.sh"))
        self.compose = self.deploy / "docker-compose.yml"
        self.compose.write_text("services: {}\n", encoding="utf-8")
        self.etc = self.tmp / "etc"
        self.etc.mkdir()
        self.env = self.etc / "stack.env"
        self.key = self.etc / "sync-api-service-key"
        self.log = self.tmp / "stub.log"
        self.mark = self.tmp / "fail.mark"
        self.block_mark = self.tmp / "block.mark"
        self.owners = self.tmp / "owners.txt"
        for path in (self.log, self.owners):
            path.write_text("", encoding="utf-8")
        for name, text in (("docker", STUB_DOCKER), ("curl", STUB_CURL),
                           ("stat", stub(STUB_STAT)), ("chown", stub(STUB_CHOWN)),
                           ("mv", stub(STUB_MV))):
            path = self.bin / name
            path.write_text(text, encoding="utf-8")
            os.chmod(str(path), 0o755)
        for tool in TOOLS:
            source = shutil.which(tool)
            if source and not (self.bin / tool).exists():
                os.symlink(source, str(self.bin / tool))
        self.set_key(OLD_KEY.encode("utf-8") + b"\n", env_value=OLD_KEY)

    def set_key(self, raw, mode=0o600, env_value=None, env_mode=0o600, training="off"):
        self.key.write_bytes(raw)
        os.chmod(str(self.key), mode)
        value = env_value if env_value is not None else raw.decode("utf-8").rstrip("\n")
        self.write_env(value, mode=env_mode, training=training)

    def write_env(self, whisper, mode=0o600, training="off"):
        lines = ["BREAKER_BIND_ADDR=10.8.0.5", "BREAKER_PROXY_PORT=8080",
                 "BREAKER_TRAINING=%s" % training,
                 "BREAKER_SYNC_API_SERVICE_KEY_HOST=%s" % self.key,
                 "%s=%s" % (WHISPER, whisper)]
        self.env.write_text("\n".join(lines) + "\n", encoding="utf-8")
        os.chmod(str(self.env), mode)

    def seed_owner(self, path, uid, gid):
        """Record that PATH's inode is owned by UID:GID, as the stub chown would."""
        with open(str(self.owners), "a", encoding="utf-8") as handle:
            handle.write("%d %d %d\n" % (os.stat(str(path)).st_ino, uid, gid))

    def owner_of(self, path):
        ino = os.stat(str(path)).st_ino
        found = None
        for line in self.owners.read_text(encoding="utf-8").splitlines():
            parts = line.split()
            if int(parts[0]) == ino:
                found = (int(parts[1]), int(parts[2]))
        return found or (os.stat(str(path)).st_uid, os.stat(str(path)).st_gid)

    def base_env(self, extra=None):
        env = {"PATH": str(self.bin), "STUB_LOG": str(self.log),
               "STUB_HOST_KEY": str(self.key), "STUB_MARK": str(self.mark),
               "STUB_OWNERS": str(self.owners), "STUB_BLOCK_MARK": str(self.block_mark),
               "STUB_CHOWN_MARK": str(self.tmp / "chown.mark"),
               "HEALTH_STEP": "0", "HEALTH_WAIT": "1", "TIMEOUT": "1"}
        env.update(extra or {})
        return env

    def run_rotate(self, *args, extra=None):
        return subprocess.run(["sh", str(self.script), "--env-file", str(self.env), *args],
                              capture_output=True, text=True, env=self.base_env(extra),
                              cwd=str(self.tmp), timeout=120)

    def run_and_signal(self, block):
        """Start the script, send one TERM once the fake docker reaches BLOCK, return the result."""
        proc = subprocess.Popen(["sh", str(self.script), "--env-file", str(self.env)],
                                stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
                                env=self.base_env({"STUB_BLOCK": block, "STUB_BLOCK_SECS": "5"}),
                                cwd=str(self.tmp))
        try:
            deadline = time.monotonic() + 30
            while not self.block_mark.exists() and proc.poll() is None and time.monotonic() < deadline:
                time.sleep(0.02)
            self.assertTrue(self.block_mark.exists(), "the fake docker never reached the blocking call")
            proc.send_signal(signal.SIGTERM)
            out, err = proc.communicate(timeout=60)
        finally:
            if proc.poll() is None:
                proc.kill()
                proc.communicate()
        return subprocess.CompletedProcess(proc.args, proc.returncode, out, err)

    def snapshot(self):
        if not self.key.exists():
            return (None, None, self.env.read_bytes())
        return (self.key.read_bytes(), os.stat(str(self.key)).st_ino, self.env.read_bytes())

    def log_text(self):
        return self.log.read_text(encoding="utf-8")

    def docker_lines(self):
        return [line for line in self.log_text().splitlines() if line.startswith("docker ")]

    def tails(self):
        """Each docker call after its compose file: 'stop sync-api' and so on."""
        return [line.split("docker-compose.yml ", 1)[-1] for line in self.docker_lines()]

    def env_value(self):
        value = ""
        for raw in self.env.read_text(encoding="utf-8").splitlines():
            if raw.startswith(WHISPER + "="):
                value = raw.split("=", 1)[1]
        return value

    def assert_refused(self, r, message, before, *secrets_seen):
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn(message, r.stderr)
        self.assertEqual(self.docker_lines(), [], self.log_text())
        self.assertTrue(self.snapshot() == before, "the key or env file changed on a refusal")
        for value in secrets_seen:
            self.assertFalse(value in r.stdout + r.stderr, "a secret value reached the output")

    def assert_restored(self, r, before, message):
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn(message, r.stderr)
        self.assertTrue(self.key.read_bytes() == before[0], "the old key bytes changed")
        self.assertTrue(self.env_value() == OLD_KEY, "the env line was not put back")
        self.assertEqual(os.stat(str(self.key)).st_mode & 0o777, 0o600)
        self.assertEqual(sorted(os.listdir(str(self.etc))), ["stack.env", "sync-api-service-key"])
        self.assertFalse(OLD_KEY in r.stdout + r.stderr, "the key value reached the output")
        self.assertFalse(OLD_KEY in self.log_text(), "the key value reached the docker log")
        self.assertIsNone(re.search(r"[A-Za-z0-9_-]{43}", r.stdout + r.stderr),
                          "a 43-character key-shaped run reached the output")


