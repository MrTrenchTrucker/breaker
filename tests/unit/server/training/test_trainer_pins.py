"""The trainer's pins: every outside file is checked by size and SHA-256 before use.

Run: python3 -m unittest discover -s tests/unit/server/training
"""

import tempfile
import unittest
from pathlib import Path

import trainer_support as ts
from breaker_trainer import pins


class PinsTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)
        self.base, self.recipe, self.pins_path = ts.make_base(self.root)

    def tearDown(self):
        self._tmp.cleanup()

    def test_matching_files_pass(self):
        pinned = pins.load(self.pins_path)
        found = pins.verify_all(self.base, pinned.base_files)
        self.assertEqual({"pretrained.pt", "tokens.txt"}, set(found))
        pins.verify_all(self.recipe, pinned.icefall_files)
        self.assertEqual(ts.COMMIT, pinned.icefall_commit)

    def test_a_changed_byte_of_the_same_size_is_refused(self):
        pinned = pins.load(self.pins_path)
        p = self.base / "tokens.txt"
        data = bytearray(p.read_bytes())
        data[0] ^= 1
        p.write_bytes(bytes(data))
        with self.assertRaises(pins.PinError) as caught:
            pins.verify_all(self.base, pinned.base_files)
        self.assertIn("sha256", str(caught.exception))

    def test_a_different_size_is_refused_before_hashing(self):
        pinned = pins.load(self.pins_path)
        with open(self.base / "pretrained.pt", "ab") as f:
            f.write(b"x")
        with self.assertRaises(pins.PinError) as caught:
            pins.verify_all(self.base, pinned.base_files)
        self.assertIn("bytes, the pin says", str(caught.exception))

    def test_a_link_in_place_of_a_pinned_file_is_refused(self):
        pinned = pins.load(self.pins_path)
        real = self.root / "real-tokens.txt"
        (self.base / "tokens.txt").rename(real)
        (self.base / "tokens.txt").symlink_to(real)
        with self.assertRaises(pins.PinError) as caught:
            pins.verify_all(self.base, pinned.base_files)
        self.assertIn("not a regular file", str(caught.exception))

    def test_an_empty_or_malformed_pin_is_a_refusal_not_a_skip(self):
        text = self.pins_path.read_text()
        cases = {
            "no sha256 pin yet": text.replace(ts.sha(self.base / "tokens.txt"), ""),
            "not a full commit id": text.replace(ts.COMMIT, "main"),
            "not a plain relative path": text.replace('"zipformer/model.py"', '"../model.py"'),
            "cannot be read": "this is [not toml",
        }
        for needle, body in cases.items():
            with self.subTest(needle=needle):
                self.pins_path.write_text(body)
                with self.assertRaises(pins.PinError) as caught:
                    pins.load(self.pins_path)
                self.assertIn(needle, str(caught.exception))

    def test_the_shipped_pins_file_parses_or_names_what_is_unpinned(self):
        shipped = ts.TRAINER / "pins.toml"
        self.assertTrue(shipped.is_file(), "server/modules/training/trainer/pins.toml must exist")
        try:
            pins.load(shipped)
        except pins.PinError as e:
            # Until the base model is downloaded (it waits on DeAndre's yes), its pins are
            # empty and the trainer must refuse to start, naming what is not pinned.
            self.assertIn("has no sha256 pin yet", str(e))


if __name__ == "__main__":
    unittest.main()
