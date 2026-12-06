"""Source pins for the web FE website page (index.html) and its modules.

Covers index.html, css/site.css, the page module js/site-page.js and the modules it brings in for the website
(web-session, web-router, download, download-view, login-steps). Not a `test_*.py` file on purpose: the
contract-file bijection counts every `tests/contract/test_*.py` as one module's contract test. Collected through
`test_web_fe_contract.py`.

Each rule takes a dict of texts (key to text, None when the file is missing). Each rule has a real-tree test and a
firing control: the real text must pass, and the same text with one edit must fail with the rule's message.
"""

import os
import re
import unittest

import contract_support

WEB = os.path.join("server", "modules", "web-fe", "src", "main", "resources", "web")
HTML, CSS, PAGE = "index.html", "css/site.css", "js/site-page.js"
SESSION, ROUTER, DOWNLOAD, DOWNLOAD_VIEW, STEPS, ADMIN = (
    "js/web-session.js", "js/web-router.js", "js/download.js", "js/download-view.js", "js/login-steps.js",
    "js/admin-panel.js",
)
JS = [PAGE, SESSION, ROUTER, DOWNLOAD, DOWNLOAD_VIEW, STEPS, ADMIN]
# Modules with no page of their own: they never reach the document or the window.
PURE = [SESSION, ROUTER, DOWNLOAD, STEPS]
FILES = [HTML, CSS] + JS
LINE_CAP = 300

CSP_VALUE = ("default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; "
             "img-src 'self'; base-uri 'none'; form-action 'none'")
HTML_EXACT = [
    "<!doctype html>",
    '<html lang="en">',
    '<meta charset="utf-8">',
    '<meta name="viewport" content="width=device-width, initial-scale=1">',
    '<meta http-equiv="Content-Security-Policy" content="' + CSP_VALUE + '">',
    '<link rel="stylesheet" href="css/tokens.css">',
    '<link rel="stylesheet" href="css/site.css">',
    '<script type="module" src="js/site-page.js"></script>',
]
SCRIPT_RE = re.compile(r"<script\b", re.IGNORECASE)
STYLE_TAG_RE = re.compile(r"<style\b", re.IGNORECASE)
INLINE_ATTR_RE = re.compile(r"\s(?:on[a-z]+|style)\s*=", re.IGNORECASE)
REMOTE_RE = re.compile(r"(?:src|href)\s*=\s*\"(?:[a-z]+:)?//", re.IGNORECASE)
ID_RE = re.compile(r"\bid=\"([^\"]+)\"")
LOOKUP_RE = re.compile(r"\$\('([^']+)'\)")
VIEW_PREFIX_RE = re.compile(r"\$\('view-' \+ name\)")
FORBIDDEN = ["innerHTML", "outerHTML", "insertAdjacentHTML", "document.write", "eval(", "new Function",
             "localStorage", "sessionStorage", "indexedDB", "document.cookie", "import(", "Math.random"]
PURE_FORBIDDEN = ["document.", "window.", "location.", "fetch("]
CSS_FORBIDDEN = ["@import", "url(", "expression("]
BANNED = ["it" "em", "ro" "und", "ga" "te", "verd" "ict", "rul" "ed", "rul" "ing", "sli" "ce",
          "sub" "-agent", "plan" " file", "read" "back", "review" "er", "le" "ad"]
BANNED_RE = re.compile(r"\b(?:" + "|".join(re.escape(w) for w in BANNED) + r")\b", re.I)
ROUTE_NAMES = ["home", "history", "devices", "download", "admin"]


def _read(path):
    try:
        with open(path, encoding="utf-8") as fh:
            return fh.read()
    except (OSError, UnicodeDecodeError):
        return None


def load_inputs(root):
    return {name: _read(os.path.join(root, WEB, *name.split("/"))) for name in FILES}


def _missing(texts, names):
    return [name + ": missing file" for name in names if texts.get(name) is None]


def rule_html_head(texts):
    if texts.get(HTML) is None:
        return [HTML + ": missing file"]
    lines = texts[HTML].splitlines()
    problems = [HTML + ": does not hold the line " + want for want in HTML_EXACT if lines.count(want) != 1]
    if len(SCRIPT_RE.findall(texts[HTML])) != 1:
        problems.append(HTML + ": holds a script other than js/site-page.js")
    if STYLE_TAG_RE.search(texts[HTML]):
        problems.append(HTML + ": holds a style element")
    if INLINE_ATTR_RE.search(texts[HTML]):
        problems.append(HTML + ": holds an inline event or style attribute")
    if REMOTE_RE.search(texts[HTML]):
        problems.append(HTML + ": links another site")
    return problems


def rule_ids(texts):
    problems = _missing(texts, [HTML, PAGE])
    if problems:
        return problems
    ids = ID_RE.findall(texts[HTML])
    problems = [HTML + ": id " + name + " is used twice" for name in sorted(set(ids)) if ids.count(name) > 1]
    looked_up = set(LOOKUP_RE.findall(texts[PAGE]))
    if VIEW_PREFIX_RE.search(texts[PAGE]):
        looked_up.update("view-" + name for name in ROUTE_NAMES)
    problems += [PAGE + ": looks up " + name + ", which index.html does not hold"
                 for name in sorted(looked_up) if name not in ids]
    return problems


def rule_forbidden(texts):
    problems = _missing(texts, JS)
    for name in JS:
        text = texts.get(name) or ""
        tokens = FORBIDDEN + (PURE_FORBIDDEN if name in PURE else [])
        for number, line in enumerate(text.splitlines(), 1):
            for token in tokens:
                if token in line:
                    problems.append(f"{name} line {number}: forbidden token {token}")
    return problems


def rule_css(texts):
    if texts.get(CSS) is None:
        return [CSS + ": missing file"]
    problems = [f"{CSS}: forbidden token {token}" for token in CSS_FORBIDDEN if token in texts[CSS]]
    if re.search(r"#[0-9A-Fa-f]{3,8}\b", texts[CSS]):
        problems.append(CSS + ": picks a color of its own instead of a token")
    return problems


def rule_text(texts):
    problems = []
    for name in FILES:
        text = texts.get(name)
        if text is None:
            continue
        lines = text.splitlines()
        if len(lines) >= LINE_CAP:
            problems.append(f"{name}: {len(lines)} lines, the cap is {LINE_CAP}")
        for number, line in enumerate(lines, 1):
            if any(ord(char) > 127 for char in line):
                problems.append(f"{name} line {number}: not ASCII")
            match = BANNED_RE.search(line)
            if match:
                problems.append(f"{name} line {number}: banned word {match.group(0)}")
    return problems


def _replace(name, old, new):
    def change(texts):
        if texts[name].count(old) < 1:
            raise AssertionError("the control anchor is missing: " + old)
        out = dict(texts)
        out[name] = texts[name].replace(old, new, 1)
        return out
    return change


def _append(name, extra):
    def change(texts):
        out = dict(texts)
        out[name] = texts[name] + extra
        return out
    return change


CONTROLS = [
    ("csp_weakened", rule_html_head, _replace(HTML, "script-src 'self'", "script-src 'self' 'unsafe-inline'"),
     "does not hold the line"),
    ("inline_script", rule_html_head, _replace(HTML, "</body>", "<script>x()</script>\n</body>"),
     "holds a script other than"),
    ("style_element", rule_html_head, _replace(HTML, "</head>", "<style>p{}</style>\n</head>"), "holds a style element"),
    ("inline_handler", rule_html_head, _replace(HTML, 'type="button"', 'type="button" onclick="x()"'),
     "inline event or style attribute"),
    ("remote_link", rule_html_head, _replace(HTML, 'href="#download">Get', 'href="//elsewhere.example/">Get'),
     "links another site"),
    ("id_missing", rule_ids, _replace(HTML, 'id="login-status"', 'id="login-state"'), "looks up login-status"),
    ("view_missing", rule_ids, _replace(HTML, 'id="view-devices"', 'id="view-device"'), "looks up view-devices"),
    ("admin_root_missing", rule_ids, _replace(HTML, 'id="admin-store-root"', 'id="admin-stores-root"'),
     "looks up admin-store-root"),
    ("admin_markup", rule_forbidden, _append(ADMIN, "\nroot.outerHTML = '';\n"), "forbidden token outerHTML"),
    ("id_twice", rule_ids, _replace(HTML, 'id="history-root"', 'id="devices-root"'), "is used twice"),
    ("markup_write", rule_forbidden, _append(DOWNLOAD_VIEW, "\nroot.innerHTML = '';\n"), "forbidden token innerHTML"),
    ("storage_write", rule_forbidden, _append(PAGE, "\nlocalStorage.setItem('k', 'v');\n"),
     "forbidden token localStorage"),
    ("pure_touches_window", rule_forbidden, _append(SESSION, "\nwindow.name = '';\n"), "forbidden token window."),
    ("pure_fetches", rule_forbidden, _append(ROUTER, "\nfetch('/v1/status');\n"), "forbidden token fetch("),
    ("css_remote", rule_css, _append(CSS, "\nbody { background: url(x.png); }\n"), "forbidden token url("),
    ("css_own_color", rule_css, _append(CSS, "\np { color: #123456; }\n"), "picks a color of its own"),
    ("not_ascii", rule_text, _append(STEPS, "\n// é\n"), "not ASCII"),
    ("banned_word", rule_text, _append(ROUTER, "\n// " + BANNED[0] + "\n"), "banned word"),
    ("line_cap", rule_text, _append(ROUTER, "x\n" * LINE_CAP), "the cap is"),
]

RULES = [rule_html_head, rule_ids, rule_forbidden, rule_css, rule_text]


def check_site_sources(root):
    texts = load_inputs(root)
    problems = []
    for rule in RULES:
        problems += rule(texts)
    return problems


def _control_test(rule, change, fragment):
    def test(self):
        self.assertEqual(rule(self.texts), [], "the real text fails the rule")
        problems = rule(change(self.texts))
        self.assertTrue(any(fragment in problem for problem in problems),
                        "the rule did not report the edit: " + repr(problems))
    return test


class WebFeSitePinsTest(unittest.TestCase):

    def setUp(self):
        self.texts = load_inputs(contract_support.ROOT)

    def test_real_tree_is_clean(self):
        self.assertEqual(check_site_sources(contract_support.ROOT), [])

    def test_every_file_is_there(self):
        self.assertEqual(_missing(self.texts, FILES), [])

    def test_a_missing_file_is_reported(self):
        texts = dict(self.texts)
        texts[ROUTER] = None
        self.assertIn(ROUTER + ": missing file", rule_forbidden(texts))


for _name, _rule, _change, _fragment in CONTROLS:
    setattr(WebFeSitePinsTest, "test_control_" + _name, _control_test(_rule, _change, _fragment))
