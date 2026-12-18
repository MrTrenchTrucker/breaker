"""No long key-shaped string literal in the sync proof scripts, the sync fake or the sync tests.

The scan reads the AST of each file and flags a string constant of 36 or more characters
from the base64-like alphabet. Control sources prove that the scanner flags a planted
literal and ignores short or spaced strings.
"""

import ast
import re
import unittest

from test_sync_e2e_script import HERE, SCRIPTS

LONG = re.compile(r"[A-Za-z0-9_+/=-]{36,}")


def long_literal_lines(source):
    hits = []
    for node in ast.walk(ast.parse(source)):
        if isinstance(node, ast.Constant) and isinstance(node.value, str) \
                and LONG.fullmatch(node.value):
            hits.append(node.lineno)
    return hits


def scanned_files():
    return (sorted(SCRIPTS.glob("prove_sync_*.py"))
            + sorted(HERE.glob("sync_fake*.py"))
            + sorted(HERE.glob("test_sync_*.py")))


class NoLongLiterals(unittest.TestCase):
    def test_the_scan_covers_the_new_files(self):
        names = {path.name for path in scanned_files()}
        for name in ("prove_sync_e2e.py", "sync_fake.py", "test_sync_no_long_literals.py"):
            with self.subTest(file=name):
                self.assertIn(name, names)

    def test_no_scanned_file_has_a_long_literal(self):
        for path in scanned_files():
            with self.subTest(file=path.name):
                self.assertEqual(long_literal_lines(path.read_text(encoding="utf-8")), [])


class ScannerControls(unittest.TestCase):
    def test_the_scanner_flags_a_planted_literal(self):
        planted = "value = '%s'\n" % ("a1" * 20)
        self.assertEqual(long_literal_lines(planted), [1])

    def test_the_scanner_ignores_short_and_spaced_strings(self):
        self.assertEqual(long_literal_lines("x = 'a' * 3\ny = 'ab cd ' * 10\n"), [])


if __name__ == "__main__":
    unittest.main()
