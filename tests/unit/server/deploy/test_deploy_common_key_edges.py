"""Edge pins for the whisper key line fill, and for a key path with a literal backslash-t.

deploy_whisper_key_line in fill mode refuses an empty or unreadable key file with
a fixed message and leaves the env file alone. A key path that holds a literal
backslash-t is read from its real name, both by the fill and by the rotation's
env rewrite. The real deploy-common.sh is sourced by a small driver in a temp
folder. No docker, no network and no host file is touched.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p 'test_deploy_common_key_edges.py'
"""
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from rotate_service_key_fixture import OLD_KEY, TAILS, WHISPER, RotateHarness

REPO_ROOT = Path(__file__).resolve().parents[4]
COMMON = REPO_ROOT / "server" / "modules" / "deploy" / "scripts" / "deploy-common.sh"
DRIVER = '. "$1"\nshift\n"$@"\n'
KEY_VALUE = "Q" * 43
BACKSLASH_T = "keys\\tdir"
NAMING_COMPOSE = (
    "services:\n"
    "  x:\n"
    "    environment:\n"
    "      KEY: ${%s:?%s is required}\n" % (WHISPER, WHISPER)
)
ENV_LINES = ["BREAKER_BIND_ADDR=192.0.2.10", "BREAKER_PROXY_PORT=8080"]
REFUSAL = "the service key file is empty or unreadable"


class FillEdges(unittest.TestCase):

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="whisper-fill-edges-"))
        self.addCleanup(shutil.rmtree, str(self.tmp), True)
        self.driver = self.tmp / "driver.sh"
        self.driver.write_text(DRIVER, encoding="utf-8")
        self.module = self.tmp / "module"
        self.module.mkdir()
        self.compose = self.module / "docker-compose.yml"
        self.compose.write_text(NAMING_COMPOSE, encoding="utf-8")
        self.env_file = self.tmp / "stack.env"
        self.env_file.write_text("".join(line + "\n" for line in ENV_LINES), encoding="utf-8")
        os.chmod(str(self.env_file), 0o600)

    def key_at(self, folder, raw):
        folder.mkdir(parents=True, exist_ok=True)
        key = folder / "key"
        key.write_bytes(raw)
        os.chmod(str(key), 0o600)
        return key

    def run_fill(self, key):
        env = dict(os.environ)
        env["ENV_FILE"] = str(self.env_file)
        env["COMPOSE_FILE"] = str(self.compose)
        return subprocess.run(
            ["sh", str(self.driver), str(COMMON), "deploy_whisper_key_line", str(key)],
            capture_output=True, text=True, env=env, timeout=60)

    def env_text(self):
        return self.env_file.read_text(encoding="utf-8")

    def leftover_tmp(self):
        return [n for n in os.listdir(str(self.tmp)) if n.startswith("stack.env.tmp.")]

    def test_fill_with_an_empty_key_file_refuses_and_writes_no_line(self):
        key = self.key_at(self.tmp / "empty", b"")
        before = self.env_text()
        r = self.run_fill(key)
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn(REFUSAL, r.stderr)
        self.assertEqual(self.env_text(), before, "the env file changed on a refusal")
        self.assertEqual(self.leftover_tmp(), [], "a temp copy of the env file was left")

    def test_fill_with_a_newline_only_key_file_refuses_through_the_awk_status(self):
        key = self.key_at(self.tmp / "newline", b"\n")
        before = self.env_text()
        r = self.run_fill(key)
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn(REFUSAL, r.stderr)
        self.assertEqual(self.env_text(), before, "the env file changed on a refusal")
        self.assertEqual(self.leftover_tmp(), [], "a temp copy of the env file was left")

    def test_fill_with_an_unreadable_key_file_refuses_and_writes_no_line(self):
        if os.geteuid() == 0:
            self.skipTest("running as root: a mode 000 file is readable by root, so this path cannot be reached")
        key = self.key_at(self.tmp / "unreadable", (KEY_VALUE + "\n").encode("utf-8"))
        os.chmod(str(key), 0o000)
        self.addCleanup(os.chmod, str(key), 0o600)
        before = self.env_text()
        r = self.run_fill(key)
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn(REFUSAL, r.stderr)
        self.assertEqual(self.env_text(), before, "the env file changed on a refusal")
        self.assertEqual(self.leftover_tmp(), [], "a temp copy of the env file was left")

    def test_fill_from_a_key_path_with_a_literal_backslash_t_writes_the_key(self):
        key = self.key_at(self.tmp / BACKSLASH_T, (KEY_VALUE + "\n").encode("utf-8"))
        r = self.run_fill(key)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertTrue(("%s=%s\n" % (WHISPER, KEY_VALUE)) in self.env_text(),
                        "the whisper line was not filled from the key path")
        self.assertFalse(KEY_VALUE in r.stdout + r.stderr, "the key value reached the output")


class RotationBackslashPath(RotateHarness):

    def test_a_key_path_with_a_literal_backslash_t_rotates(self):
        folder = self.etc / BACKSLASH_T
        folder.mkdir()
        os.replace(str(self.key), str(folder / "sync-api-service-key"))
        self.key = folder / "sync-api-service-key"
        self.write_env(OLD_KEY)
        r = self.run_rotate()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        new = self.key.read_text(encoding="utf-8").rstrip("\n")
        self.assertNotEqual(new, OLD_KEY, "the key was not rotated")
        self.assertEqual(self.env_value(), new, "the env line does not name the new key")
        self.assertEqual(self.tails(), TAILS, self.log_text())


if __name__ == "__main__":
    unittest.main()
