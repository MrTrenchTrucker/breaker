import os
import re
import unittest

# The shipped web root, derived from this file's own location so the checks read the tree they ship in.
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
WEB_ROOT = os.path.join(ROOT, "server", "modules", "web-fe", "src", "main", "resources", "web")

# The texts the sign-in page shows while it waits, confirms and hands off. Each must appear in signin-page.js as a quoted literal.
FEEDBACK_WORDS = [
    "Signing in...",
    "Sign in",
    "Signed in as ",
    "Opening Breaker.",
    "Open Breaker",
    "If Breaker does not open, tap Open Breaker.",
]

# A button selector counts only when it starts a line or follows whitespace, a comma or a closing brace.
# A class such as .button:focus-visible or a name such as x-button:focus-visible does not satisfy it.
ACTIVE_RULE = re.compile(r"(?:^|[\s,}])button:active[\s,{:]", re.M)
FOCUS_RULE = re.compile(r"(?:^|[\s,}])button:focus-visible[\s,{:]", re.M)
BUSY_RULE = re.compile(r"\.is-busy\s*[,{]")
DISABLED_RULE = re.compile(r"(?:^|[\s,}])button:disabled[\s,{:]", re.M)
BUSY_BLOCK = re.compile(r"(?:^|[\s,}])button\.is-busy\s*\{([^}]*)\}", re.M)


def read_web(*parts):
    with open(os.path.join(WEB_ROOT, *parts), encoding="utf-8") as handle:
        return handle.read()


def sheet_state_gaps(text):
    gaps = []
    if not ACTIVE_RULE.search(text):
        gaps.append("has no anchored button:active rule for buttons")
    if not FOCUS_RULE.search(text):
        gaps.append("has no anchored button:focus-visible rule for buttons")
    if not BUSY_RULE.search(text):
        gaps.append("has no .is-busy rule")
    return gaps


class SigninButtonStatesTest(unittest.TestCase):
    def check_states(self, name):
        css = read_web("css", name)
        # The site page links css/controls.css, which holds its pressed and focus rules, so those are read with site.css.
        pressed_and_focus = css + read_web("css", "controls.css") if name == "site.css" else css
        gaps = sheet_state_gaps(pressed_and_focus)
        self.assertEqual([], [name + " (web-fe) " + gap for gap in gaps])

    def test_signin_page_button_states_come_from_controls_css(self):
        # The sign-in page links css/controls.css, which holds the pressed, focus, disabled and busy looks of its buttons.
        # The busy rule must set a progress cursor and a 1px drop, and it must come after the disabled rule, or the disabled face wins.
        gaps = []
        if 'href="css/controls.css"' not in read_web("signin.html"):
            gaps.append("signin.html does not link css/controls.css")
        controls = read_web("css", "controls.css")
        gaps += ["controls.css " + gap for gap in sheet_state_gaps(controls)]
        disabled = DISABLED_RULE.search(controls)
        busy = BUSY_BLOCK.search(controls)
        if disabled is None:
            gaps.append("controls.css has no anchored button:disabled rule")
        if busy is None or not (re.search(r"cursor:\s*progress;", busy.group(1))
                                and re.search(r"transform:\s*translateY\(1px\);", busy.group(1))):
            gaps.append("controls.css has no button.is-busy rule with a progress cursor and a 1px drop")
        elif disabled is not None and busy.start() < disabled.start():
            gaps.append("controls.css button.is-busy comes before the disabled rule, so the disabled face wins")
        self.assertEqual([], ["(web-fe) " + gap for gap in gaps])

    def test_site_css_with_controls_css_has_pressed_focus_and_busy_button_states(self):
        self.check_states("site.css")


class SheetStateGapsTest(unittest.TestCase):
    def test_focus_rule_with_class_prefix_is_reported_as_a_gap(self):
        gaps = sheet_state_gaps(".button:focus-visible { outline: 0; }\n"
                                "button:active { opacity: 0.8; }\n"
                                "button.is-busy { cursor: progress; }\n")
        self.assertEqual(1, len(gaps), "(web-fe) expected one gap, got " + repr(gaps))
        self.assertIn("button:focus-visible", gaps[0])

    def test_active_rule_with_class_prefix_is_reported_as_a_gap(self):
        gaps = sheet_state_gaps("button:focus-visible { outline: 0; }\n"
                                ".button:active { }\n"
                                "button.is-busy { }\n")
        self.assertEqual(1, len(gaps), "(web-fe) expected one gap, got " + repr(gaps))
        self.assertIn("button:active", gaps[0])

    def test_anchored_rules_at_line_start_leave_no_gaps(self):
        gaps = sheet_state_gaps("button:focus-visible {\n  outline: 0;\n}\n"
                                "button:active {\n  opacity: 0.8;\n}\n"
                                ".is-busy {\n  cursor: progress;\n}\n")
        self.assertEqual([], gaps, "(web-fe) anchored rules must leave no gaps")

    def test_comma_list_line_start_counts_as_anchored(self):
        gaps = sheet_state_gaps(".button:focus-visible,\nbutton:focus-visible {\n  outline: 0;\n}\n"
                                "button:active {\n}\n"
                                ".is-busy {\n}\n")
        self.assertEqual([], gaps, "(web-fe) a comma list line start must satisfy the focus rule")

    def test_hyphenated_prefix_does_not_anchor_the_focus_rule(self):
        gaps = sheet_state_gaps("x-button:focus-visible { outline: 0; }\n"
                                "button:active {\n}\n"
                                ".is-busy {\n}\n")
        self.assertEqual(1, len(gaps), "(web-fe) expected one gap, got " + repr(gaps))
        self.assertIn("focus-visible", gaps[0])

    def test_missing_busy_rule_is_reported_by_selector(self):
        gaps = sheet_state_gaps("button:focus-visible {\n}\nbutton:active {\n}\n")
        self.assertEqual(1, len(gaps), "(web-fe) expected one gap, got " + repr(gaps))
        self.assertIn(".is-busy", gaps[0])

    def test_shipped_site_and_controls_sheets_leave_no_gaps(self):
        text = read_web("css", "site.css") + read_web("css", "controls.css")
        self.assertEqual([], sheet_state_gaps(text), "(web-fe) shipped site.css with controls.css has gaps")


class SigninPageFeedbackWordsTest(unittest.TestCase):
    def test_feedback_words_appear_exactly_in_signin_page(self):
        js = read_web("js", "signin-page.js")
        for word in FEEDBACK_WORDS:
            self.assertIn("'" + word + "'", js, "signin-page.js (web-fe) does not hold the exact text " + repr(word))


if __name__ == "__main__":
    unittest.main()
