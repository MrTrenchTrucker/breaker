import os
import re
import unittest

# The logo of the website is as high as the logo of the app, in the top bar and in the menu: the number is read from
# HomeGeometry.kt and compared with css/site.css, never with a copy. In the menu the filled ground of each picture must
# come out as the surface colour after the blend of its rule; that is worked out from the picture, the rule and the tokens.
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
HOME_GEOMETRY = "android/ui/src/main/kotlin/dev/breaker/dictation/ui/screen/home/HomeGeometry.kt"
WEB = "server/modules/web-fe/src/main/resources/web/"
SITE_CSS = WEB + "css/site.css"
TOKENS_CSS = "shared/modules/ui-tokens/src/main/resources/tokens.css"


def read_text(relative):
    with open(os.path.join(ROOT, relative), "r", encoding="utf-8") as handle:
        return handle.read()


def app_value(name):
    """Return the text of one constant of HomeGeometry.kt, for example 68f / 1.5f."""
    found = re.findall(r"const val %s: Float = ([^\n]+)" % name, read_text(HOME_GEOMETRY))
    if len(found) != 1:
        raise AssertionError("%s must be declared once, found %d" % (name, len(found)))
    return found[0].strip()


def channels(colour):
    return [int(colour[at:at + 2], 16) for at in (1, 3, 5)]


BLENDS = {
    "multiply": lambda top, under: round(top * under / 255),
    "lighten": max,
}


class LogoParityTest(unittest.TestCase):

    def test_the_menu_logo_of_the_app_takes_the_size_of_the_top_logo(self):
        self.assertEqual(app_value("DRAWER_LOGO_H_DP"), "LOGO_H_DP")

    def test_the_website_writes_the_logo_height_as_the_app_does(self):
        height = app_value("LOGO_H_DP")
        self.assertRegex(height, r"^\d+f \* \d+f / \d+f$")
        rules = re.findall(r"\n\.brand-logo \{(.*?)\}", read_text(SITE_CSS), re.S)
        self.assertEqual(len(rules), 1, "site.css: .brand-logo must have one rule")
        self.assertIn("height: calc(%s * var(--u, 1px));" % height.replace("f", ""), rules[0])

    def test_the_header_moves_the_logo_up_by_the_share_the_app_does(self):
        share = re.fullmatch(r"LOGO_H_DP \* (\d+)f / (\d+)f", app_value("LOGO_RISE_DP"))
        self.assertIsNotNone(share, "HomeGeometry.kt: LOGO_RISE_DP is not a share of the logo")
        moved = re.findall(r"\n\.brand \.brand-logo \{ transform: translateY\(-([\d.]+)%\); \}", read_text(SITE_CSS))
        self.assertEqual([float(one) for one in moved], [100 * int(share.group(1)) / int(share.group(2))])


    def test_the_ground_of_each_picture_blends_into_the_surface_of_the_menu(self):
        surfaces = re.findall(r"--color-surface: (#[0-9A-Fa-f]{6});", read_text(TOKENS_CSS))
        self.assertEqual(len(surfaces), 3, "tokens.css: the light surface and the dark one twice")
        self.assertEqual(surfaces[1], surfaces[2])
        for scheme, surface in (("light", surfaces[0]), ("dark", surfaces[1])):
            picture = read_text(WEB + "img/breaker-logo-%s.svg" % scheme)
            ground = re.search(r'<path d="M0 0 L1536 0 [^"]*" fill="(#[0-9a-f]{6})"/>', picture).group(1)
            rule = re.findall(r"\n\.nav-logo \.brand-logo-%s \{ mix-blend-mode: ([a-z]+); \}" % scheme, read_text(SITE_CSS))
            self.assertEqual(len(rule), 1, "site.css: the %s picture has no blend in the menu" % scheme)
            seen = [BLENDS[rule[0]](top, under) for top, under in zip(channels(ground), channels(surface))]
            self.assertEqual(seen, channels(surface), "the %s picture shows its ground as a box in the menu" % scheme)


if __name__ == "__main__":
    unittest.main()
