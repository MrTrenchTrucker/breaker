import os
import re
import unittest

# The repository root, derived from this file's own location (tests/unit/web_fe/).
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
WEB_ROOT = os.path.join(ROOT, "server", "modules", "web-fe", "src", "main", "resources", "web")


def read_text(name):
    with open(os.path.join(WEB_ROOT, name), "r", encoding="utf-8") as handle:
        return handle.read()


def css_rules(text):
    """Return (selector, body) pairs of the flat rules in a stylesheet, comments removed."""
    stripped = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    stripped = re.sub(r"@import[^;]*;", "", stripped)
    pairs = []
    for match in re.finditer(r"([^{}]+)\{([^{}]*)\}", stripped):
        pairs.append((" ".join(match.group(1).split()), match.group(2)))
    return pairs


def media_block(text, query):
    """Return the braced block that opens at the first occurrence of query, or an empty string."""
    start = text.find(query)
    if start < 0:
        return ""
    opening = text.find("{", start)
    depth = 0
    for index in range(opening, len(text)):
        if text[index] == "{":
            depth += 1
        elif text[index] == "}":
            depth -= 1
            if depth == 0:
                return text[opening:index + 1]
    return ""


class MenuMarkupTest(unittest.TestCase):

    def test_index_has_one_menu_button_with_its_aria_and_three_bars(self):
        html = read_text("index.html")
        self.assertEqual(len(re.findall(r'id="nav-menu"', html)), 1,
                         "web-fe: index.html must carry exactly one element with id nav-menu")
        match = re.search(r'<button id="nav-menu"([^>]*)>(.*?)</button>', html, flags=re.S)
        self.assertIsNotNone(match, "web-fe: the nav-menu element must be a button")
        attrs, inner = match.group(1), match.group(2)
        self.assertIn('aria-label="Menu"', attrs, "web-fe: the menu button must be labelled Menu")
        self.assertIn('aria-expanded="false"', attrs, "web-fe: the menu button must start aria-expanded false")
        self.assertIn('aria-controls="site-nav"', attrs, "web-fe: the menu button must control site-nav")
        self.assertEqual(len(re.findall(r"<span", inner)), 3,
                         "web-fe: the menu button must contain exactly three spans")
        self.assertEqual(inner.count('<span class="menu-bar" aria-hidden="true"></span>'), 3,
                         "web-fe: each span in the menu button must be an empty menu-bar")

    def test_nav_has_the_id_site_nav_and_keeps_its_label(self):
        html = read_text("index.html")
        navs = re.findall(r'<nav id="site-nav"[^>]*>', html)
        self.assertEqual(len(navs), 1, "web-fe: index.html must carry exactly one nav with id site-nav")
        self.assertIn('aria-label="Main"', navs[0], "web-fe: the site-nav must keep its Main label")


class MenuStyleTest(unittest.TestCase):

    def test_nav_is_not_a_fixed_bottom_bar(self):
        css = read_text(os.path.join("css", "site.css"))
        bars = [selector for selector, body in css_rules(css)
                if "site-nav" in selector and "position: fixed" in body and "bottom: 0" in body]
        self.assertEqual(bars, [], "web-fe: the site nav must not be a fixed bottom bar")
        bodies = [body for selector, body in css_rules(css) if selector == "body"]
        self.assertTrue(all("padding-bottom" not in body for body in bodies),
                        "web-fe: the body must not keep room for a bottom bar")

    def test_header_has_no_shadow_and_a_thin_accent_rule(self):
        css = read_text(os.path.join("css", "site.css"))
        # The 1024px block also names .site-header (a grid column); only the base rule is checked here.
        base = css.split("@media")[0]
        headers = [body for selector, body in css_rules(base) if selector == ".site-header"]
        self.assertEqual(len(headers), 1, "web-fe: site.css must have one base .site-header rule")
        self.assertNotIn("box-shadow", headers[0], "web-fe: the site header must have no box-shadow")
        self.assertIn("border-bottom: 2px solid var(--color-accent);", headers[0],
                      "web-fe: the site header rule must be one thin accent rule under the bar")

    def test_menu_bars_use_the_text_colour_not_the_primary_green(self):
        css = read_text(os.path.join("css", "site.css"))
        bars = [body for selector, body in css_rules(css) if selector == ".menu-bar"]
        self.assertEqual(len(bars), 1, "web-fe: site.css must have one .menu-bar rule")
        self.assertIn("background: var(--color-text);", bars[0],
                      "web-fe: the menu bars must use the text colour")
        self.assertNotIn("var(--color-primary)", bars[0],
                         "web-fe: the menu bars must not use the primary green")

    def test_menu_button_stays_visible_at_every_width(self):
        css = read_text(os.path.join("css", "site.css"))
        block = media_block(css, "@media (min-width: 640px)")
        self.assertNotEqual(block, "", "web-fe: site.css must have a 640px media block")
        hidden = [body for selector, body in css_rules(block)
                  if selector == ".menu-button" and "display: none" in body]
        self.assertEqual(hidden, [], "web-fe: the menu button must stay visible at every width")


if __name__ == "__main__":
    unittest.main()
