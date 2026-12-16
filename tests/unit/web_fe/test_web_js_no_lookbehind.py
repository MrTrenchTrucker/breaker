import os
import unittest

# The shipped web root: where the signed-in page's .js, .mjs, .html and .css files live.
# Derived from this file's own location so the scan always reads the tree it ships in.
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
WEB_ROOT = os.path.join(ROOT, "server", "modules", "web-fe", "src", "main", "resources", "web")


def find_lookbehind(text):
    """Return the 1-based numbers of the lines of text that open a lookbehind.

    A lookbehind opens with (?<= or with (?<!. A named group opens with (?<
    followed by the group name, so it never contains (?<= or (?<! and is
    correctly left unreported. The lookaheads (?= and (?! are not lookbehinds.
    """
    hits = []
    for number, line in enumerate(text.splitlines(), start=1):
        if "(?<=" in line or "(?<!" in line:
            hits.append(number)
    return hits


def iter_web_files():
    """Yield (path relative to the web root, text) for every readable file under it."""
    for dirpath, _dirnames, filenames in os.walk(WEB_ROOT):
        for name in sorted(filenames):
            full = os.path.join(dirpath, name)
            relative = os.path.relpath(full, WEB_ROOT)
            try:
                with open(full, "r", encoding="utf-8") as handle:
                    yield relative, handle.read()
            except (UnicodeDecodeError, OSError):
                continue


class LookbehindScanTest(unittest.TestCase):

    def test_real_tree_reports_no_lookbehind(self):
        reported = []
        walked = 0
        names = set()
        for relative, text in iter_web_files():
            walked += 1
            names.add(relative)
            for number in find_lookbehind(text):
                reported.append("%s:%d" % (relative, number))
        self.assertGreater(walked, 40, "the scan must walk more than 40 files")
        for required in ("index.html", "signin.html", os.path.join("js", "devices.js")):
            self.assertIn(required, names, "the scan must read " + required)
        self.assertEqual(reported, [], "lookbehind lines found: %r" % (reported,))

    def test_control_positive_lookbehind_is_flagged(self):
        self.assertEqual(find_lookbehind("(?<=a)b"), [1])

    def test_control_negative_lookbehind_is_flagged(self):
        self.assertEqual(find_lookbehind("(?<!a)b"), [1])

    def test_control_lookbehind_in_inline_script_is_flagged(self):
        html = chr(10).join(["<html>", "<script>", "var re = /(?<=a)b;/", "</script>", "</html>"])
        self.assertEqual(find_lookbehind(html), [3])

    def test_control_named_group_is_not_flagged(self):
        bs = chr(92)
        self.assertEqual(find_lookbehind("(?<year>" + bs + "d+)"), [])

    def test_control_lookahead_is_not_flagged(self):
        self.assertEqual(find_lookbehind("(?=a)"), [])
        self.assertEqual(find_lookbehind("(?!a)"), [])


if __name__ == "__main__":
    unittest.main()
