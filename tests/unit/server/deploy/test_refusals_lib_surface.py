"""Pins for the refusals proof script surface.

No file of the proof names a helper that was removed, the library docstring keeps no
removed topic, and the constant reader returns the value of the named constant only,
never of a longer name that starts the same way. A Long declaration with its suffix
is read as its number.

Run: TMPDIR=<scratch> PYTHONDONTWRITEBYTECODE=1 python3 -B -m unittest discover -s tests/unit/server/deploy -p test_refusals_lib_surface.py
"""
import ast
import os
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.normpath(os.path.join(HERE, '..', '..', '..', '..'))
SCRIPTS = os.path.join(REPO, 'server', 'modules', 'deploy', 'scripts')
LIB_PATH = os.path.join(SCRIPTS, 'prove_refusals_lib.py')
SOURCE_PATH = os.path.join(SCRIPTS, 'prove_refusals_source.py')
JOB_PATH = os.path.join(SCRIPTS, 'prove_refusals_job.py')
E2E_PATH = os.path.join(SCRIPTS, 'prove_refusals_e2e.py')
PROOF_FILES = (LIB_PATH, SOURCE_PATH, JOB_PATH, E2E_PATH)
sys.path.insert(0, SCRIPTS)
import prove_refusals_lib as lib  # noqa: E402
import prove_refusals_source as source  # noqa: E402

REMOVED_NAMES = frozenset({
    'fetch_salt', 'login', 'register', 'admin_reset', 'resolve_install_code',
    'redact_json', '_mask', 'SECRET_KEYS', 'REDACTED', 'print_rate_limit_window',
    'b64_to_hex', 'INSTALL_CODE_ENV', 'connected', 'global_cap',
})
REMOVED_DOC_TOPICS = ('redact_json', 'salt', 'admin reset')


def _parse(path):
    with open(path, 'r', encoding='utf-8') as handle:
        return ast.parse(handle.read(), path)


def _names_used(tree):
    """Every name a tree defines, assigns, reads or reaches through an attribute."""
    used = set()
    for node in ast.walk(tree):
        if isinstance(node, ast.Name):
            used.add(node.id)
        elif isinstance(node, ast.Attribute):
            used.add(node.attr)
        elif isinstance(node, (ast.FunctionDef, ast.ClassDef)):
            used.add(node.name)
    return used


class RemovedHelpersStayRemoved(unittest.TestCase):
    """The removed names are gone from every proof file, and the docstring is clean."""

    def test_no_proof_file_names_a_removed_helper(self):
        for path in PROOF_FILES:
            with self.subTest(script=os.path.basename(path)):
                leftover = sorted(_names_used(_parse(path)) & REMOVED_NAMES)
                self.assertEqual(leftover, [],
                                 msg='%s still names %s' % (os.path.basename(path), leftover))

    def test_the_library_docstring_drops_the_removed_topics(self):
        doc = ast.get_docstring(_parse(LIB_PATH)) or ''
        for phrase in REMOVED_DOC_TOPICS:
            with self.subTest(topic=phrase):
                self.assertNotIn(phrase, doc, msg='the library docstring still names: ' + phrase)


class ConstantReaderMatchesTheExactName(unittest.TestCase):
    """_read_int_constant returns the value of the named constant only."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.path = os.path.join(self.tmp.name, 'Planted.kt')

    def tearDown(self):
        self.tmp.cleanup()

    def read(self, text, name='LOGIN_PER_ADDRESS'):
        with open(self.path, 'w', encoding='utf-8') as handle:
            handle.write(text)
        return source._read_int_constant(self.path, name)

    def test_a_longer_sibling_declared_first_does_not_match(self):
        text = ('internal const val LOGIN_PER_ADDRESS_X: Int = 5\n'
                'internal const val LOGIN_PER_ADDRESS: Int = 20\n')
        self.assertEqual(self.read(text), 20)

    def test_a_longer_sibling_declared_last_does_not_match(self):
        text = ('internal const val LOGIN_PER_ADDRESS: Int = 20\n'
                'internal const val LOGIN_PER_ADDRESS_X: Int = 5\n')
        self.assertEqual(self.read(text), 20)

    def test_only_a_longer_sibling_gives_none(self):
        self.assertIsNone(self.read('internal const val LOGIN_PER_ADDRESS_X: Int = 5\n'))

    def test_an_equals_sign_right_after_the_name_matches(self):
        self.assertEqual(self.read('const val LOGIN_PER_ADDRESS=20\n'), 20)

    def test_a_long_declaration_with_its_suffix_gives_its_number(self):
        self.assertEqual(self.read('const val PAIR_LIMIT: Long = 5L\n', 'PAIR_LIMIT'), 5)

    def test_the_library_reader_is_the_same_reader(self):
        self.assertIs(lib._read_int_constant, source._read_int_constant)


if __name__ == '__main__':
    unittest.main()
