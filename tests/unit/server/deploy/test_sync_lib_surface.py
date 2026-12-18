"""Surface pins for the shared account library as the sync scripts use it.

The signature of each library function the sync scripts call equals its parameter list in
the contract. An AST scan of the sync scripts shows that every lib.<name> use is an
allowed name, that every lib.http call passes the base as its leading argument, and that the
key-derivation and bootstrap calls pass the helper as their leading argument.
"""

import ast
import inspect
import unittest

from test_sync_e2e_script import SCRIPTS
import prove_account_lib as lib

SCRIPT_FILES = ("prove_sync_e2e.py", "prove_sync_lib.py", "prove_sync_checks.py",
                "prove_sync_refusals.py")
NO_DEFAULT = inspect.Parameter.empty
FUNCTIONS = {
    "http": [("base", NO_DEFAULT), ("method", NO_DEFAULT), ("path", NO_DEFAULT),
             ("body", None), ("token", None)],
    "kdf": [("helper", NO_DEFAULT), ("password", NO_DEFAULT), ("salt_hex", NO_DEFAULT),
            ("params", None)],
    "bootstrap": [("helper", NO_DEFAULT), ("kek_hex", NO_DEFAULT)],
    "to_b64": [("hex_str", NO_DEFAULT)],
    "from_b64": [("b64_str", NO_DEFAULT)],
    "new_salt": [],
}
CONSTANTS = ("KDF_PARAMS", "KDF_VERSION", "PASSWORD", "NODE_MIN")
ALLOWED = frozenset(FUNCTIONS) | frozenset(CONSTANTS)


def _is_named(node, name):
    if isinstance(node, ast.Name):
        return node.id == name
    if isinstance(node, ast.Attribute):
        return node.attr == name
    return False


def lib_uses(source):
    """(lib names used, lib.http calls not passing the base leading, helper-leading misses)."""
    names, bad_http, bad_helper = set(), [], []
    for node in ast.walk(ast.parse(source)):
        if isinstance(node, ast.Attribute) and isinstance(node.value, ast.Name) \
                and node.value.id == "lib":
            names.add(node.attr)
        if isinstance(node, ast.Call) and isinstance(node.func, ast.Attribute) \
                and isinstance(node.func.value, ast.Name) and node.func.value.id == "lib":
            leading = node.args[0] if node.args else None
            if node.func.attr == "http" and not _is_named(leading, "base"):
                bad_http.append(node.lineno)
            if node.func.attr in ("kdf", "bootstrap") and not _is_named(leading, "helper"):
                bad_helper.append(node.lineno)
    return names, bad_http, bad_helper


def script_sources():
    return {name: (SCRIPTS / name).read_text(encoding="utf-8") for name in SCRIPT_FILES}


class LibrarySignatures(unittest.TestCase):
    def test_each_function_matches_the_contract_parameter_list(self):
        for name, expected in FUNCTIONS.items():
            with self.subTest(name=name):
                params = inspect.signature(getattr(lib, name)).parameters.values()
                self.assertEqual([(p.name, p.default) for p in params], expected)

    def test_each_constant_exists(self):
        for name in CONSTANTS:
            with self.subTest(name=name):
                self.assertTrue(hasattr(lib, name))


class ScriptCallShapes(unittest.TestCase):
    def test_every_lib_name_the_scripts_use_is_allowed(self):
        used = set()
        for source in script_sources().values():
            used |= lib_uses(source)[0]
        self.assertEqual(sorted(used - ALLOWED), [])
        self.assertEqual(sorted(name for name in used if not hasattr(lib, name)), [])

    def test_the_scan_sees_the_calls_it_checks(self):
        used = set()
        for source in script_sources().values():
            used |= lib_uses(source)[0]
        self.assertTrue({"http", "kdf", "bootstrap"} <= used)

    def test_every_lib_http_call_passes_the_base_first(self):
        for name, source in script_sources().items():
            with self.subTest(file=name):
                self.assertEqual(lib_uses(source)[1], [])

    def test_kdf_and_bootstrap_take_the_helper_first(self):
        for name, source in script_sources().items():
            with self.subTest(file=name):
                self.assertEqual(lib_uses(source)[2], [])


class ScannerControls(unittest.TestCase):
    def test_a_swapped_http_call_is_flagged(self):
        self.assertEqual(lib_uses("lib.http(method, self.base, path)")[1], [1])
        self.assertEqual(lib_uses("lib.http(self.base, method, path)")[1], [])

    def test_an_unknown_name_is_flagged(self):
        self.assertEqual(lib_uses("lib.no_such_name()")[0] - ALLOWED, {"no_such_name"})


if __name__ == "__main__":
    unittest.main()
