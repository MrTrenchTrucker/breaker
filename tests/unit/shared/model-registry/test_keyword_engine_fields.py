"""The file names and unpack limits of the keyword model, as registry data.

A keyword entry may carry the four `files_*` names and the five `limit_*`
values, under the rules of a speech entry (tools/model_registry_engine.py). The
other engine fields stay refused there. The committed values are the ones the
phone's speech module used for this model before they moved here; they are
written out below.

Run: python3 -m unittest discover -s tests/unit/shared/model-registry
"""
import re
import unittest

import model_registry_support as ts  # first: it puts tools/ on sys.path
import gen_model_registry as gmr
from keyword_support import KW_ID
from test_pin_field_refusals import plant

FILES = {"files_encoder": "encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
         "files_decoder": "decoder-epoch-12-avg-2-chunk-16-left-64.onnx",
         "files_joiner": "joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
         "files_tokens": "tokens.txt"}
LIMITS = {"limit_entry_bytes": 16777216, "limit_written_bytes": 8388608,
          "limit_stream_bytes": 33554432, "limit_entries": 32, "limit_depth": 4}


def keyword(text=None):
    """The one converted keyword entry of `text` (the committed text by default)."""
    return gmr.check_registry(ts.models_text() if text is None else text)[1][0]


def without(prefix):
    """The committed text whose keyword entry has no `prefix` line."""
    block = ts.entry_block(KW_ID)
    kept = [l for l in block if not l.startswith("    " + prefix)]
    return ts.models_text().replace("\n".join(block), "\n".join(kept))


class KeywordEngineDataTest(unittest.TestCase):
    def test_the_keyword_entry_carries_the_four_names_and_the_five_limits(self):
        entry = keyword()
        self.assertEqual((FILES, LIMITS), (entry.get("files"), entry.get("limits")))

    def test_the_generated_kotlin_carries_them_and_nothing_else_of_the_engine(self):
        with open(ts.GENERATED_KOTLIN, encoding="utf-8") as fh:
            block = re.search(r"    val KWS_GIGASPEECH_3M: ModelEntry = ModelEntry\(.*?\n    \)\n",
                              fh.read(), re.S).group(0)
        self.assertTrue(block.endswith(
            "        assetId = 166405338L,\n"
            '        files = ModelFiles(encoder = "encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx", '
            'decoder = "decoder-epoch-12-avg-2-chunk-16-left-64.onnx", '
            'joiner = "joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx", tokens = "tokens.txt"),\n'
            "        limits = ModelLimits(maxEntryBytes = 16777216L, maxWrittenBytes = 8388608L, "
            "maxStreamBytes = 33554432L, maxEntries = 32, maxDepth = 4),\n"
            "    )\n"), block)


class KeywordEngineRuleTest(unittest.TestCase):
    def assert_refused(self, text, reason):
        msg = ts.refuses(text)
        self.assertIn(reason, msg)
        self.assertTrue(msg.startswith(f"entry '{KW_ID}' line "), msg)

    def test_a_part_of_a_group_is_refused_and_a_whole_group_may_be_left_out(self):
        for field in (*FILES, *LIMITS):
            with self.subTest(dropped=field):
                self.assert_refused(without(field + ":"), f"are given in part; missing: {field}")
        neither = without("files_").replace("\n".join(
            l for l in ts.entry_block(KW_ID) if l.startswith("    limit_")) + "\n", "")
        self.assertNotIn("files", keyword(neither))
        self.assertNotIn("limits", keyword(neither))

    def test_a_name_that_is_not_a_plain_file_name_is_refused(self):
        for bad, reason in (("models/tokens.txt", "must be a plain file name"),
                            ("..", "must be a plain file name"),
                            ('""', "must be a non-empty file name")):
            with self.subTest(name=bad):
                self.assert_refused(plant(KW_ID, "files_tokens: tokens.txt",
                                          f"files_tokens: {bad}"), reason)

    def test_the_limit_rules_of_a_speech_entry_hold(self):
        for old, new, reason in (
                ("limit_depth: 4", "limit_depth: 0", "must be a positive integer"),
                ("limit_stream_bytes: 33554432", "limit_stream_bytes: 17626722",
                 "is below the pinned size_bytes 17626723"),
                ("limit_entry_bytes: 16777216", "limit_entry_bytes: 33554433",
                 "is below limit_entry_bytes 33554433"),
                ("limit_written_bytes: 8388608", "limit_written_bytes: 33554433",
                 "is below limit_written_bytes 33554433")):
            with self.subTest(planted=new):
                self.assert_refused(plant(KW_ID, old, new), reason)
        edge = keyword(plant(KW_ID, "limit_stream_bytes: 33554432", "limit_stream_bytes: 17626723"))
        self.assertEqual(17626723, edge["limits"]["limit_stream_bytes"])

    def test_the_other_engine_fields_stay_refused(self):
        for key in ("model_type: x", "language: en", "default: false", "notice: hello"):
            with self.subTest(key=key):
                self.assert_refused(
                    plant(KW_ID, "    size_bytes:", f"    {key}\n    size_bytes:"),
                    f"field '{key.split(':')[0]}' belongs to a speech entry only")


if __name__ == "__main__":
    unittest.main()
