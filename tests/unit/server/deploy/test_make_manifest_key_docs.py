"""Text pins for the two sentences that name scripts/make-manifest-key.sh in
docs/10-release-checklist.md: one in the first-release key step, one in the
rotation section's first step. Each sentence must sit once, in its own step.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p test_make_manifest_key_docs.py
"""
import os
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.normpath(os.path.join(HERE, '..', '..', '..', '..'))
CHECKLIST = os.path.join(ROOT, 'docs', '10-release-checklist.md')

FIRST_STEP = '- [ ] **owner** The two release keys exist'
FIRST_SENTENCE = ("The manifest key pair can be made with `scripts/make-manifest-key.sh --out PATH` "
                  "on the owner's machine only.")
ROTATION_STEP = '- [ ] **owner** Make the new Ed25519 key pair'
ROTATION_SENTENCE = ("The new pair can be made with `scripts/make-manifest-key.sh --out PATH` "
                     "on the owner's machine only.")


def step_block(text, start):
    """The bullet that opens with start, and its continuation lines, up to the
    next bullet, heading or blank line. None unless the bullet occurs once."""
    lines = text.split('\n')
    hits = [i for i, ln in enumerate(lines) if ln.startswith(start)]
    if len(hits) != 1:
        return None
    block = [lines[hits[0]]]
    for ln in lines[hits[0] + 1:]:
        if ln.startswith('- ') or ln.startswith('#') or ln.strip() == '':
            break
        block.append(ln)
    return '\n'.join(block)


def pin_problem(text, start, sentence):
    block = step_block(text, start)
    if block is None:
        return 'the step %r must occur once' % start
    if block.count(sentence) != 1:
        return 'the step %r must carry the sentence once' % start
    return None


class KeyPairSentencePins(unittest.TestCase):
    def setUp(self):
        with open(CHECKLIST, encoding='utf-8') as fh:
            self.text = fh.read()

    def test_first_release_step_carries_its_sentence(self):
        self.assertIsNone(pin_problem(self.text, FIRST_STEP, FIRST_SENTENCE))

    def test_rotation_first_step_carries_its_sentence(self):
        self.assertIsNone(pin_problem(self.text, ROTATION_STEP, ROTATION_SENTENCE))

    def test_a_removed_sentence_is_rejected(self):
        broken = self.text.replace(ROTATION_SENTENCE, '', 1)
        self.assertNotEqual(broken, self.text)
        self.assertIsNotNone(pin_problem(broken, ROTATION_STEP, ROTATION_SENTENCE))

    def test_a_sentence_naming_a_different_script_is_rejected(self):
        broken = self.text.replace('make-manifest-key.sh --out PATH', 'make-key.sh --out PATH', 1)
        self.assertNotEqual(broken, self.text)
        self.assertIsNotNone(pin_problem(broken, FIRST_STEP, FIRST_SENTENCE))


FALSE_CLAUSE_NEEDLES = ('No script in the repo makes the key', 'or prints its raw public key')
VERIFY_WORDS = 'verifies a test signature before publishing'
CLAUSE_OLD = 'requires; check that'
CLAUSE_VERBATIM = ('requires. No script in the repo makes the key or prints its raw public key; '
                   'check that')
CLAUSE_REWORDED = 'requires. No script in the repo makes the key; check that'


def clause_problem(text):
    """None unless the checklist holds none of the false clause's words."""
    for needle in FALSE_CLAUSE_NEEDLES:
        if needle in text:
            return 'the checklist still holds the false clause (%r)' % needle
    return None


class FalseClausePins(unittest.TestCase):
    def setUp(self):
        with open(CHECKLIST, encoding='utf-8') as fh:
            self.text = fh.read()

    def test_the_checklist_does_not_hold_the_false_clause(self):
        self.assertIsNone(clause_problem(self.text))

    def test_the_verify_words_stay_once(self):
        self.assertEqual(self.text.count(VERIFY_WORDS), 1)

    def test_the_clause_put_back_verbatim_is_rejected(self):
        broken = self.text.replace(CLAUSE_OLD, CLAUSE_VERBATIM, 1)
        self.assertNotEqual(broken, self.text)
        self.assertIsNotNone(clause_problem(broken))

    def test_the_clause_reworded_is_rejected(self):
        broken = self.text.replace(CLAUSE_OLD, CLAUSE_REWORDED, 1)
        self.assertNotEqual(broken, self.text)
        self.assertIsNotNone(clause_problem(broken))


if __name__ == '__main__':
    unittest.main()
