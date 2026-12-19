import os
import re
import unittest
import xml.etree.ElementTree as ET
from html.parser import HTMLParser

# The repository root, derived from this file's own location (tests/unit/web_fe/).
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
WEB_ROOT = os.path.join(ROOT, "server", "modules", "web-fe", "src", "main", "resources", "web")
IMG_ROOT = os.path.join(WEB_ROOT, "img")
SVG_FILES = ["breaker-logo-light.svg", "breaker-logo-dark.svg", "breaker-icon.svg"]
PAGES = ["index.html", "signin.html"]
# The class prefix of the logo images on each page, and of the switch rules in each stylesheet.
LOGO_PREFIX = {"index.html": "brand-logo", "signin.html": "signin-logo"}
CSS_PREFIX = {"site.css": "brand-logo", "signin.css": "signin-logo"}


class TagCollector(HTMLParser):
    """Collects every start tag of a page, with its attributes, in document order."""

    def __init__(self):
        HTMLParser.__init__(self)
        self.tags = []

    def handle_starttag(self, tag, attrs):
        self.tags.append((tag, dict((name, value or "") for name, value in attrs)))


def read_text(path):
    with open(path, "r", encoding="utf-8") as handle:
        return handle.read()


def page_tags(page):
    collector = TagCollector()
    collector.feed(read_text(os.path.join(WEB_ROOT, page)))
    collector.close()
    return collector.tags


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


class SvgAssetsTest(unittest.TestCase):

    def svg_root(self, name):
        path = os.path.join(IMG_ROOT, name)
        if not os.path.isfile(path):
            self.fail("web/img is missing %s" % name)
        try:
            return ET.parse(path).getroot()
        except ET.ParseError as error:
            self.fail("%s is not well-formed XML: %s" % (name, error))

    def test_svg_files_exist_under_web_img(self):
        for name in SVG_FILES:
            self.assertTrue(os.path.isfile(os.path.join(IMG_ROOT, name)), "web/img is missing %s" % name)

    def test_svg_files_are_well_formed_xml(self):
        for name in SVG_FILES:
            self.assertIsNotNone(self.svg_root(name), "%s has no root element" % name)

    def test_svg_files_have_no_script_element(self):
        for name in SVG_FILES:
            for element in self.svg_root(name).iter():
                local = str(element.tag).rsplit("}", 1)[-1]
                self.assertNotEqual(local.lower(), "script", "%s has a script element" % name)

    def test_svg_files_have_no_external_http_href(self):
        for name in SVG_FILES:
            for element in self.svg_root(name).iter():
                for attribute, value in element.attrib.items():
                    if attribute.rsplit("}", 1)[-1] != "href":
                        continue
                    self.assertFalse(
                        value.strip().lower().startswith(("http://", "https://")),
                        "%s has an external href: %s" % (name, value),
                    )


class PageAssetsTest(unittest.TestCase):

    def test_each_page_links_the_breaker_icon_once(self):
        for page in PAGES:
            matches = [
                attributes for tag, attributes in page_tags(page)
                if tag == "link" and attributes.get("rel") == "icon"
                and attributes.get("type") == "image/svg+xml" and attributes.get("href") == "img/breaker-icon.svg"
            ]
            self.assertEqual(len(matches), 1, "%s: icon link count is %d, expected 1" % (page, len(matches)))

    def test_each_page_has_a_light_and_a_dark_logo_with_alt_text(self):
        for page in PAGES:
            images = [attributes for tag, attributes in page_tags(page) if tag == "img"]
            for scheme in ("light", "dark"):
                wanted = LOGO_PREFIX[page] + "-" + scheme
                found = [attributes for attributes in images if wanted in attributes.get("class", "").split()]
                self.assertEqual(len(found), 1, "%s: img class %s count is %d, expected 1" % (page, wanted, len(found)))
                self.assertTrue(found[0].get("alt", "").strip(), "%s: img class %s has no alt text" % (page, wanted))

    def test_every_img_src_on_each_page_is_a_file_under_web_img(self):
        for page in PAGES:
            for tag, attributes in page_tags(page):
                if tag != "img":
                    continue
                src = attributes.get("src", "")
                self.assertTrue(src.startswith("img/"), "%s: img src %s is not under img/" % (page, src))
                self.assertTrue(
                    os.path.isfile(os.path.join(IMG_ROOT, src[len("img/"):])),
                    "%s: img src %s is not a file under web/img" % (page, src),
                )

    def test_csp_img_src_allows_self_and_nothing_else(self):
        for page in PAGES:
            policies = [
                attributes.get("content", "") for tag, attributes in page_tags(page)
                if tag == "meta" and attributes.get("http-equiv", "").lower() == "content-security-policy"
            ]
            self.assertEqual(len(policies), 1, "%s: Content-Security-Policy meta count is %d, expected 1" % (page, len(policies)))
            sources = [
                directive.split()[1:] for directive in policies[0].split(";")
                if directive.split() and directive.split()[0] == "img-src"
            ]
            self.assertEqual(sources, [["'self'"]], "%s: img-src must be 'self' only, found %r" % (page, sources))

    def test_home_hero_has_a_light_and_a_dark_logo_with_alt_text(self):
        images = [attributes for tag, attributes in page_tags("index.html") if tag == "img"]
        for scheme in ("light", "dark"):
            wanted = "hero-logo-" + scheme
            found = [attributes for attributes in images if wanted in attributes.get("class", "").split()]
            self.assertEqual(len(found), 1, "index.html: img class %s count is %d, expected 1" % (wanted, len(found)))
            self.assertTrue(found[0].get("alt", "").strip(), "index.html: img class %s has no alt text" % wanted)


class SwitchRulesTest(unittest.TestCase):

    def test_each_stylesheet_switches_the_logo_by_colour_scheme(self):
        for sheet, prefix in CSS_PREFIX.items():
            text = read_text(os.path.join(WEB_ROOT, "css", sheet))
            block = media_block(text, "@media (prefers-color-scheme: dark)")
            for scheme in ("light", "dark"):
                self.assertIn(
                    "." + prefix + "-" + scheme, block,
                    "css/%s: the prefers-color-scheme block does not name .%s-%s" % (sheet, prefix, scheme),
                )
            for rule in (
                ':root[data-theme="dark"] .%s-light' % prefix,
                ':root[data-theme="dark"] .%s-dark' % prefix,
                ':root[data-theme="light"] .%s-dark' % prefix,
            ):
                self.assertIn(rule, text, "css/%s: the theme rule %s is missing" % (sheet, rule))
            hidden = re.search(r"(?m)^\.%s-dark\s*\{[^}]*display:\s*none" % re.escape(prefix), text)
            self.assertIsNotNone(hidden, "css/%s: .%s-dark is not hidden by default" % (sheet, prefix))

    def test_site_css_switches_the_hero_logo_by_colour_scheme(self):
        text = read_text(os.path.join(WEB_ROOT, "css", "site.css"))
        block = media_block(text, "@media (prefers-color-scheme: dark)")
        for scheme in ("light", "dark"):
            self.assertIn(".hero-logo-" + scheme, block,
                          "css/site.css: the prefers-color-scheme block does not name .hero-logo-%s" % scheme)
        for rule in (
            ':root[data-theme="dark"] .hero-logo-light',
            ':root[data-theme="dark"] .hero-logo-dark',
            ':root[data-theme="light"] .hero-logo-dark',
        ):
            self.assertIn(rule, text, "css/site.css: the theme rule %s is missing" % rule)
        hidden = re.search(r"(?m)^\.hero-logo-dark\s*\{[^}]*display:\s*none", text)
        self.assertIsNotNone(hidden, "css/site.css: .hero-logo-dark is not hidden by default")


if __name__ == "__main__":
    unittest.main()
