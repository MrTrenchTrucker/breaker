"""css/screen-scale.css gives every length of the shared token sheet again as the same count of units.

A length that is added to tokens.css or changed there and not here keeps its pixel size on a phone that shows the wide
layout, so this test compares the two sheets. The breakpoints are not sizes: a media query cannot read them.
"""

import os
import re
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
TOKENS = os.path.join(ROOT, "shared", "modules", "ui-tokens", "src", "main", "resources", "tokens.css")
SCALE = os.path.join(ROOT, "server", "modules", "web-fe", "src", "main", "resources", "web", "css", "screen-scale.css")
LENGTH = re.compile(r"^  (--[a-z-]+): ([0-9.]+)px;$", re.MULTILINE)
SCALED = re.compile(r"^    (--[a-z-]+): calc\(([0-9.]+) \* var\(--u\)\);$", re.MULTILINE)


def read(path):
    with open(path, encoding="utf-8") as handle:
        return handle.read()


class ScreenScaleTest(unittest.TestCase):

    def test_every_token_length_has_its_count_of_units(self):
        lengths = {name: count for name, count in LENGTH.findall(read(TOKENS)) if not name.startswith("--breakpoint-")}
        self.assertIn("--space-l", lengths, "tokens.css: the scan finds no lengths")
        self.assertEqual(dict(SCALED.findall(read(SCALE))), lengths)

    def test_the_site_page_links_the_scale_after_the_tokens_and_the_sheets_it_sizes(self):
        page = read(os.path.join(os.path.dirname(os.path.dirname(SCALE)), "index.html"))
        links = re.findall(r'<link rel="stylesheet" href="css/([a-z-]+\.css)">', page)
        scale = links.index("screen-scale.css")
        for sheet in ("tokens.css", "site.css", "controls.css", "title-look.css", "home-shell-look.css"):
            self.assertLess(links.index(sheet), scale, "index.html: css/%s is linked after css/screen-scale.css" % sheet)


if __name__ == "__main__":
    unittest.main()
