"""Source pins for the web FE website page (index.html) and its modules.

Covers index.html, css/site.css, the page module js/site-page.js and the modules it brings in for the website
(web-session, web-router, download, download-view, login-steps). Not a `test_*.py` file on purpose: the
contract-file bijection counts every `tests/contract/test_*.py` as one module's contract test. Collected through
`test_web_fe_contract.py`.

Each rule takes a dict of texts (key to text, None when the file is missing). Each rule has a real-tree test and a
firing control: the real text must pass, and the same text with one edit must fail with the rule's message.
"""

import importlib.util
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
RESTORE, SYNC, KEEP = "js/site-restore.js", "js/session-sync.js", "js/session-keep.js"
PROBE = "js/session-probe.js"
JS = [PAGE, SESSION, ROUTER, DOWNLOAD, DOWNLOAD_VIEW, STEPS, ADMIN, RESTORE, SYNC, KEEP, PROBE]
# Modules with no page of their own: they never reach the document or the window.
PURE = [SESSION, ROUTER, DOWNLOAD, STEPS, RESTORE, SYNC, KEEP, PROBE]
FILES = [HTML, CSS] + JS
LINE_CAP = 300

# The import map's sha256 (the script-src source its inline script needs) and the integrity of the entry script it loads.
# These come from the served tree: tools/check_web_sri.py notices when a module changes and the page must be regenerated.
MAP_SOURCE = "sha256-6f6geRI/uFriti591W69LXeLLXUmGsw6vSMix46AYZo="
ENTRY_INTEGRITY = "sha256-fUIQ+AS0GD189CdE4FzAz5ffSnuGnpKuiLuV6sgG7jU="
CSP_VALUE = ("default-src 'none'; script-src 'self' '" + MAP_SOURCE + "'; style-src 'self'; connect-src 'self'; "
             "img-src 'self'; base-uri 'none'; form-action 'none'")
# The head lines in order: the sheets, the controls sheet right after the site sheet, then the module script.
HTML_EXACT = [
    "<!doctype html>",
    '<html lang="en">',
    '<meta charset="utf-8">',
    '<meta name="viewport" content="width=device-width, initial-scale=1">',
    '<meta http-equiv="Content-Security-Policy" content="' + CSP_VALUE + '">',
    '<link rel="stylesheet" href="css/tokens.css">',
    '<link rel="stylesheet" href="css/site.css">',
    '<link rel="stylesheet" href="css/controls.css">',
    '<script type="module" src="js/site-page.js" integrity="' + ENTRY_INTEGRITY + '"></script>',
]
SCRIPT_TAG_RE = re.compile(r"<script\b[^>]*>")
# SCRIPT_TAG_RE captures the open tag only, so this matches that same open tag: a module script
# that carries both src and integrity.
MODULE_TAG_RE = re.compile(r'<script type="module" src="[^"]+" integrity="[^"]+">')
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
ROUTE_NAMES = ["home", "reset", "setup", "history", "devices", "settings", "download", "how", "about"]
USERS_RESET_ITEMS = ("keys", "password check", "sessions", "agent tokens", "stored transcriptions")
RESET_SENTENCE_RE = re.compile(r"A reset deletes the account's[^<]*")

# Integrity helpers come from the build check, so this pin and that check share them; loading them does no file work.
SRI_HELPER = os.path.join(contract_support.ROOT, "tools", "check_web_sri.py")


def _sri():
    spec = importlib.util.spec_from_file_location("check_web_sri", SRI_HELPER)
    if spec is None or spec.loader is None:
        raise AssertionError("cannot load the integrity helpers from " + SRI_HELPER)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


SRI = _sri()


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


def rule_scripts(texts):
    """Exactly one inline import map with no src, and exactly one module script with src and integrity."""
    html = texts.get(HTML)
    if html is None:
        return [HTML + ": missing file"]
    tags = SCRIPT_TAG_RE.findall(html)
    maps = [tag for tag in tags if 'type="importmap"' in tag]
    modules = [tag for tag in tags if 'type="module"' in tag]
    problems = []
    if len(tags) != 2:
        problems.append(HTML + ": holds " + str(len(tags))
                        + " script tags, expected one import map and one module script")
    if len(maps) != 1 or "src=" in maps[0]:
        problems.append(HTML + ": the import map must be one inline script with no src")
    if len(modules) != 1 or MODULE_TAG_RE.fullmatch(modules[0]) is None:
        problems.append(HTML + ": the module script must be one tag with src and integrity")
    return problems


def rule_sri(texts):
    """The import map's own sha256 is the hash the page's CSP allows, and nothing is inline-unsafe."""
    html = texts.get(HTML)
    if html is None:
        return [HTML + ": missing file"]
    problems = []
    content = SRI.map_content(html)
    if content is None:
        problems.append(HTML + ": no import map")
    else:
        source = SRI.integrity(content.encode("utf-8"))
        found = SRI.SCRIPT_SRC_RE.search(html)
        if found is None or source not in SRI.HASH_SOURCE_RE.findall(found.group(1)):
            problems.append(HTML + ": the import map hash is not the hash the CSP script-src allows")
    if "unsafe-inline" in html:
        problems.append(HTML + ": the CSP allows unsafe-inline")
    return problems


def rule_html_head(texts):
    if texts.get(HTML) is None:
        return [HTML + ": missing file"]
    lines = texts[HTML].splitlines()
    problems = [HTML + ": does not hold the line " + want for want in HTML_EXACT if lines.count(want) != 1]
    problems += rule_scripts(texts)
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


def rule_users_section(texts):
    if texts.get(HTML) is None:
        return [HTML + ": missing file"]
    match = RESET_SENTENCE_RE.search(texts[HTML])
    if match is None:
        return [HTML + ": the Users section reset sentence is missing"]
    sentence = match.group(0)
    return [HTML + ": the reset sentence loses " + item
            for item in USERS_RESET_ITEMS if item not in sentence]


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
     "script tags"),
    ("style_element", rule_html_head, _replace(HTML, "</head>", "<style>p{}</style>\n</head>"), "holds a style element"),
    ("inline_handler", rule_html_head, _replace(HTML, 'type="button"', 'type="button" onclick="x()"'),
     "inline event or style attribute"),
    ("remote_link", rule_html_head, _replace(HTML, 'href="#download">Get', 'href="//elsewhere.example/">Get'),
     "links another site"),
    ("map_byte_changed", rule_sri, _replace(HTML, '{"integrity": {', '{"integrity ": {'),
     "not the hash the CSP script-src allows"),
    ("map_hash_not_in_csp", rule_sri, _replace(HTML, "'" + MAP_SOURCE + "'", "''"),
     "not the hash the CSP script-src allows"),
    ("unsafe_inline", rule_sri, _replace(HTML, "'" + MAP_SOURCE + "'", "'" + MAP_SOURCE + "' 'unsafe-inline'"),
     "allows unsafe-inline"),
    ("entry_integrity_removed", rule_html_head, _replace(HTML, ' integrity="' + ENTRY_INTEGRITY + '"', ""),
     "the module script must be one tag with src and integrity"),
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
    ("not_ascii", rule_text, _append(STEPS, "\n// \u00e9\n"), "not ASCII"),
    ("banned_word", rule_text, _append(ROUTER, "\n// " + BANNED[0] + "\n"), "banned word"),
    ("line_cap", rule_text, _append(ROUTER, "x\n" * LINE_CAP), "the cap is"),
    ("users_reset_loses_item", rule_users_section, _replace(HTML, "password check, ", ""), "loses password check"),
]

RULES = [rule_html_head, rule_sri, rule_ids, rule_forbidden, rule_css, rule_text, rule_users_section]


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
