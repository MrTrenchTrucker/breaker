"""More tests of the dictation proof: a break of the poll's token check, and a guard on what the
script files print. Both reuse the helpers of test_dictation_e2e_script.py.
"""

import ast
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))  # the fixtures sit beside this file; a run under -I skips the script folder
import test_dictation_e2e_script as base  # noqa: E402

WORDS = base.SECRET_WORDS + ("priv", "secret", "verifier", "kek", "password")
OUTPUT_CALLS = ("print", "emit", "write", "format")


def _spelled(part):
    """The word a node spells when it names something: a name, an attribute, or the key of a subscript."""
    if isinstance(part, ast.Name):
        return part.id
    if isinstance(part, ast.Attribute):
        return part.attr
    if isinstance(part, ast.Subscript) and isinstance(part.slice, ast.Constant) and isinstance(part.slice.value, str):
        return part.slice.value
    return ""


def leaks_in(source):
    """Every secret-looking name, attribute or key that reaches an output call (print, emit, write, format).
    Fixed sentences are plain strings, which are not looked at; only what names a value is."""
    found = []
    for node in ast.walk(ast.parse(source)):
        if not isinstance(node, ast.Call):
            continue
        called = node.func.id if isinstance(node.func, ast.Name) else getattr(node.func, "attr", "")
        if called in OUTPUT_CALLS:
            for arg in list(node.args) + [k.value for k in node.keywords]:
                found += [_spelled(p) for p in ast.walk(arg) if any(w in _spelled(p).lower() for w in WORDS)]
    return found


@unittest.skipUnless(base.NODE_OK, base.SKIP_NODE)
class DictationPollTokenBreak(unittest.TestCase):
    longMessage = False

    def test_a_random_token_accepted_on_the_poll_fails_the_get_line(self):
        """Catches a wrong-token check whose poll half cannot fail: the server answers a random token on the poll."""
        server = base.FakeDictationServer(base.PASSWORD, str(base.HELPER), "node")
        self.addCleanup(server.stop)
        server.breaks = {"wrong_token_accepted_get"}
        server.start()
        proc = base._run(server.base)
        self.assertEqual(proc.returncode, 1, base._where(proc))
        self.assertEqual(base._line(proc, "wrong-token-refused"), "FAIL wrong-token-refused: GET answered HTTP 200",
                         base._where(proc))
        for name in base.CHECKS[:-1]:
            self.assertEqual(base._line(proc, name), "PASS " + name, base._where(proc))
        self.assertEqual(base._last(proc), "RESULT FAIL", base._where(proc))


class DictationOutputGuard(unittest.TestCase):
    longMessage = False

    def test_planted_leaks_are_found_and_clean_calls_are_not(self):
        """Catches a leak guard that sees only a bare name: a subscript, an attribute, an f-string or an emit argument must be found."""
        for code in ("print(ctx['password'])", "print(login.token)", 'dl.emit("x", "FAIL", ctx["user_token"])',
                     "sys.stderr.write(secret_key)", "print(f\"{ctx['owner_priv']}\")", "print('%s' % kdf['verifier_hex'])"):
            with self.subTest(code=code):
                self.assertTrue(leaks_in(code), "dictation proof: the guard missed " + code)
        for code in ("print('RESULT PASS')", "dl.emit(name, status, reason)", "print(note)", "sys.stdout.write('x')"):
            with self.subTest(code=code):
                self.assertEqual(leaks_in(code), [], "dictation proof: the guard flagged " + code)

    def test_the_script_files_print_no_secret_expression(self):
        """Catches a script or lib line that prints, emits or formats a secret-looking name, attribute or key."""
        for path in (base.SCRIPT, base.LIB):
            self.assertTrue(path.is_file() and path.stat().st_size > 0, "dictation proof: %s is missing" % path.name)
            with self.subTest(file=path.name):
                self.assertEqual(leaks_in(path.read_text()), [], "dictation proof: %s prints a secret expression" % path.name)


if __name__ == "__main__":
    unittest.main()
