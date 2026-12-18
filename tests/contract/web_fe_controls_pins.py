"""Source pins for the shared look of the website controls and the sign-in page.

index.html links css/controls.css directly after css/site.css. css/signin.css keeps its own copy of the button and
text-field look, because the sign-in page links no other sheet. These rules pin the link, the served file list and
the equal look values of the copies. Not a `test_*.py` file on purpose: the contract-file bijection counts every
`tests/contract/test_*.py` as a module's contract test. Collected through `test_web_fe_contract.py`.

Each rule takes a dict of texts (key to text, None when the file is missing). Each rule has a real-tree test and
firing controls: the real text must pass, and the same text with an edit must fail with the rule's message.
"""

import importlib.util
import os
import re
import unittest

import contract_support

WEB = os.path.join("server", "modules", "web-fe", "src", "main", "resources", "web")
WRITE = os.path.join("server", "modules", "deploy", "scripts", "write-web-manifest.py")
CONTROLS, SIGNIN, INDEX, SERVED = "css/controls.css", "css/signin.css", "index.html", "served"
SITE_LINK = '<link rel="stylesheet" href="css/site.css">'
CONTROLS_LINK = '<link rel="stylesheet" href="css/controls.css">'
SITEPAGE, SITEPAGE_FILE = "sitepage", "js/site-page.js"

# The selector lists the look is read from. A block is found only when its selector list is one of these.
BUTTON_SIGNIN = ["button"]
BUTTON_BASE = ["button", ".button"]
BUTTON_PRIMARY = [".button-primary", ".header-button", ".toggle-on"]
FIELD_SIGNIN = ['input:not([type])', 'input[type="text"]', 'input[type="password"]']
FIELD_CONTROLS = FIELD_SIGNIN + ['input[type="search"]', 'input[type="email"]', 'input[type="url"]',
                                 'input[type="number"]']

# The values that must be equal in the copies. Width and margin-bottom are not compared: the sign-in button
# fills its column, and the site field has a gap under it. The button colours are compared with the primary look,
# because the base look of the site buttons is the neutral surface.
BUTTON_KEYS = ["min-height", "padding", "border", "border-radius", "font-family", "text-transform",
               "letter-spacing", "font-weight", "font-size"]
BUTTON_COLOURS = ["background", "color"]
FIELD_KEYS = ["min-height", "padding", "border", "border-radius", "background", "color", "font"]
COLOUR_PROPS = ["background", "color"]
COLOUR_RE = re.compile(r"#[0-9A-Fa-f]{3,8}\b|\b(?:rgba?|hsla?)\(", re.I)
COMMENT_RE = re.compile(r"/\*.*?\*/", re.S)
LINE_COMMENT_RE = re.compile(r"//[^\n]*")
RULE_RE = re.compile(r"([^{}]+)\{([^{}]*)\}")

_SERVED = {}


def _read(path):
    try:
        with open(path, encoding="utf-8") as fh:
            return fh.read()
    except (OSError, UnicodeDecodeError):
        return None


def served_paths(root):
    """The served file paths, from the producer that writes the website manifest."""
    if root not in _SERVED:
        spec = importlib.util.spec_from_file_location("web_manifest", os.path.join(root, WRITE))
        if spec is None or spec.loader is None:
            raise AssertionError("cannot load the served tree from " + WRITE)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        _SERVED[root] = [rel for rel, _data in module.served_tree()]
    return _SERVED[root]


def load_inputs(root):
    texts = {name: _read(os.path.join(root, WEB, *name.split("/"))) for name in (CONTROLS, SIGNIN, INDEX)}
    texts[SERVED] = served_paths(root)
    texts[SITEPAGE] = _read(os.path.join(root, WEB, *SITEPAGE_FILE.split("/")))
    return texts


def _rules(text):
    """Every rule as (set of its selectors, {property: value}), with comments removed and values on a line."""
    bare = COMMENT_RE.sub("", text)
    out = []
    for selector, body in RULE_RE.findall(bare):
        items = frozenset(part.strip() for part in selector.split(","))
        decls = {}
        for decl in body.split(";"):
            if ":" in decl:
                prop, value = decl.split(":", 1)
                decls[prop.strip()] = " ".join(value.split())
        out.append((items, decls))
    return out


def _block(text, selectors):
    wanted = frozenset(selectors)
    for items, decls in _rules(text):
        if items == wanted:
            return decls
    return None


def button_look_drift(texts):
    controls, signin = texts.get(CONTROLS), texts.get(SIGNIN)
    if controls is None or signin is None:
        return [name + ": missing file" for name, text in ((CONTROLS, controls), (SIGNIN, signin)) if text is None]
    found = {
        "signin button": _block(signin, BUTTON_SIGNIN),
        "controls button": _block(controls, BUTTON_BASE),
        "controls primary": _block(controls, BUTTON_PRIMARY),
        "signin field": _block(signin, FIELD_SIGNIN),
        "controls field": _block(controls, FIELD_CONTROLS),
    }
    problems = ["web-fe look: no %s rule" % label for label, decls in found.items() if decls is None]
    if problems:
        return problems
    for label, decls in found.items():
        for prop, value in decls.items():
            if COLOUR_RE.search(value):
                problems.append("web-fe look: %s holds a literal colour in %s: %s" % (label, prop, value))
        for prop in COLOUR_PROPS:
            if prop in decls and "var(--" not in decls[prop]:
                problems.append("web-fe look: %s %s is not a token name: %s" % (label, prop, decls[prop]))
    pairs = [
        ("signin button", "controls button", BUTTON_KEYS),
        ("signin button", "controls primary", BUTTON_COLOURS),
        ("signin field", "controls field", FIELD_KEYS),
    ]
    for left, right, keys in pairs:
        for prop in keys:
            if found[left].get(prop) != found[right].get(prop):
                problems.append("web-fe look: %s %s is %s, but %s %s is %s" % (
                    left, prop, found[left].get(prop), right, prop, found[right].get(prop)))
    return problems


def index_links_controls_css(texts):
    html = texts.get(INDEX)
    if html is None:
        return [INDEX + ": missing file"]
    lines = html.splitlines()
    count = lines.count(CONTROLS_LINK)
    if count != 1:
        return [INDEX + ": links css/controls.css %d times, expected once" % count]
    if SITE_LINK not in lines:
        return [INDEX + ": no css/site.css link to follow"]
    if lines.index(CONTROLS_LINK) != lines.index(SITE_LINK) + 1:
        return [INDEX + ": css/controls.css is not on the line after css/site.css"]
    return []


def served_list_has_controls_css(texts):
    paths = texts.get(SERVED)
    if paths is None:
        return [SERVED + ": missing list"]
    return [] if CONTROLS in paths else ["served file list holds no " + CONTROLS]


MENU_IMPORT = "import { mountMenu } from './menu-toggle.js';\n"
MENU_LINE = ("  if ($('nav-menu') !== null && $('site-nav') !== null) "
             "mountMenu({ button: $('nav-menu'), nav: $('site-nav'), document });\n")
MENU_IMPORT_RE = re.compile(r"import\s*\{\s*mountMenu\s*\}\s*from\s*['\"]\./menu-toggle\.js['\"]\s*;")
MENU_CALL_RE = re.compile(r"\bmountMenu\s*\([^\n]*")
MENU_BUTTON_RE = re.compile(r"\bbutton\s*:\s*\$\('nav-menu'\)")
MENU_NAV_RE = re.compile(r"\bnav\s*:\s*\$\('site-nav'\)")


def site_page_mounts_menu(texts):
    """The site page imports mountMenu and calls it with the menu button and the site navigation."""
    text = texts.get(SITEPAGE)
    if text is None:
        return [SITEPAGE_FILE + ": missing file"]
    bare = LINE_COMMENT_RE.sub("", text)
    problems = []
    if MENU_IMPORT_RE.search(bare) is None:
        problems.append(SITEPAGE_FILE + ": the import of mountMenu from './menu-toggle.js' is missing")
    call = MENU_CALL_RE.search(bare)
    if call is None:
        return problems + [SITEPAGE_FILE + ": no call to mountMenu( exists"]
    if MENU_BUTTON_RE.search(call.group(0)) is None:
        problems.append(SITEPAGE_FILE + ": the mountMenu call does not pass button: $('nav-menu')")
    if MENU_NAV_RE.search(call.group(0)) is None:
        problems.append(SITEPAGE_FILE + ": the mountMenu call does not pass nav: $('site-nav')")
    return problems


RULES = [index_links_controls_css, button_look_drift, served_list_has_controls_css, site_page_mounts_menu]


def check_controls_sources(root):
    texts = load_inputs(root)
    return [problem for rule in RULES for problem in rule(texts)]


def _replace(name, old, new):
    def change(texts):
        if texts[name].count(old) != 1:
            raise AssertionError("the control anchor is not unique: " + old)
        out = dict(texts)
        out[name] = texts[name].replace(old, new, 1)
        return out
    return change


def _drop(name, path):
    def change(texts):
        if path not in texts[name]:
            raise AssertionError("the control anchor is missing: " + path)
        out = dict(texts)
        out[name] = [entry for entry in texts[name] if entry != path]
        return out
    return change


CONTROLS_ROWS = [
    ("link_removed", index_links_controls_css, _replace(INDEX, CONTROLS_LINK + "\n", ""),
     "links css/controls.css 0 times"),
    ("link_before_site", index_links_controls_css,
     _replace(INDEX, SITE_LINK + "\n" + CONTROLS_LINK, CONTROLS_LINK + "\n" + SITE_LINK),
     "not on the line after"),
    ("served_no_css", served_list_has_controls_css, _drop(SERVED, CONTROLS),
     "holds no css/controls.css"),
    ("radius_drift", button_look_drift,
     _replace(SIGNIN, "  border-radius: var(--radius);\n  text-transform: uppercase;",
              "  border-radius: 5px;\n  text-transform: uppercase;"),
     "signin button border-radius"),
    ("padding_drift", button_look_drift,
     _replace(CONTROLS, "padding: var(--space-s) var(--space-l);", "padding: var(--space-s) var(--space-m);"),
     "signin button padding"),
    ("literal_colour", button_look_drift,
     _replace(SIGNIN, "  background: var(--color-primary);\n  color: var(--color-bg);",
              "  background: #fff;\n  color: var(--color-bg);"),
     "holds a literal colour"),
    ("menu_call_removed", site_page_mounts_menu, _replace(SITEPAGE, MENU_LINE, ""),
     "no call to mountMenu("),
    ("menu_import_removed", site_page_mounts_menu, _replace(SITEPAGE, MENU_IMPORT, ""),
     "the import of mountMenu"),
    ("menu_call_in_comment", site_page_mounts_menu,
     _replace(SITEPAGE, MENU_LINE, "  // " + MENU_LINE.strip() + "\n"),
     "no call to mountMenu("),
    ("menu_button_other", site_page_mounts_menu,
     _replace(SITEPAGE, "button: $('nav-menu')", "button: $('other')"),
     "does not pass button"),
    ("menu_nav_other", site_page_mounts_menu,
     _replace(SITEPAGE, "nav: $('site-nav')", "nav: $('other')"),
     "does not pass nav"),
]


def _control_test(rule, change, fragment):
    def test(self):
        self.assertEqual(rule(self.texts), [], "the real text fails the rule")
        problems = rule(change(self.texts))
        self.assertTrue(any(fragment in problem for problem in problems),
                        "the rule did not report the edit: " + repr(problems))
    return test


class WebFeControlsPinsTest(unittest.TestCase):

    def setUp(self):
        self.texts = load_inputs(contract_support.ROOT)

    def test_real_tree_is_clean(self):
        self.assertEqual(check_controls_sources(contract_support.ROOT), [])

    def test_every_input_is_there(self):
        # The site page source is read by its own rule, so its absence is reported with the other inputs.
        self.assertEqual([name for name in (CONTROLS, SIGNIN, INDEX, SITEPAGE) if self.texts.get(name) is None], [])


for _name, _rule, _change, _fragment in CONTROLS_ROWS:
    setattr(WebFeControlsPinsTest, "test_control_" + _name, _control_test(_rule, _change, _fragment))
