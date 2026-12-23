"""Source pins for the shared look of the website controls and the sign-in page.

index.html links css/controls.css directly after css/site.css. signin.html links css/controls.css, and css/signin.css
keeps no copy of the button and text-field look. These rules pin those links, the served file list and the look that
css/controls.css holds. Not a `test_*.py` file on purpose: the contract-file bijection counts every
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
SIGNIN_HTML = "signin.html"
SIGNIN_LINK = '<link rel="stylesheet" href="css/controls.css">'

# The selector lists the look is read from. A block is found only when its selector list is one of these.
BUTTON_BASE = ["button", ".button"]
BUTTON_PRIMARY = [".button-primary", ".header-button", ".toggle-on"]
FIELD_SIGNIN = ['input:not([type])', 'input[type="text"]', 'input[type="password"]']
FIELD_CONTROLS = FIELD_SIGNIN + ['input[type="search"]', 'input[type="email"]', 'input[type="url"]',
                                 'input[type="number"]']

# The properties of the look. A sign-in rule that names a button or a text field and sets one of them is a copy of
# the look: the sign-in page takes the look from css/controls.css only.
LOOK_PROPS = ["background", "background-color", "color", "border", "border-color", "border-radius", "box-shadow",
              "outline", "font", "font-family", "font-size", "font-weight", "letter-spacing", "line-height",
              "padding", "text-transform", "cursor", "transform"]
TOUCHES_LOOK_RE = re.compile(r"(?:^|[\s>])(?:button|input)\b")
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
    texts = {name: _read(os.path.join(root, WEB, *name.split("/"))) for name in (CONTROLS, SIGNIN, INDEX, SIGNIN_HTML)}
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


def signin_uses_controls_look(texts):
    html, css = texts.get(SIGNIN_HTML), texts.get(SIGNIN)
    if html is None or css is None:
        return [name + ": missing file" for name, text in ((SIGNIN_HTML, html), (SIGNIN, css)) if text is None]
    problems = []
    if SIGNIN_LINK not in html.splitlines():
        problems.append(SIGNIN_HTML + ": no css/controls.css link line")
    for items, decls in _rules(css):
        touched = sorted(item for item in items if TOUCHES_LOOK_RE.search(item))
        look = sorted(prop for prop in decls if prop in LOOK_PROPS)
        if touched and look:
            problems.append("web-fe look: signin.css keeps a look of its own for %s: %s" % (
                ", ".join(touched), ", ".join(look)))
    return problems


def controls_holds_the_look(texts):
    controls = texts.get(CONTROLS)
    if controls is None:
        return [CONTROLS + ": missing file"]
    problems = []
    for label, selectors in (("button", BUTTON_BASE), ("primary", BUTTON_PRIMARY), ("field", FIELD_CONTROLS)):
        decls = _block(controls, selectors)
        if decls is None:
            problems.append("web-fe look: no controls %s rule" % label)
            continue
        for prop, value in decls.items():
            if COLOUR_RE.search(value):
                problems.append("web-fe look: controls %s holds a literal colour in %s: %s" % (label, prop, value))
        for prop in COLOUR_PROPS:
            if prop in decls and "var(--" not in decls[prop]:
                problems.append("web-fe look: controls %s %s is not a token name: %s" % (label, prop, decls[prop]))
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
             "mountMenu({ button: $('nav-menu'), nav: $('site-nav'), document, rows: [$('nav-how'), $('nav-about')], "
             "onRow: () => showBanner('Not available yet.') });\n")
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


RULES = [index_links_controls_css, signin_uses_controls_look, controls_holds_the_look,
         served_list_has_controls_css, site_page_mounts_menu]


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
    ("signin_link_removed", signin_uses_controls_look, _replace(SIGNIN_HTML, SIGNIN_LINK + "\n", ""),
     "no css/controls.css link line"),
    ("signin_button_copy", signin_uses_controls_look,
     _replace(SIGNIN, ".signin button {", "button {\n  border-radius: 5px;\n}\n\n.signin button {"),
     "keeps a look of its own"),
    ("signin_field_copy", signin_uses_controls_look,
     _replace(SIGNIN, ".signin button {", 'input[type="text"] {\n  color: var(--color-text);\n}\n\n.signin button {'),
     "keeps a look of its own"),
    ("controls_field_rule_removed", controls_holds_the_look, _replace(CONTROLS, "input:not([type]),\n", ""),
     "no controls field rule"),
    ("controls_literal_colour", controls_holds_the_look,
     _replace(CONTROLS, "  background: var(--color-surface);\n  color: var(--color-text);\n  font: inherit;",
              "  background: #fff;\n  color: var(--color-text);\n  font: inherit;"),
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
