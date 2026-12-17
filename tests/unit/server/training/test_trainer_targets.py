"""Catches the trainer's target and vocab_size rules going wrong: the phrase-token and blank
checks and their order, the id-zero rule for the vocabulary size, the disambiguation and
malformed lines of tokens.txt, and the order of the wake and send target ids.

Run: python3 -B -m unittest discover -s tests/unit/server/training
"""

import unittest

import trainer_support as ts
from breaker_trainer import phrases, pipeline

PHRASE_MISSING = "the base tokens.txt lacks a phrase token"
BLANK_MISSING = "the base tokens.txt has no <blk>"
TWICE = "tokens.txt lists a token twice"

# Layout of ts.tokens_text() with nothing dropped. Ids run from 0 (<blk>) up to 15, in this order:
#   0 <blk>    1 <sos/eos>  2 <unk>    3 '       4 A       5 ER      6 K       7 M
#   8 NE       9 RE        10 WB+AND  11 WB+B   12 WB+GO  13 WB+I   14 WB+THE  15 S
# WB stands for the word-marker character, written as letters so this file stays ASCII.
WAKE_IDS = [11, 9, 4, 6, 5, 11, 9, 4, 6, 5]
SEND_IDS = [10, 13, 3, 7, 12, 8]


def _raised_message(test, text):
    """The message of the ValueError that phrase_targets raises for this tokens.txt text."""
    with test.assertRaises(ValueError) as ctx:
        pipeline.phrase_targets(text)
    return str(ctx.exception)


def _shifted_up_by_one():
    """tokens_text() with every id one higher, so id 0 is absent from the listing."""
    lines = ts.tokens_text().splitlines()
    return "".join(f"{line.rsplit(' ', 1)[0]} {i}\n" for i, line in enumerate(lines, start=1))


class TargetErrorsTest(unittest.TestCase):
    def test_a_missing_phrase_token_raises_the_phrase_message_for_each_token(self):
        """Catches a tokens.txt missing any one phrase token being accepted, or named as another problem."""
        refused = 0
        for token in sorted(phrases.PHRASE_TOKENS):
            with self.subTest(dropped=token):
                message = _raised_message(self, ts.tokens_text(drop=token))
                self.assertEqual(PHRASE_MISSING, message, f"dropping the phrase token {token!r} must name the phrase token")
                refused += 1
        self.assertEqual(len(phrases.PHRASE_TOKENS), refused, "not every missing phrase token was refused")

    def test_a_text_with_every_phrase_token_but_no_blank_raises_the_blank_message(self):
        """Catches a tokens.txt with no <blk> being accepted, or named as a phrase-token problem."""
        message = _raised_message(self, ts.tokens_text(drop="<blk>"))
        self.assertEqual(BLANK_MISSING, message, "a tokens.txt with every phrase token but no <blk> must name the blank token")

    def test_the_phrase_message_comes_before_the_blank_message(self):
        """Catches the two checks running in the wrong order: with neither a phrase token nor <blk>, the phrase message wins."""
        message = _raised_message(self, "<sos/eos> 1\n<unk> 2\n")
        self.assertEqual(PHRASE_MISSING, message, "with no phrase token and no <blk>, the phrase-token check must run first")

    def test_empty_text_raises_the_phrase_message(self):
        """Catches an empty tokens.txt getting past the checks, or being named as a blank-token problem."""
        self.assertEqual(PHRASE_MISSING, _raised_message(self, ""), "an empty tokens.txt must name the phrase token")

    def test_a_token_listed_twice_is_refused_through_phrase_targets(self):
        """Catches a repeated token accepted by phrase_targets, which must pass the token_ids refusal on."""
        message = _raised_message(self, ts.tokens_text() + "A 99\n")
        self.assertEqual(TWICE, message, "a token listed twice must be refused with the duplicate-token message")


class VocabSizeTest(unittest.TestCase):
    def test_vocab_size_with_id_zero_present_equals_the_real_token_count(self):
        """Catches the vocab_size formula dropping the id-zero term when <blk> sits at id 0."""
        targets = pipeline.phrase_targets(ts.tokens_text())
        # All 16 lines are real tokens and id 0 is among them: 16 - 1 + 1 = 16.
        self.assertEqual(16, targets.vocab_size, "with <blk> at id 0 the vocab size must be 16 - 1 + 1")

    def test_vocab_size_with_id_zero_absent_is_one_more_than_the_real_token_count(self):
        """Catches the id-zero term being applied when id 0 is not in use: the size must then be the count plus one."""
        targets = pipeline.phrase_targets(_shifted_up_by_one())
        # All 16 lines are real, ids 1 to 16, id 0 absent: 16 - 0 + 1 = 17.
        self.assertEqual(17, targets.vocab_size, "with no id 0 the vocab size must be 16 - 0 + 1")

    def test_disambiguation_lines_are_left_out_of_the_count(self):
        """Catches the #N disambiguation lines (#0 and #12) being counted as real tokens."""
        targets = pipeline.phrase_targets(ts.tokens_text() + "#0 0\n#12 40\n")
        # The two # lines are not real, so the count stays 16 - 1 + 1 = 16. Counted, it would be 18.
        self.assertEqual(16, targets.vocab_size, "the #0 and #12 lines must not change vocab_size")

    def test_lines_without_a_numeric_last_field_are_ignored(self):
        """Catches malformed tokens.txt lines (no space, or a last field that is not all digits) being read as tokens."""
        text = ts.tokens_text() + "nospace\nX y\nX 1x\nY \n"
        ids = phrases.token_ids(text)
        for bad in ("nospace", "X", "Y"):
            self.assertNotIn(bad, ids, f"the malformed line for {bad!r} was read as a token")
        self.assertEqual(16, pipeline.phrase_targets(text).vocab_size, "malformed lines must not change vocab_size")


class TargetOrderTest(unittest.TestCase):
    def test_wake_and_send_targets_are_the_ids_in_phrase_order_with_repeats_kept(self):
        """Catches the wake or send target list being sorted, reordered, or de-duplicated."""
        text = ts.tokens_text()
        targets = pipeline.phrase_targets(text)
        ids = phrases.token_ids(text)
        self.assertEqual([ids[t] for t in phrases.WAKE], targets.wake, "wake targets must be the ids of WAKE in order")
        self.assertEqual([ids[t] for t in phrases.SEND], targets.send, "send targets must be the ids of SEND in order")
        # Literal from the layout comment: the repeated word-marker B and the repeated RE, A, K, ER keep both positions.
        self.assertEqual(WAKE_IDS, targets.wake, "wake targets differ from the hand-computed ids")
        self.assertEqual(SEND_IDS, targets.send, "send targets differ from the hand-computed ids")


if __name__ == "__main__":
    unittest.main()
