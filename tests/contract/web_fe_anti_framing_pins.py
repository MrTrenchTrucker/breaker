"""Source pins for the web-fe nginx site template (anti-framing response headers).

Covers server/modules/deploy/images/web-fe/nginx.conf.template: the two anti-framing
headers must sit at server level, each with `always`, and no location block may carry
its own add_header -- one would silently drop the inherited server-level pair. Not a
`test_*.py` file on purpose: the contract-file bijection counts every
`tests/contract/test_*.py` as one module's contract test. Collected through
`test_web_fe_contract.py`.

Each rule takes a dict of texts (key to text, None when the file is missing). Each
rule has a real-tree test and a firing control: the real text must pass, and the same
text with one edit must fail with the rule's message.
"""

import os
import re
import unittest

import contract_support

TEMPLATE = os.path.join("server", "modules", "deploy", "images", "web-fe", "nginx.conf.template")
CSP_LINE = 'add_header Content-Security-Policy "frame-ancestors \'none\'" always;'
XFO_LINE = "add_header X-Frame-Options DENY always;"
SERVER_LEVEL = [CSP_LINE, XFO_LINE]
ADD_HEADER_RE = re.compile(r"^\s*add_header\b")
LOCATION_RE = re.compile(r"^location\b[^\{]*\{")
SERVER_RE = re.compile(r"^server\s*\{")
QUOTED_RE = re.compile(r"'[^']*'|\"[^\"]*\"")


def _code(line):
    """The line with quoted text removed, so braces inside strings do not count."""
    return QUOTED_RE.sub("", line)


def _read(path):
    try:
        with open(path, encoding="utf-8") as fh:
            return fh.read()
    except (OSError, UnicodeDecodeError):
        return None


def load_inputs(root):
    return {TEMPLATE: _read(os.path.join(root, TEMPLATE))}


def _missing(texts, names):
    return [name + ": missing file" for name in names if texts.get(name) is None]


def _scan(text):
    """One (number, line, context) row per template line.

    context is None outside the server block, "server" for lines directly inside
    it, or the opening line of the innermost location block that encloses the
    line. Brace counting skips quoted text, so ${BREAKER_WEB_FE_PORT} and the
    health JSON reply do not disturb the depth.
    """
    rows = []
    depth = 0
    server_depth = None
    stack = []
    for number, line in enumerate(text.splitlines(), 1):
        stripped = line.strip()
        code = _code(line)
        if server_depth is None and SERVER_RE.match(stripped):
            server_depth = depth
        context = "server" if server_depth is not None and depth > server_depth else None
        if stack:
            context = stack[-1][1]
        loc = LOCATION_RE.match(stripped)
        if loc:
            stack.append((depth, stripped))
            context = stripped
        rows.append((number, line, context))
        depth += code.count("{") - code.count("}")
        while stack and depth <= stack[-1][0]:
            stack.pop()
        if server_depth is not None and depth <= server_depth:
            server_depth = None
    return rows


def rule_server_headers(texts):
    if texts.get(TEMPLATE) is None:
        return [TEMPLATE + ": missing file"]
    rows = _scan(texts[TEMPLATE])
    held = [line.strip() for number, line, context in rows
            if context == "server" and ADD_HEADER_RE.match(line)]
    problems = []
    for want in SERVER_LEVEL:
        count = held.count(want)
        if count != 1:
            problems.append(TEMPLATE + ": server level must hold exactly once: " + want
                            + " (found " + str(count) + ")")
    return problems


def rule_no_location_add_header(texts):
    if texts.get(TEMPLATE) is None:
        return [TEMPLATE + ": missing file"]
    problems = []
    for number, line, context in _scan(texts[TEMPLATE]):
        if context and context != "server" and ADD_HEADER_RE.match(line):
            problems.append(f"{TEMPLATE} line {number}: {context} carries its own "
                            "add_header, which would drop the server-level pair")
    return problems


def _replace(name, old, new):
    def change(texts):
        if texts[name].count(old) < 1:
            raise AssertionError("the control anchor is missing: " + old)
        out = dict(texts)
        out[name] = texts[name].replace(old, new, 1)
        return out
    return change


CONTROLS = [
    ("csp_header_missing", rule_server_headers, _replace(TEMPLATE, CSP_LINE + "\n", ""),
     "must hold exactly once"),
    ("xfo_header_missing", rule_server_headers, _replace(TEMPLATE, XFO_LINE + "\n", ""),
     "must hold exactly once"),
    ("csp_without_always", rule_server_headers,
     _replace(TEMPLATE, CSP_LINE, "add_header Content-Security-Policy \"frame-ancestors 'none'\";"),
     "must hold exactly once"),
    ("location_add_header", rule_no_location_add_header,
     _replace(TEMPLATE, "location / {\n            try_files $uri $uri/ =404;",
              "location / {\n            try_files $uri $uri/ =404;\n"
              "            add_header X-Control-Only dummy;"),
     "carries its own add_header"),
]

RULES = [rule_server_headers, rule_no_location_add_header]


def check_anti_framing(root):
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


class WebFeAntiFramingPinsTest(unittest.TestCase):

    def setUp(self):
        self.texts = load_inputs(contract_support.ROOT)

    def test_real_tree_is_clean(self):
        self.assertEqual(check_anti_framing(contract_support.ROOT), [])

    def test_every_file_is_there(self):
        self.assertEqual(_missing(self.texts, [TEMPLATE]), [])

    def test_a_missing_file_is_reported(self):
        texts = dict(self.texts)
        texts[TEMPLATE] = None
        self.assertIn(TEMPLATE + ": missing file", rule_server_headers(texts))


for _name, _rule, _change, _fragment in CONTROLS:
    setattr(WebFeAntiFramingPinsTest, "test_control_" + _name, _control_test(_rule, _change, _fragment))