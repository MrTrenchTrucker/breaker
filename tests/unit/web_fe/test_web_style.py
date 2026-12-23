import os
import re
import unittest

# The repository root, derived from this file's own location (tests/unit/web_fe/).
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
TOKENS = os.path.join(ROOT, "shared", "modules", "ui-tokens", "src", "main", "resources", "tokens.css")
WEB_ROOT = os.path.join(ROOT, "server", "modules", "web-fe", "src", "main", "resources", "web")
CSS_ROOT = os.path.join(WEB_ROOT, "css")
JS_ROOT = os.path.join(WEB_ROOT, "js")
CONTROLS = "controls.css"
SHEETS = ["site.css", "signin.css"]
SITE_LINK = '<link rel="stylesheet" href="css/site.css">'
CONTROLS_LINK = '<link rel="stylesheet" href="css/controls.css">'
TEXT_FIELD_TYPES = [
    'input:not([type])',
    'input[type="text"]',
    'input[type="password"]',
    'input[type="search"]',
    'input[type="email"]',
    'input[type="url"]',
    'input[type="number"]',
]
TOGGLE_STATES = [".toggle-on", ".toggle-off", ".toggle-unknown"]
HEX_COLOUR = re.compile(r"#(?:[0-9a-fA-F]{3}){1,2}\b")


def read_text(path):
    with open(path, "r", encoding="utf-8") as handle:
        return handle.read()


def selector_items(text):
    """Every selector of every rule, with comments removed and each item trimmed."""
    bare = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    items = []
    for block in re.findall(r"([^{}]+)\{", bare):
        items.extend(part.strip() for part in block.split(","))
    return items


def luminance(colour):
    """The relative luminance of a #RRGGBB colour, by the WCAG formula."""
    parts = [int(colour[at:at + 2], 16) / 255 for at in (1, 3, 5)]
    red, green, blue = [part / 12.92 if part <= 0.04045 else ((part + 0.055) / 1.055) ** 2.4 for part in parts]
    return 0.2126 * red + 0.7152 * green + 0.0722 * blue


def contrast(one, two):
    low, high = sorted((luminance(one), luminance(two)))
    return (high + 0.05) / (low + 0.05)


class WebStyleTest(unittest.TestCase):

    def css(self, name):
        path = os.path.join(CSS_ROOT, name)
        self.assertTrue(os.path.isfile(path), "css/%s is missing" % name)
        return read_text(path)

    def test_no_bare_input_selector_in_the_three_sheets(self):
        for name in [CONTROLS] + SHEETS:
            for line in self.css(name).splitlines():
                stripped = line.strip()
                selector = stripped.split("{")[0].strip().rstrip(",").strip()
                self.assertNotEqual(selector, "input", "css/%s: a bare input selector is present: %s" % (name, stripped))
                self.assertFalse(stripped.startswith("input,"), "css/%s: a bare input selector list is present: %s" % (name, stripped))

    def test_controls_has_a_focus_visible_rule_for_button_and_button_class(self):
        items = selector_items(self.css(CONTROLS))
        self.assertIn("button:focus-visible", items, "css/controls.css: no :focus-visible rule for button")
        self.assertIn(".button:focus-visible", items, "css/controls.css: no :focus-visible rule for .button")

    def test_controls_has_a_disabled_rule(self):
        items = selector_items(self.css(CONTROLS))
        self.assertTrue(any(":disabled" in item for item in items), "css/controls.css: no :disabled rule")

    def test_controls_has_an_active_rule(self):
        items = selector_items(self.css(CONTROLS))
        self.assertTrue(any(":active" in item for item in items), "css/controls.css: no :active rule")

    def test_every_min_height_in_controls_uses_the_touch_target_token(self):
        for line in self.css(CONTROLS).splitlines():
            if "min-height" in line:
                self.assertIn("var(--touch-target-min)", line, "css/controls.css: min-height is not var(--touch-target-min): %s" % line.strip())

    def test_text_field_rule_lists_every_type_selector(self):
        text = self.css(CONTROLS)
        self.assertIn("input:not([type])", text, "css/controls.css: the text-field rule is missing")
        start = text.index("input:not([type])")
        selector = text[start:text.index("{", start)]
        for wanted in TEXT_FIELD_TYPES:
            self.assertIn(wanted, selector, "css/controls.css: the text-field rule does not list %s" % wanted)

    def test_no_hex_colour_literal_in_controls(self):
        match = HEX_COLOUR.search(self.css(CONTROLS))
        self.assertIsNone(match, "css/controls.css has a hex colour literal: %s" % (match.group(0) if match else ""))

    def test_no_sheet_imports_and_index_links_controls_after_site(self):
        # No sheet holds an import rule; index.html links the controls sheet after the site sheet; signin.html links
        # the controls sheet and not the site sheet.
        for name in [CONTROLS] + SHEETS:
            self.assertNotIn("@import", self.css(name), "css/%s: holds an import rule" % name)
        html = read_text(os.path.join(WEB_ROOT, "index.html"))
        self.assertIn(SITE_LINK + "\n" + CONTROLS_LINK, html, "index.html: css/controls.css is not linked right after css/site.css")
        signin = read_text(os.path.join(WEB_ROOT, "signin.html"))
        self.assertIn(CONTROLS_LINK, signin, "signin.html: css/controls.css is not linked")
        self.assertNotIn(SITE_LINK, signin, "signin.html: links css/site.css")

    def test_toggle_rule_names_each_state_class(self):
        items = selector_items(self.css(CONTROLS))
        self.assertIn('button.toggle[role="switch"]', items, "css/controls.css: no rule for button.toggle[role=\"switch\"]")
        for state in TOGGLE_STATES:
            self.assertIn(state, items, "css/controls.css: the toggle has no rule for %s" % state)

    def test_a_link_in_a_note_line_can_be_read_in_both_colour_schemes(self):
        rule = re.search(r"^\.note a \{[^}]*(?<![-\w])color: var\((--color-[a-z-]+)\);", self.css("site.css"), re.M)
        self.assertIsNotNone(rule, "css/site.css: a link in a note line has no colour from the tokens, so the browser paints its own blue")
        blocks = re.findall(r"\{([^{}]*--color-bg:[^{}]*)\}", read_text(TOKENS))
        schemes = [dict(re.findall(r"(--color-[a-z-]+): (#[0-9A-F]{6});", block)) for block in blocks]
        self.assertGreater(len({scheme["--color-bg"] for scheme in schemes}), 1, "tokens.css: the scan does not find a light and a dark page")
        for scheme in schemes:
            ratio = contrast(scheme[rule.group(1)], scheme["--color-bg"])
            self.assertGreaterEqual(ratio, 4.5, "a link in a note line reaches %.2f to 1 on %s" % (ratio, scheme["--color-bg"]))

    def test_no_checkbox_input_in_served_scripts_or_pages(self):
        paths = [os.path.join(JS_ROOT, name) for name in sorted(os.listdir(JS_ROOT)) if name.endswith(".js")]
        paths += [os.path.join(WEB_ROOT, name) for name in sorted(os.listdir(WEB_ROOT)) if name.endswith(".html")]
        for path in paths:
            text = read_text(path)
            # The one keep box of the login card is the only checkbox the pages carry.
            text = re.sub(r'<input[^>]*id="login-keep"[^>]*>', "", text)
            self.assertNotIn("checkbox", text, "%s: an input of type checkbox is present, the look has no checkbox" % os.path.relpath(path, WEB_ROOT))


if __name__ == "__main__":
    unittest.main()
