"""Pin test: the sealed copy vector row, read from the repository by path.

The one row is opened by the server, the seal module and the website, and each of those tests reads
the same file. This pin checks the file's shape and its arithmetic. It fails clearly while the file is
absent. Standard library only.
"""
import base64
import json
import os
import re
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))))
VECTOR = os.path.join(ROOT, "shared", "modules", "api-contracts", "examples", "sealed_copy_vector.json")
ROW_KEYS = {
    "name", "note", "recipient_private_hex", "recipient_public_hex", "ephemeral_private_hex",
    "ephemeral_public_hex", "plain_utf8", "plain_hex", "box_hex", "sealed_b64",
}
KEY_FIELDS = ("recipient_private_hex", "recipient_public_hex", "ephemeral_private_hex", "ephemeral_public_hex")
HEX_TEXT = re.compile(r"(?:[0-9a-f]{2})*")


class SealedCopyVectorFileTest(unittest.TestCase):
    def setUp(self):
        self.assertTrue(os.path.isfile(VECTOR), "sealed_copy_vector: the vector file is missing: " + VECTOR)
        with open(VECTOR, encoding="utf-8") as fh:
            self.doc = json.load(fh)
        self.row = self.doc["rows"][0]

    def test_the_file_is_version_one_with_exactly_one_row_of_the_ten_fields(self):
        self.assertEqual({"version", "rows"}, set(self.doc.keys()))
        self.assertEqual(1, self.doc["version"])
        self.assertEqual(1, len(self.doc["rows"]))
        self.assertEqual(ROW_KEYS, set(self.row.keys()))

    def test_every_hex_field_is_lowercase_hex_and_the_four_keys_are_32_bytes(self):
        for key, value in self.row.items():
            if key.endswith("_hex"):
                self.assertIsNotNone(HEX_TEXT.fullmatch(value), "sealed_copy_vector: " + key + " is not lowercase hex")
        for key in KEY_FIELDS:
            self.assertEqual(32, len(bytes.fromhex(self.row[key])), "sealed_copy_vector: " + key + " must be 32 bytes")

    def test_the_box_is_the_plaintext_plus_48_bytes_and_starts_with_the_ephemeral_public_key(self):
        box = bytes.fromhex(self.row["box_hex"])
        plain = bytes.fromhex(self.row["plain_hex"])
        self.assertEqual(len(plain) + 48, len(box), "sealed_copy_vector: box length must be plaintext plus 48")
        self.assertEqual(self.row["ephemeral_public_hex"], self.row["box_hex"][:64], "sealed_copy_vector: box prefix")

    def test_sealed_b64_is_the_standard_padded_base64_of_the_box(self):
        expected = base64.b64encode(bytes.fromhex(self.row["box_hex"])).decode("ascii")
        self.assertEqual(expected, self.row["sealed_b64"], "sealed_copy_vector: sealed_b64 must encode box_hex")

    def test_plain_hex_is_the_utf8_bytes_of_plain_utf8_and_the_plaintext_is_ascii(self):
        self.assertTrue(self.row["plain_utf8"].isascii(), "sealed_copy_vector: plain_utf8 must be ASCII")
        self.assertEqual(
            self.row["plain_utf8"].encode("utf-8"),
            bytes.fromhex(self.row["plain_hex"]),
            "sealed_copy_vector: plain_hex must be the UTF-8 bytes of plain_utf8",
        )


if __name__ == "__main__":
    unittest.main()
