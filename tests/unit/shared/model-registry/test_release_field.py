"""What the two model sources read from the registry to find an archive: the
upstream `release` that holds it, its `archive_name` (one entry per name over
both lists) and `hosted`, the mark of the models the server keeps a copy of.

Rules: tools/model_registry_fields.py (check_pin_fields, check_unique_archive).
Each refusal is planted in the committed text and has its nearest accepted
value beside it.

Run: python3 -m unittest discover -s tests/unit/shared/model-registry
"""
import re
import unittest

import model_registry_support as ts  # first: it puts tools/ on sys.path
import gen_model_registry as gmr
from keyword_support import KW_ID, KW_NAME, KW_SHA, SPEECH_IDS
from test_pin_field_refusals import plant

RELEASES = {"small": "asr-models", "tiny": "asr-models", "base": "asr-models",
            "medium": "asr-models", "parakeet": "asr-models", KW_ID: "kws-models"}


def all_entries(text=None):
    speech, keyword = gmr.check_registry(ts.models_text() if text is None else text)
    return speech + keyword


def with_release(eid, value):
    """The committed text with `value` (all after `release:`) in entry `eid`."""
    return plant(eid, f"    release: {RELEASES[eid]}\n", f"    release:{value}\n")


def line_in(text, eid, field):
    """The line number of `field` inside the entry `eid` of `text`."""
    lines = text.splitlines()
    start = lines.index(f"  - id: {eid}")
    return next(i + 1 for i in range(start, len(lines))
                if lines[i].startswith(f"    {field}:"))


class ReleaseTest(unittest.TestCase):
    def test_every_entry_names_the_release_that_holds_its_archive(self):
        self.assertEqual(RELEASES, {e["id"]: e.get("release") for e in all_entries()})

    def test_a_missing_release_is_refused_in_both_lists(self):
        for eid in ("parakeet", KW_ID):
            with self.subTest(id=eid):
                text = plant(eid, f"    release: {RELEASES[eid]}\n", "")
                msg = ts.refuses(text)
                self.assertIn("required field 'release' is missing", msg)
                start = text.splitlines().index(f"  - id: {eid}") + 1
                self.assertTrue(msg.startswith(f"entry '{eid}' line {start}: "), msg)

    def test_an_empty_release_is_refused(self):
        for eid in ("small", KW_ID):
            for value in ("", ' ""'):
                with self.subTest(id=eid, value=value):
                    text = with_release(eid, value)
                    self.assertEqual(
                        f"entry '{eid}' line {line_in(text, eid, 'release')}: "
                        f"field 'release' must be a non-empty scalar", ts.refuses(text))

    def test_a_malformed_release_is_refused(self):
        for eid in ("small", KW_ID):
            for value in ("Asr-models", "-asr", ".asr", "_asr", "asr/models", "asr models",
                          "asr-models?x=1", "a" * 65, "asr-mod\u00e8les", '"asr-models\\n"'):
                with self.subTest(id=eid, value=value):
                    text = with_release(eid, " " + value)
                    msg = ts.refuses(text)
                    self.assertTrue(msg.startswith(
                        f"entry '{eid}' line {line_in(text, eid, 'release')}: release '"), msg)
                    self.assertIn("must be a release tag", msg)

    def test_the_edges_of_the_rule_are_accepted(self):
        for value in ("a", "0", "a" * 64, "v1.0_2-a", "0.-_"):
            with self.subTest(value=value):
                by = {e["id"]: e for e in all_entries(with_release("tiny", " " + value))}
                self.assertEqual(value, by["tiny"]["release"])


class OneEntryPerArchiveTest(unittest.TestCase):
    """The server copy and the GitHub asset of an entry are found by its archive
    name, so two entries with one name could not be told apart."""

    def assert_shared(self, text, eid, name, first):
        first_line = line_in(text, first, "archive_name")
        self.assertEqual(
            f"entry '{eid}' line {line_in(text, eid, 'archive_name')}: archive_name "
            f"'{name}' is also the archive of entry '{first}' (line {first_line}); "
            f"it must be unique over both lists", ts.refuses(text))

    def test_two_speech_entries_with_one_archive_are_refused(self):
        extra = "\n".join(ts.entry_block("tiny")).replace("id: tiny", "id: extra")
        text = ts.models_text().replace("keyword_models:\n", extra + "\nkeyword_models:\n", 1)
        self.assert_shared(text, "extra", ts.entry("tiny")["archive_name"], "tiny")

    def test_two_keyword_entries_with_one_archive_are_refused(self):
        extra = "\n".join(ts.entry_block(KW_ID)).replace(f"id: {KW_ID}", "id: kws-extra")
        self.assert_shared(ts.models_text() + extra + "\n", "kws-extra", KW_NAME, KW_ID)

    def test_a_keyword_entry_with_the_archive_of_a_speech_entry_is_refused(self):
        tiny = ts.entry("tiny")
        # with its checksum too: a name without its own sha256 is refused earlier
        text = plant(KW_ID, KW_NAME, tiny["archive_name"]).replace(KW_SHA, tiny["sha256"])
        self.assert_shared(text, KW_ID, tiny["archive_name"], "tiny")

    def test_the_six_committed_names_are_six(self):
        self.assertEqual(6, len({e["archive_name"] for e in all_entries()}))


class HostedTest(unittest.TestCase):
    def test_the_server_keeps_exactly_the_two_offered_models_and_the_keyword_model(self):
        self.assertEqual({"small", "parakeet", KW_ID},
                         {e["id"] for e in all_entries() if e["hosted"]})
        self.assertNotIn("hosted stays false", ts.models_text())


class ReleaseInKotlinTest(unittest.TestCase):
    def test_the_field_and_every_value_stand_right_after_the_archive_name(self):
        with open(ts.GENERATED_KOTLIN, encoding="utf-8") as fh:
            text = fh.read()
        self.assertIn('    val archiveName: String = "",\n    val release: String = "",\n', text)
        self.assertEqual(
            [RELEASES[i] for i in SPEECH_IDS + [KW_ID]],
            re.findall(r'\n        archiveName = "[^"]+",\n        release = "([^"]+)",\n', text))


if __name__ == "__main__":
    unittest.main()
