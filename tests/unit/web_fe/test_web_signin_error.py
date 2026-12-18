import os
import re
import unittest

# The shipped web root, derived from this file's own location so the checks read the tree they ship in.
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
WEB_ROOT = os.path.join(ROOT, "server", "modules", "web-fe", "src", "main", "resources", "web")


def read_css():
    with open(os.path.join(WEB_ROOT, "css", "signin.css"), encoding="utf-8") as handle:
        return handle.read()


class SigninErrorStatusTest(unittest.TestCase):
    def test_error_status_rule_uses_the_danger_token(self):
        rule = re.search(r"\.signin-status\.is-error\s*\{([^}]*)\}", read_css())
        self.assertIsNotNone(rule, "signin.css (web-fe) has no .signin-status.is-error rule")
        self.assertIn("color: var(--color-danger);", rule.group(1), "signin.css (web-fe): the error rule lacks the danger token")

    def test_signin_css_has_no_hex_colour(self):
        self.assertIsNone(re.search(r"#[0-9a-fA-F]{3,8}\b", read_css()), "signin.css (web-fe) holds a hex colour")


if __name__ == "__main__":
    unittest.main()
