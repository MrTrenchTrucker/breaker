"""Tests for the Node crypto helper prove_account_crypto.mjs.

The helper reads ONE JSON request on stdin and answers ONE JSON line on stdout, and it
supports a --vectors mode that checks itself against
shared/modules/api-contracts/examples/crypto_vectors.json (mismatch = FAIL
crypto-vectors and the run stops).

Interface the helper must implement (what these tests feed it):
  --vectors <path>   self-check against the vector file; print PASS/FAIL per group.
  op "kdf"   stdin: {"op":"kdf","password_utf8":..,"salt_hex":..,"memory_kib":..,
             "iterations":..,"parallelism":..,"output_length":..}
             stdout: {"argon2id_hex":..,"kek_hex":..,"verifier_hex":..}
  op "wrap"  stdin: {"op":"wrap","key_hex":..,"nonce_hex":..,"aad_hex":..,"plain_hex":..}
             stdout: {"wrapped_hex":..}
  op "x25519_pub" stdin: {"op":"x25519_pub","private_hex":..}
             stdout: {"public_hex":..}

These tests are red against the empty stub: the stub implements nothing and exits 3.
"""

import json
import os
import subprocess
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
# tests/unit/server/deploy/ -> repo root is four levels up
BASE = os.path.abspath(os.path.join(HERE, "..", "..", "..", ".."))
SCRIPT = os.path.join(BASE, "server/modules/deploy/scripts/prove_account_crypto.mjs")
VECTORS = os.path.join(
    BASE, "shared/modules/api-contracts/examples/crypto_vectors.json"
)


def _node_version():
    try:
        out = subprocess.run(
            ["node", "--version"], capture_output=True, text=True, timeout=10
        )
    except (OSError, subprocess.SubprocessError):
        return None
    return out.stdout.strip()


def _helper_input(req):
    proc = subprocess.run(
        ["node", SCRIPT],
        input=json.dumps(req),
        capture_output=True,
        text=True,
        timeout=30,
    )
    return proc


def _load_vectors():
    with open(VECTORS, "r", encoding="utf-8") as fh:
        return json.load(fh)


@unittest.skipUnless(_node_version() is not None, "node is not installed")
class CryptoHelperTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.vectors = _load_vectors()

    def test_helper_exists(self):
        self.assertTrue(os.path.isfile(SCRIPT), "helper is missing: " + SCRIPT)

    def test_vectors_mode_passes(self):
        proc = subprocess.run(
            ["node", SCRIPT, "--vectors", VECTORS],
            capture_output=True,
            text=True,
            timeout=60,
        )
        self.assertEqual(
            proc.returncode,
            0,
            "helper --vectors exited %d\nstdout:\n%s\nstderr:\n%s"
            % (proc.returncode, proc.stdout, proc.stderr),
        )
        self.assertNotIn("FAIL crypto-vectors", proc.stdout)
        for group in ("kdf", "wrap", "x25519"):
            self.assertIn("PASS " + group, proc.stdout, proc.stdout)

    def test_kdf_vector(self):
        vec = self.vectors["kdf"][0]
        req = {
            "op": "kdf",
            "password_utf8": vec["password_utf8"],
            "salt_hex": vec["salt_hex"],
            "memory_kib": vec["memory_kib"],
            "iterations": vec["iterations"],
            "parallelism": vec["parallelism"],
            "output_length": vec["output_length"],
        }
        proc = _helper_input(req)
        self.assertEqual(proc.returncode, 0, proc.stderr)
        answer = json.loads(proc.stdout.strip().splitlines()[-1])
        self.assertEqual(answer.get("argon2id_hex"), vec["argon2id_hex"])
        self.assertEqual(answer.get("kek_hex"), vec["kek_hex"])
        self.assertEqual(answer.get("verifier_hex"), vec["verifier_hex"])

    def test_wrap_vector(self):
        vec = self.vectors["wrap"][0]
        req = {
            "op": "wrap",
            "key_hex": vec["wrapper_key_hex"],
            "nonce_hex": vec["nonce_hex"],
            "aad_hex": vec["aad_hex"],
            "plain_hex": vec["plain_hex"],
        }
        proc = _helper_input(req)
        self.assertEqual(proc.returncode, 0, proc.stderr)
        answer = json.loads(proc.stdout.strip().splitlines()[-1])
        self.assertEqual(answer.get("wrapped_hex"), vec["wrapped_hex"])

    def test_x25519_vector(self):
        vec = self.vectors["x25519"][0]
        req = {"op": "x25519_pub", "private_hex": vec["private_hex"]}
        proc = _helper_input(req)
        self.assertEqual(proc.returncode, 0, proc.stderr)
        answer = json.loads(proc.stdout.strip().splitlines()[-1])
        self.assertEqual(answer.get("public_hex"), vec["public_hex"])


if __name__ == "__main__":
    unittest.main(verbosity=2)
