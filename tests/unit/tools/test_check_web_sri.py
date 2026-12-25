#!/usr/bin/env python3
"""Tests for tools/check_web_sri.py - the served-tree integrity gate.

Each mutant breaks the protected behaviour on purpose and the check must name it; the real tree is
clean before and after. Mutants:
  a served module missing from the import map
  a map hash that does not match the served file
  the entry script tag's integrity removed
  unsafe-inline allowed by the CSP
  the map's own hash removed from the CSP script-src
  the map naming a module the served tree does not hold

Run: python3 tests/unit/tools/test_check_web_sri.py
"""

import importlib.util
import os
import re
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(HERE)))
CHECK_PATH = os.path.join(ROOT, "tools", "check_web_sri.py")

_spec = importlib.util.spec_from_file_location("check_web_sri_under_test", CHECK_PATH)
if _spec is None or _spec.loader is None:
    raise AssertionError("cannot load " + CHECK_PATH)
check = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(check)

WEB = os.path.join("server", "modules", "web-fe", "src", "main", "resources", "web")
SERVED = check.served_files()
BY_PATH = dict(SERVED)
# A middle entry, so dropping it keeps the map valid JSON and exercises the missing-entry path
# rather than a parse failure.
ONE = "/js/aesgcm.js"


def _page(name):
    with open(os.path.join(ROOT, WEB, name), encoding="utf-8") as fh:
        return fh.read()


def _reseal(html):
    """Put the map's own hash back into the CSP script-src so only the intended mutant fires."""
    content = check.map_content(html)
    source = check.integrity(content.encode("utf-8"))
    html = re.sub(r"script-src 'self' 'sha(?:256|384|512)-[^']+'", "script-src 'self'", html, count=1)
    return html.replace("script-src 'self'", "script-src 'self' '%s'" % source, 1)


class CheckWebSriTest(unittest.TestCase):

    def setUp(self):
        self.html = _page("signin.html")
        self.assertEqual(check.check_page("signin.html", self.html, SERVED), [],
                         "the real page must be clean before the mutants run")

    def test_the_served_paths_are_the_membership_list(self):
        paths = check.served_paths()
        self.assertEqual(len(paths), len(SERVED), "the membership list must cover every served module")
        self.assertEqual(len(set(paths)), len(paths), "the membership list must have no duplicate")
        for path in paths:
            self.assertTrue(path.startswith("/js/") and path.endswith(".js"),
                             "%s is not a served module path" % path)

    def test_a_missing_map_entry_is_named(self):
        lines = self.html.splitlines(keepends=True)
        keep = [line for line in lines if ('"%s"' % ONE) not in line]
        self.assertEqual(len(keep), len(lines) - 1, "the map entry for %s was not found" % ONE)
        problems = check.check_page("signin.html", _reseal("".join(keep)), SERVED)
        self.assertIn("signin.html: served module " + ONE + " is missing from the import map", problems)

    def test_a_map_hash_that_does_not_match_is_named(self):
        old = '"%s": "%s"' % (ONE, check.integrity(BY_PATH[ONE]))
        self.assertIn(old, self.html, "the map entry for %s is not in the page" % ONE)
        bad = _reseal(self.html.replace(old, '"%s": "%s"' % (ONE, check.integrity(b"// not this file")), 1))
        problems = check.check_page("signin.html", bad, SERVED)
        self.assertIn("signin.html: import map hash for " + ONE + " does not match the served file",
                      problems)

    def test_a_removed_entry_integrity_is_named(self):
        bad = self.html.replace(' integrity="%s"' % check.integrity(BY_PATH["/js/signin-page.js"]), "", 1)
        self.assertNotEqual(bad, self.html, "the entry integrity was not removed")
        problems = check.check_page("signin.html", bad, SERVED)
        self.assertIn("signin.html: the entry script tag has no integrity attribute", problems)

    def test_unsafe_inline_is_named(self):
        bad = self.html.replace("script-src 'self'", "script-src 'self' 'unsafe-inline'", 1)
        self.assertNotEqual(bad, self.html, "unsafe-inline was not added")
        problems = check.check_page("signin.html", bad, SERVED)
        self.assertIn("signin.html: the CSP allows unsafe-inline", problems)

    def test_a_map_hash_missing_from_the_csp_is_named(self):
        content = check.map_content(self.html)
        source = "'%s'" % check.integrity(content.encode("utf-8"))
        self.assertIn(source, self.html, "the map hash source is not in the CSP line")
        problems = check.check_page("signin.html", self.html.replace(source, "", 1), SERVED)
        self.assertIn("signin.html: the import map hash is not allowed by the CSP script-src", problems)

    def test_a_key_that_is_not_a_served_module_is_named(self):
        bad = self.html.replace('{"integrity": {', '{"integrity": {\n  "/js/not-served.js": "sha256-x",', 1)
        self.assertNotEqual(bad, self.html, "the extra key was not added")
        problems = check.check_page("signin.html", bad, SERVED)
        self.assertIn("signin.html: import map names /js/not-served.js, which is not a served module",
                      problems)

    def test_both_pages_hold_the_map_as_this_tool_writes_it(self):
        block = check.map_block(SERVED)
        self.assertTrue(block.endswith("\n}}</script>\n"),
                        "the end tag needs no line of its own: index.html stands right under its line cap")
        for name in check.PAGES:
            self.assertEqual(_page(name).count(block), 1, name)

    def test_a_page_without_a_map_is_named(self):
        content = check.map_content(self.html)
        bad = self.html.replace(content, "", 1)
        self.assertNotEqual(bad, self.html, "the map was not removed")
        problems = check.check_page("signin.html", bad, SERVED)
        self.assertIn("signin.html: no import map with an integrity object", problems)


if __name__ == "__main__":
    unittest.main()
