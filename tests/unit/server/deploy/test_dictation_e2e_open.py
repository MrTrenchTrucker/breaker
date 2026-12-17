"""Tests for the `open` op of the Node crypto helper prove_account_crypto.mjs.

The op opens one sealed box with the repo's own unseal.js. The vector is row 0
of shared/modules/api-contracts/examples/sealed_copy_vector.json and is read at
run time; no vector value is written into this file.

A refusal is exit code 1, nothing on stdout, and "open refused" on stderr.
"""

import json
import os
import re
import subprocess
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
# tests/unit/server/deploy/ -> repo root is four levels up
BASE = os.path.abspath(os.path.join(HERE, "..", "..", "..", ".."))
SCRIPT = os.path.join(BASE, "server/modules/deploy/scripts/prove_account_crypto.mjs")
VECTORS = os.path.join(
    BASE, "shared/modules/api-contracts/examples/sealed_copy_vector.json"
)
NODE_MIN = (20, 19)
BOX_OVERHEAD = 48
PRIVATE_BYTES = 32


def _node_state():
    try:
        out = subprocess.run(
            ["node", "--version"], capture_output=True, text=True, timeout=10
        )
    except (OSError, subprocess.SubprocessError):
        return False, "node is not installed"
    found = re.match(r"v(\d+)\.(\d+)", out.stdout.strip())
    if found is None:
        return False, "dictation open op: node version could not be read"
    if (int(found.group(1)), int(found.group(2))) < NODE_MIN:
        return False, "dictation open op: node is older than 20.19"
    return True, ""


NODE_OK, NODE_WHY = _node_state()


def _run_open(request):
    return subprocess.run(
        ["node", SCRIPT],
        input=json.dumps(request),
        capture_output=True,
        text=True,
        timeout=60,
    )


def _answer(proc):
    lines = proc.stdout.strip().splitlines()
    if not lines:
        return None
    try:
        value = json.loads(lines[-1])
    except ValueError:
        return None
    return value if isinstance(value, dict) else None


def _load_row():
    with open(VECTORS, "r", encoding="utf-8") as fh:
        return json.load(fh)["rows"][0]


def _flip(hex_text, index, mask=0x01):
    raw = bytearray(bytes.fromhex(hex_text))
    raw[index] ^= mask
    return raw.hex()


def _cut(hex_text, length):
    return bytes.fromhex(hex_text)[:length].hex()


@unittest.skipUnless(NODE_OK, NODE_WHY)
class OpenOpTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        row = _load_row()
        cls.box = row["box_hex"]
        cls.private = row["recipient_private_hex"]
        cls.plain = row["plain_hex"]

    def _request(self, box, private):
        return {"op": "open", "box_hex": box, "private_hex": private}

    def _assert_refused(self, proc, what):
        self.assertEqual(
            proc.returncode,
            1,
            "dictation open op: %s: exit code %d, expected 1" % (what, proc.returncode),
        )
        self.assertEqual(
            proc.stdout, "", "dictation open op: %s: stdout is not empty" % what
        )
        self.assertIn(
            "open refused",
            proc.stderr,
            "dictation open op: %s: stderr does not say open refused" % what,
        )

    def test_vector_box_opens_to_plain(self):
        """Catches an open op that returns other bytes than plain_hex for the vector box, or refuses a box the repo's unseal accepts."""
        proc = _run_open(self._request(self.box, self.private))
        self.assertEqual(
            proc.returncode,
            0,
            "dictation open op: vector box: exit code %d, expected 0" % proc.returncode,
        )
        answer = _answer(proc)
        self.assertIsNotNone(
            answer, "dictation open op: vector box: stdout is not one JSON object"
        )
        self.assertEqual(
            answer.get("plain_hex"),
            self.plain,
            "dictation open op: vector box: plain_hex differs from the vector",
        )

    def test_each_one_byte_flip_is_refused(self):
        """Catches an open op that accepts a box whose ephemeral key, tag or ciphertext byte was changed."""
        last = len(bytes.fromhex(self.box)) - 1
        for label, index in (
            ("epk byte 0", 0),
            ("tag byte 32", 32),
            ("last ciphertext byte", last),
        ):
            with self.subTest(flip=label):
                proc = _run_open(self._request(_flip(self.box, index), self.private))
                self._assert_refused(proc, "flip at " + label)

    def test_wrong_private_key_is_refused(self):
        """Catches an open op that opens a vector box with a private key whose first byte is changed."""
        # Mask 0x80: X25519 clamps the low three bits of byte 0, so a 0x01 flip is erased and changes nothing.
        proc = _run_open(self._request(self.box, _flip(self.private, 0, 0x80)))
        self._assert_refused(proc, "private key with first byte changed")

    def test_box_of_47_bytes_is_refused(self):
        """Catches an open op that accepts a 47-byte box, one byte under the 48-byte epk and tag overhead."""
        self.assertGreater(
            len(bytes.fromhex(self.box)),
            BOX_OVERHEAD - 1,
            "dictation open op: vector box is not longer than 47 bytes",
        )
        proc = _run_open(self._request(_cut(self.box, 47), self.private))
        self._assert_refused(proc, "box of 47 bytes")

    def test_private_key_of_31_bytes_is_refused(self):
        """Catches an open op that accepts a 31-byte private key where the opener needs 32 bytes."""
        self.assertEqual(
            len(bytes.fromhex(self.private)),
            PRIVATE_BYTES,
            "dictation open op: vector private key is not 32 bytes",
        )
        proc = _run_open(self._request(self.box, _cut(self.private, 31)))
        self._assert_refused(proc, "private key of 31 bytes")

    def test_text_that_is_not_hex_is_refused(self):
        """Catches an open op that lets a box or key made of non-hex text through, or fails with anything but the refusal."""
        self.assertTrue(set(self.box) <= set("0123456789abcdef"), "dictation open op: control, the vector box is hex")
        for what, box, private in (("box that is not hex", "zz" + self.box[2:], self.private),
                                   ("private key that is not hex", self.box, "zz" + self.private[2:]),
                                   ("box of odd length", self.box[:-1], self.private)):
            with self.subTest(case=what):
                self._assert_refused(_run_open(self._request(box, private)), what)


class OpenOpHeaderTests(unittest.TestCase):
    def test_header_lists_open_op(self):
        """Catches a helper whose header comment does not list the op open in its interface."""
        with open(SCRIPT, "r", encoding="utf-8") as fh:
            text = fh.read()
        header = text.split("*/", 1)[0]
        self.assertIn(
            "op open",
            header,
            "dictation open op: the header comment does not list op open",
        )


if __name__ == "__main__":
    unittest.main(verbosity=2)
