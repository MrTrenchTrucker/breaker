"""css/page-looks.css takes in four sheets with @import, and index.html links it in their place.

A browser says nothing on the page when an imported sheet is missing; the page only loses that look. So the tests hold
that the four files are there, that they are part of the tree the server hands out, and that each is in the signed list
of the website with the hash of its own bytes. The tree and the list come from the script that makes the list.
"""
import hashlib
import importlib.util
import os
import re
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
CSS = os.path.join(ROOT, "server", "modules", "web-fe", "src", "main", "resources", "web", "css")
WRITER = os.path.join(ROOT, "server", "modules", "deploy", "scripts", "write-web-manifest.py")
TAKEN_IN = ["setup-look.css", "how-look.css", "about-look.css", "mic-look.css"]


def read_bytes(name):
    with open(os.path.join(CSS, name), "rb") as handle:
        return handle.read()


def writer():
    spec = importlib.util.spec_from_file_location("write_web_manifest_for_page_looks", WRITER)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class PageLooksTest(unittest.TestCase):

    def test_the_sheet_takes_in_the_four_sheets_in_order_and_holds_nothing_else(self):
        text = re.sub(r"/\*.*?\*/", "", read_bytes("page-looks.css").decode("ascii"), flags=re.S)
        self.assertEqual(text.split("\n"), [""] + ['@import "%s";' % name for name in TAKEN_IN] + [""])

    def test_every_sheet_it_takes_in_is_a_file_with_rules(self):
        for name in re.findall(r'@import "([^"]+)"', read_bytes("page-looks.css").decode("ascii")):
            self.assertTrue(os.path.isfile(os.path.join(CSS, name)), "css/%s is taken in and is not there" % name)
            self.assertIn(b"{", read_bytes(name), "css/%s holds no rule" % name)

    def test_the_sheet_and_the_four_it_takes_in_are_served_and_signed(self):
        module = writer()
        served = dict(module.served_tree())
        listed = dict(line.split(" ") for line in module.manifest_text("1.0.0.0", module.served_tree()).decode("ascii").split("\n")[1:-1])
        for name in ["page-looks.css"] + TAKEN_IN:
            self.assertIn("css/" + name, sorted(served), "css/%s is not in the served tree" % name)
            self.assertEqual(listed.get("css/" + name), hashlib.sha256(read_bytes(name)).hexdigest(), "css/%s in the signed list" % name)


if __name__ == "__main__":
    unittest.main()
