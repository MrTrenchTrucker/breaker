"""Python-side WAV verdicts for the trainer's input check, one row per byte variant.

Each variant is written as the only changed clip (wake/s00.wav) of an otherwise valid
folder, and inputs.read_clips decides it. Each row also carries the Kotlin value for the
same bytes: "refuse", or the frame count the Kotlin check would take. WavCheck.kt answers
yes or no and counts no frames, so the Kotlin values are derived by reading that code
(the count is the data bytes present, divided by the two-byte frame size). The gate host
runs the Kotlin tests; nothing here runs them.

Run: python3 -B -m unittest discover -s tests/unit/server/training -p test_trainer_wav_parity.py
"""

import struct
import tempfile
import unittest
from pathlib import Path

import trainer_support as ts
from breaker_trainer import inputs

FORMAT = "is not 16 kHz mono 16-bit PCM"
UNREADABLE = "is not a readable WAV"
EMPTY = "holds no audio"
OVERSIZE = "is larger than a sample"

# Rows where the Python verdict, or the frame count, differs from the Kotlin value.
# Each outcome says what the service or the job does with that clip. Unlisted rows must agree.
KNOWN_DIFFERENCES = {
    "fmt declares 12 bits (read as 2 bytes)": "Python reads the clip, Kotlin refuses it: the service drops it, so a kind can fall under the minimum and end too_few_samples.",
    "data declared 3200 bytes, none present": "Python reads the clip, Kotlin refuses it: the service drops it, so a kind can fall under the minimum and end too_few_samples.",
    "data declared 3200 bytes, 1600 present (frame count read from the header)": "Python reports the frame count the header declares, Kotlin checks only the bytes present; both accept the clip, so only the count differs.",
    "135169 bytes, one past the size check": "Python refuses the clip as oversize, Kotlin accepts it: the trainer refuses the input folder and the job ends as training_error (exit 2).",
}


def fmt_body(tag=1, channels=1, rate=16000, bits=16, extra=b""):
    block = channels * ((bits + 7) // 8)
    return struct.pack("<HHIIHH", tag, channels, rate, rate * block, block, bits) + extra


def chunk(name, body, size=None):
    return name + struct.pack("<I", len(body) if size is None else size) + body


def riff(*chunks, form=b"WAVE"):
    body = form + b"".join(chunks)
    return b"RIFF" + struct.pack("<I", len(body)) + body


def fmt(**fields):
    return chunk(b"fmt ", fmt_body(**fields))


def data(nbytes):
    return chunk(b"data", b"\x01" * nbytes)


def good():
    return riff(fmt(), data(16000))


def verdict(clip):
    """('read', frames) or ('refused', message) for a folder whose first wake clip is clip."""
    with tempfile.TemporaryDirectory() as tmp:
        root = ts.write_input(Path(tmp) / "input")
        (root / "wake" / "s00.wav").write_bytes(clip)
        try:
            clips = inputs.read_clips(root)
        except inputs.InputError as caught:
            return ("refused", str(caught))
        return ("read", clips["wake"][0].frames)


def check_row(case, name, clip, expected):
    """expected is a frame count the clip must be read with, or the fragment a refusal must contain."""
    with case.subTest(variant=name):
        got = verdict(clip)
        if isinstance(expected, int):
            case.assertEqual(("read", expected), got, f"'{name}' should be read with {expected} frames")
        else:
            case.assertEqual("refused", got[0], f"'{name}' should be refused, but was read with {got[1]}")
            case.assertIn(expected, got[1], f"'{name}' was refused for the wrong reason: {got[1]!r}")


def kotlin_agrees(got, kotlin):
    """True when a Python verdict matches a Kotlin value: a refusal, or the same frame count."""
    if kotlin == "refuse":
        return got[0] == "refused"
    return got == ("read", kotlin)


def format_rows():
    return (
        ("16 kHz mono 16-bit, 8000 frames", good(), 8000, 8000),
        ("44.1 kHz", riff(fmt(rate=44100), data(16000)), FORMAT, "refuse"),
        ("stereo", riff(fmt(channels=2), data(32000)), FORMAT, "refuse"),
        ("8-bit", riff(fmt(bits=8), data(8000)), FORMAT, "refuse"),
        ("8 kHz", riff(fmt(rate=8000), data(16000)), FORMAT, "refuse"),
        ("no frames", riff(fmt(), data(0)), EMPTY, "refuse"),
    )


def container_rows():
    return (
        ("float, format 3", riff(fmt(tag=3), data(16000)), UNREADABLE, "refuse"),
        ("WAVE_FORMAT_EXTENSIBLE 0xFFFE", riff(fmt(tag=0xFFFE, extra=b"\x16\x00" + bytes(22)), data(16000)), UNREADABLE, "refuse"),
        ("RIFF that is not WAVE", riff(fmt(), data(16000), form=b"AVI "), UNREADABLE, "refuse"),
        ("RIFF and WAVE tags only, 12 bytes", b"RIFF....WAVE", UNREADABLE, "refuse"),
        ("first 30 bytes of a good clip", good()[:30], UNREADABLE, "refuse"),
        ("fmt chunk size 0x7FFFFFFF", riff(chunk(b"fmt ", fmt_body(), size=0x7FFFFFFF), data(16000)), UNREADABLE, "refuse"),
    )


def data_length_rows():
    return (
        ("zero data bytes", riff(fmt(), data(0)), EMPTY, "refuse"),
        ("one data byte", riff(fmt(), data(1)), EMPTY, "refuse"),
        ("two data bytes, one frame", riff(fmt(), data(2)), 1, 1),
        ("odd data chunk of three bytes with a pad byte", riff(fmt(), chunk(b"data", b"\x01" * 3) + b"\0"), 1, 1),
        # Python's value is the frame count the header declares, not the frames present; Kotlin checks only the bytes present.
        ("data declared 3200 bytes, 1600 present (frame count read from the header)", riff(fmt(), chunk(b"data", b"\x01" * 1600, size=3200)), 1600, 800),
        ("data declared 3200 bytes, none present", riff(fmt(), chunk(b"data", b"", size=3200)), 1600, "refuse"),
    )


def fmt_rows():
    return (
        ("fmt chunk of 18 bytes", riff(chunk(b"fmt ", fmt_body(extra=b"\0\0")), data(16000)), 8000, 8000),
        ("fmt declares 12 bits (read as 2 bytes)", riff(fmt(bits=12), data(16000)), 8000, "refuse"),
    )


def size_rows():
    return (
        ("131072 bytes", riff(fmt(), data(131028)), 65514, 65514),
        ("131073 bytes", riff(fmt(), data(131029)), 65514, 65514),
        ("135168 bytes, the largest the size check passes", riff(fmt(), data(135124)), 67562, 67562),
        ("135169 bytes, one past the size check", riff(fmt(), data(135125)), OVERSIZE, 67562),
    )


ROW_GROUPS = (format_rows, container_rows, data_length_rows, fmt_rows, size_rows)


class WavVerdictTest(unittest.TestCase):
    def test_kotlin_test_bodies_fields_are_judged_as_the_kotlin_test_expects(self):
        """Catches a change to the rate, channel, width or ok checks that moves a clip the Kotlin test calls usable or unusable."""
        for name, clip, expected, _kotlin in format_rows():
            check_row(self, name, clip, expected)

    def test_containers_the_wave_module_cannot_read_are_refused(self):
        """Catches a change to the error handling that lets an unreadable or non-WAVE file escape as a crash instead of a refusal."""
        for name, clip, expected, _kotlin in container_rows():
            check_row(self, name, clip, expected)

    def test_data_length_rules(self):
        """Catches a change to the frame count rule, or to how a declared data size is read, for clips with 0 to 2 frames or a bad size."""
        self.assertEqual(44, len(riff(fmt(), data(0))), "test setup: a clip with no data is 44 bytes")
        for name, clip, expected, _kotlin in data_length_rows():
            check_row(self, name, clip, expected)

    def test_fmt_18_bytes_and_12_bit_fields(self):
        """Catches a change to how the fmt chunk's extra bytes or a 12-bit sample width are read, which the Python check reads as 2 bytes."""
        for name, clip, expected, _kotlin in fmt_rows():
            check_row(self, name, clip, expected)

    def test_size_cap_boundary(self):
        """Catches a move of the size cap: 131072 and 131073 bytes are read, 135168 is read, 135169 is refused as oversize."""
        self.assertEqual(131072, len(riff(fmt(), data(131028))), "test setup: 131072-byte clip")
        self.assertEqual(131073, len(riff(fmt(), data(131029))), "test setup: 131073-byte clip")
        self.assertEqual(135168, len(riff(fmt(), data(135124))), "test setup: 135168-byte clip")
        self.assertEqual(135169, len(riff(fmt(), data(135125))), "test setup: 135169-byte clip")
        for name, clip, expected, _kotlin in size_rows():
            check_row(self, name, clip, expected)

    def test_every_row_agrees_with_kotlin_or_is_listed(self):
        """Catches a row whose Python verdict or frame count differs from the Kotlin value and is not in KNOWN_DIFFERENCES."""
        for group in ROW_GROUPS:
            for name, clip, _expected, kotlin in group():
                if name in KNOWN_DIFFERENCES:
                    continue
                got = verdict(clip)
                with self.subTest(variant=name):
                    self.assertTrue(
                        kotlin_agrees(got, kotlin),
                        f"'{name}' differs from the Kotlin check: Python gave {got!r}, Kotlin gives {kotlin!r}. "
                        "List it in KNOWN_DIFFERENCES with its outcome, or fix the Python check.",
                    )

    def test_known_differences_are_real_rows_that_still_disagree(self):
        """Catches a KNOWN_DIFFERENCES name that matches no row, or a listed row that now agrees with the Kotlin value, so the list cannot go stale."""
        names = [row[0] for group in ROW_GROUPS for row in group()]
        self.assertEqual(len(names), len(set(names)), "two rows share a name, so a KNOWN_DIFFERENCES entry cannot tell them apart")
        rows = {row[0]: row for group in ROW_GROUPS for row in group()}
        for name, outcome in KNOWN_DIFFERENCES.items():
            with self.subTest(variant=name):
                self.assertIn(name, rows, f"KNOWN_DIFFERENCES names '{name}', which is no row in the table")
                self.assertTrue(outcome.strip(), f"'{name}' has no outcome sentence")
                _, clip, _, kotlin = rows[name]
                self.assertFalse(
                    kotlin_agrees(verdict(clip), kotlin),
                    f"'{name}' is listed as a difference but now agrees with the Kotlin check; remove it from KNOWN_DIFFERENCES",
                )


if __name__ == "__main__":
    unittest.main()
