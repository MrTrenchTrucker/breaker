"""The `credit` field of a speech entry: the model's own name and maker.

The generator's five refusals (tools/model_registry_fields.py), one test each,
every one with its nearest accepted value as the control; the two committed
texts, letter for letter; and the Kotlin written from them.

The plants go into `tiny`, which carries no credit of its own, so a refusal can
only come from the planted line.

Run: python3 -m unittest discover -s tests/unit/shared/model-registry
"""
import os
import re
import tempfile
import unittest

import model_registry_support as ts  # first: it puts tools/ on sys.path
import gen_model_registry as gmr
import model_registry_fields as mrf
from keyword_support import KW_ID
from test_pin_field_refusals import plant

SMALL_CREDIT = "Zipformer (streaming, English) by k2-fsa"
PARAKEET_CREDIT = "Parakeet TDT 0.6B v3 by NVIDIA"

BLANK = "credit must not be blank or carry leading or trailing white space"
TOO_LONG = "credit is 81 characters long; at most 80 are allowed"
NOT_ASCII = "it must be one line of printable ASCII (0x20 to 0x7E)"
MISSING = "an offered entry needs a credit"
KEYWORD = "field 'credit' belongs to a speech entry only"


def tiny_with(credit_yaml):
    """The committed text with `credit_yaml` (all after `credit:`) in `tiny`."""
    return plant("tiny", "    offered: false\n",
                 f"    offered: false\n    credit:{credit_yaml}\n")


def tiny_credit(credit_yaml):
    """The credit the generator ships for `tiny` with that line planted."""
    by = {e["id"]: e for e in ts.check_models(tiny_with(credit_yaml))}
    return by["tiny"]["credit"]


def without_credit(eid):
    """The committed text whose entry `eid` has no credit line."""
    block = ts.entry_block(eid)
    kept = [l for l in block if not l.startswith("    credit:")]
    return ts.models_text().replace("\n".join(block), "\n".join(kept))


def keyword_with_credit():
    block = "\n".join(ts.entry_block(KW_ID))
    planted = block.replace("    size_bytes:", "    credit: X by Y\n    size_bytes:", 1)
    return ts.models_text().replace(block, planted)


def field_line(text, eid, field):
    """The line number of `field` inside the entry `eid` of `text`."""
    lines = text.splitlines()
    start = lines.index(f"  - id: {eid}")
    return next(i + 1 for i in range(start, len(lines))
                if lines[i].startswith(f"    {field}:"))


def direct(credit):
    """The check itself, for a character the YAML reader never lets through."""
    raw = {"credit": credit}
    return mrf.check_credit(raw, True, "entry 'x' ", lambda f: 7, raw.get)


class CreditRefusalTest(unittest.TestCase):
    def assert_refused(self, text, eid, reason, line_field="credit"):
        msg = ts.refuses(text)
        self.assertIn(reason, msg)
        line = field_line(text, eid, line_field)
        self.assertTrue(msg.startswith(f"entry '{eid}' line {line}: "), msg)

    def test_a_blank_credit_or_white_space_at_an_end_is_refused(self):
        for value in ("", ' ""', ' "   "', ' " X by Y"', ' "X by Y "',
                      ' "\\tX by Y"', ' "X by Y\\n"'):
            with self.subTest(credit=value):
                self.assert_refused(tiny_with(value), "tiny", BLANK)
        self.assertEqual("X by Y", tiny_credit(' "X by Y"'))

    def test_a_credit_of_81_characters_is_refused_and_80_is_accepted(self):
        self.assert_refused(tiny_with(" " + "x" * 81), "tiny", TOO_LONG)
        self.assertEqual("x" * 80, tiny_credit(" " + "x" * 80))

    def test_a_space_inside_the_text_counts_towards_the_80(self):
        text = "x " + "x" * 79
        self.assertEqual(81, len(text))
        self.assert_refused(tiny_with(" " + text), "tiny", TOO_LONG)
        self.assertEqual(text[:80], tiny_credit(" " + text[:80]))

    def test_a_character_outside_printable_ascii_is_refused(self):
        for value, code in ((" X \u2013 Y", "U+2013"), (" X\u00e9 by Y", "U+00E9"),
                            (' "X\\tby Y"', "U+0009"), (' "X\\nby Y"', "U+000A")):
            with self.subTest(credit=value):
                text = tiny_with(value)
                self.assert_refused(text, "tiny", f"credit holds {code}; {NOT_ASCII}")
        # every printable character, in two parts because of the length limit
        for part in (range(0x21, 0x50), range(0x50, 0x7F)):
            text = "x " + "".join(chr(c) for c in part)
            quoted = text.replace("\\", "\\\\").replace('"', '\\"')
            self.assertEqual(text, tiny_credit(f' "{quoted}"'))

    def test_the_last_of_80_characters_is_checked_too(self):
        for char, code in (("\u00e9", "U+00E9"), ("\u2013", "U+2013")):
            with self.subTest(char=code):
                text = "x" * 79 + char
                self.assertEqual(80, len(text))
                self.assert_refused(tiny_with(" " + text), "tiny",
                                    f"credit holds {code}; {NOT_ASCII}")
        self.assertEqual("x" * 79 + "~", tiny_credit(" " + "x" * 79 + "~"))

    def test_a_credit_written_as_a_block_follows_the_same_rules(self):
        # only the reason and the entry are asked for: the line of a block is
        # found by the generator's own reader of lines, not by this rule
        for value, reason in ((" |\n      X by Y", BLANK),
                              (" |-\n      X\n      by Y", f"credit holds U+000A; {NOT_ASCII}")):
            with self.subTest(credit=value):
                msg = ts.refuses(tiny_with(value))
                self.assertIn(reason, msg)
                self.assertTrue(msg.startswith("entry 'tiny' line "), msg)
        self.assertEqual("X by Y", tiny_credit(" >-\n      X\n      by Y"))

    def test_the_two_edges_of_printable_ascii_in_the_check_itself(self):
        for char, code in (("\x1f", "U+001F"), ("\x7f", "U+007F")):
            with self.subTest(char=code):
                with self.assertRaises(ts.RegistryError) as refused:
                    direct(f"X{char}Y")
                self.assertEqual(f"entry 'x' line 7: credit holds {code}; {NOT_ASCII}",
                                 str(refused.exception))
        self.assertEqual("X ~Y", direct("X ~Y"))

    def test_an_offered_entry_without_a_credit_is_refused(self):
        for eid in ("small", "parakeet"):
            with self.subTest(id=eid):
                self.assert_refused(without_credit(eid), eid, MISSING, "offered")
        # an entry that is not offered may leave it out, and may carry it
        by = {e["id"]: e for e in ts.check_models(ts.models_text())}
        self.assertFalse(by["tiny"]["offered"])
        self.assertIsNone(by["tiny"]["credit"])
        self.assertEqual("X by Y", tiny_credit(" X by Y"))

    def test_a_keyword_entry_with_a_credit_is_refused(self):
        self.assert_refused(keyword_with_credit(), KW_ID, KEYWORD)
        keyword = gmr.check_registry(ts.models_text())[1]
        self.assertEqual([KW_ID], [e["id"] for e in keyword])
        self.assertNotIn("credit", keyword[0])

    def test_a_credit_that_is_not_one_text_is_refused(self):
        self.assert_refused(tiny_with(" [X, Y]"), "tiny",
                            "field 'credit' must be a non-empty scalar")

    def test_a_refused_credit_writes_no_file(self):
        plants = {BLANK: tiny_with(""), TOO_LONG: tiny_with(" " + "x" * 81),
                  NOT_ASCII: tiny_with(" X \u2013 Y"),
                  MISSING: without_credit("parakeet"), KEYWORD: keyword_with_credit()}
        for reason, text in plants.items():
            with self.subTest(reason=reason), tempfile.TemporaryDirectory() as tmp:
                source = os.path.join(tmp, "models.yaml")
                target = os.path.join(tmp, "ModelRegistry.kt")
                with open(source, "w", encoding="utf-8") as fh:
                    fh.write(text)
                with self.assertRaisesRegex(ts.RegistryError, re.escape(reason)):
                    gmr.generate(source, target)
                self.assertFalse(os.path.exists(target))


class CommittedCreditTest(unittest.TestCase):
    def setUp(self):
        with open(ts.GENERATED_KOTLIN, encoding="utf-8") as fh:
            self.kotlin = fh.read()

    def block(self, const):
        return re.search(rf"    val {const}: ModelEntry = ModelEntry\(.*?\n    \)\n",
                         self.kotlin, re.S).group(0)

    def test_the_two_credits_are_these_exact_texts(self):
        by = {e["id"]: e["credit"] for e in ts.check_models(ts.models_text())}
        self.assertEqual({"small": SMALL_CREDIT, "tiny": None, "base": None,
                          "medium": None, "parakeet": PARAKEET_CREDIT}, by)

    def test_the_committed_kotlin_carries_both_as_the_last_argument(self):
        self.assertIn("    val credit: String? = null,\n) {", self.kotlin)
        for const, text in (("SMALL", SMALL_CREDIT), ("PARAKEET", PARAKEET_CREDIT)):
            with self.subTest(const=const):
                self.assertTrue(self.block(const).endswith(
                    f',\n        credit = "{text}",\n    )\n'), self.block(const)[-160:])
        self.assertEqual(2, self.kotlin.count("        credit = "))

    def test_a_credit_reaches_the_kotlin_escaped(self):
        entries = ts.check_models(tiny_with(' "$X \\"by\\" \\\\Y"'))
        self.assertIn('        credit = "\\$X \\"by\\" \\\\Y",\n    )',
                      gmr.render_kotlin(entries))


if __name__ == "__main__":
    unittest.main()
