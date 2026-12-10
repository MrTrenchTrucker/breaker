"""The trainer's own check of the job's input folder (breaker_trainer.inputs).

Run: python3 -m unittest discover -s tests/unit/server/training
"""

import os
import tempfile
import unittest
from pathlib import Path

import trainer_support as ts
from breaker_trainer import inputs


class InputFolderTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name) / "input"

    def tearDown(self):
        self._tmp.cleanup()

    def refused(self, needle):
        with self.assertRaises(inputs.InputError) as caught:
            inputs.read_clips(self.root)
        self.assertIn(needle, str(caught.exception))

    def test_ten_of_each_kind_are_read_in_name_order(self):
        ts.write_input(self.root, wake=10, send=12)
        clips = inputs.read_clips(self.root)
        self.assertEqual([10, 12], [len(clips["wake"]), len(clips["send"])])
        self.assertEqual(sorted(c.path.name for c in clips["send"]), [c.path.name for c in clips["send"]])
        self.assertAlmostEqual(0.1, clips["wake"][0].seconds)

    def test_fewer_than_ten_of_either_kind_is_refused(self):
        ts.write_input(self.root, wake=10, send=9)
        self.refused("fewer than 10")

    def test_more_than_twenty_is_refused(self):
        ts.write_input(self.root, wake=21, send=10)
        self.refused("more than 20")

    def test_a_clip_that_is_not_16k_mono_16_bit_is_refused(self):
        for bad in (ts.wav_bytes(rate=8000), ts.wav_bytes(channels=2), ts.wav_bytes(width=1)):
            with self.subTest(size=len(bad)):
                self._tmp.cleanup()
                self._tmp = tempfile.TemporaryDirectory()
                self.root = Path(self._tmp.name) / "input"
                ts.write_input(self.root)
                (self.root / "wake" / "s03.wav").write_bytes(bad)
                self.refused("16 kHz mono 16-bit PCM")

    def test_a_clip_that_is_not_a_wav_or_holds_no_audio_is_refused(self):
        ts.write_input(self.root)
        (self.root / "send" / "s00.wav").write_bytes(b"not a wav at all")
        self.refused("not a readable WAV")
        (self.root / "send" / "s00.wav").write_bytes(ts.wav_bytes(frames=0))
        self.refused("holds no audio")

    def test_anything_else_in_the_folder_is_refused(self):
        ts.write_input(self.root)
        (self.root / "notes").mkdir()
        self.refused("exactly wake/ and send/")
        os.rmdir(self.root / "notes")
        (self.root / "wake" / "extra.txt").write_text("x")
        self.refused("not a .wav file")

    def test_a_link_in_place_of_a_clip_is_refused(self):
        ts.write_input(self.root)
        target = Path(self._tmp.name) / "elsewhere.wav"
        target.write_bytes(ts.wav_bytes())
        (self.root / "wake" / "s00.wav").unlink()
        (self.root / "wake" / "s00.wav").symlink_to(target)
        self.refused("not a .wav file")


if __name__ == "__main__":
    unittest.main()
