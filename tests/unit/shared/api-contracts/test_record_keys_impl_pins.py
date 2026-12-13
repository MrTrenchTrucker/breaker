"""Text pins for RecordKeysImpl, the crypto module's implementation of the core RecordKeys port.

Standard library only. The Kotlin source is read as text with // and /* */ comments blanked out first,
so a sentence in a comment is not a hit. What the unit tests cannot see is pinned here: the port logs
nothing, starts no thread and takes no lock, builds its frame and associated data only through the
shared RecordFrame, wipes the stored keys in a finally block, and zeroes the version 0 plaintext.
"""
import os
import re
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = HERE
for _ in range(4):
    ROOT = os.path.dirname(ROOT)

IMPL_PATH = os.path.join(
    ROOT, "android", "modules", "crypto", "src", "main", "kotlin",
    "dev", "breaker", "dictation", "crypto", "RecordKeysImpl.kt",
)


def code_of(path):
    with open(path, "r", encoding="utf-8") as f:
        text = f.read()
    return re.sub(r"//[^\n]*", " ", re.sub(r"(?s)/\*.*?\*/", " ", text))


class RecordKeysImplPinsTest(unittest.TestCase):
    def setUp(self):
        self.code = code_of(IMPL_PATH)

    def test_it_implements_the_core_port(self):
        self.assertRegex(self.code, r"\bclass RecordKeysImpl\(", "RecordKeysImpl.kt: the class is missing")
        self.assertIn(") : RecordKeys {", self.code, "RecordKeysImpl must implement the core RecordKeys port")

    def test_it_logs_nothing_and_uses_no_thread_or_lock(self):
        for word in ("Log.", "println", "print(", "Logger", "Timber", "Thread", "synchronized",
                     "ReentrantLock", "CountDownLatch", "printStackTrace"):
            self.assertFalse(word in self.code, "RecordKeysImpl.kt must not contain " + word)

    def test_the_frame_and_the_aad_come_only_from_the_shared_record_frame(self):
        self.assertIn("RecordFrame.join(", self.code, "the frame must be joined by RecordFrame.join")
        self.assertIn("RecordFrame.split(", self.code, "the frame must be split by RecordFrame.split")
        self.assertGreaterEqual(self.code.count("RecordFrame.aad("), 3, "every member must build its AAD by RecordFrame.aad")
        self.assertNotRegex(self.code, r'"\\n"', "RecordKeysImpl must not build the AAD by hand")
        self.assertFalse("getEncoder" in self.code, "RecordKeysImpl must not base64-encode a frame by hand")

    def test_the_stored_keys_are_wiped_in_a_finally_block(self):
        found = re.search(r"\}\s*finally\s*\{\s*stored\.wipe\(\)\s*\}", self.code)
        self.assertIsNotNone(found, "withKeys must wipe the stored keys in a finally block")

    def test_the_version_0_plaintext_is_zeroed(self):
        found = re.search(r"\}\s*finally\s*\{\s*plain\.fill\(0\)\s*\}", self.code)
        self.assertIsNotNone(found, "reseal must zero the version 0 plaintext in a finally block")

    def test_no_exception_escapes(self):
        self.assertGreaterEqual(
            len(re.findall(r"catch \(_: Exception\)", self.code)), 2,
            "both the key read and the member body must catch every exception",
        )


if __name__ == "__main__":
    unittest.main()
