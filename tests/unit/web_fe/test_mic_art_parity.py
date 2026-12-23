import json
import os
import re
import unittest

# The Home microphone of the website is the app's microphone. This test reads the numbers of the app's art from
# the overlay and ui modules and compares them with js/mic-shapes.js and css/mic-look.css, never with a copy.
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
OVERLAY = "android/modules/overlay/src/main/kotlin/dev/breaker/dictation/overlay/"
HOME_GEOMETRY = "android/ui/src/main/kotlin/dev/breaker/dictation/ui/screen/home/HomeGeometry.kt"
WEB = "server/modules/web-fe/src/main/resources/web/"


def read_text(relative):
    with open(os.path.join(ROOT, relative), "r", encoding="utf-8") as handle:
        return handle.read()


ART = read_text(OVERLAY + "TileArt.kt")
LETTERS = read_text(OVERLAY + "TileLetters.kt")
CONTROLS = read_text(OVERLAY + "TileControlArt.kt")
RULES = read_text(OVERLAY + "TileArtRules.kt")
GEOMETRY = read_text(OVERLAY + "TileArtGeometry.kt")
GLOW = read_text(OVERLAY + "GlowSpec.kt")
SHAPES = read_text(WEB + "js/mic-shapes.js")
LOOK = read_text(WEB + "css/mic-look.css")

ARITY = {"M": 2, "L": 2, "C": 6, "Z": 0}


def app_numbers(source):
    return [float(n) for n in re.findall(r"(\d+(?:\.\d+)?)f", source)]


def app_shapes():
    """Return {name: (ops, numbers)} for the shapes of TileArt.kt."""
    found = re.findall(r"private val (\w+) = ArtShape\(ArtPart\.\w+, intArrayOf\((.*?)\), floatArrayOf\((.*?)\)\)", ART, re.S)
    return {name: ("".join("MLCZ"[int(op)] for op in re.findall(r"\d", ops)), app_numbers(xy)) for name, ops, xy in found}


def web_shape(path):
    """Return (ops, numbers) of one path string, and refuse a command with a wrong count of numbers."""
    ops, numbers = "", []
    for op, rest in re.findall(r"([MLCZ])([^MLCZ]*)", path):
        values = [float(n) for n in rest.split()]
        if len(values) != ARITY[op]:
            raise AssertionError("mic-shapes.js: %s with %d numbers in %s" % (op, len(values), path))
        ops, numbers = ops + op, numbers + values
    return ops, numbers


def web_list(name):
    """Return the text of one frozen list of the art, from its name to its closing bracket."""
    match = re.search(r"\n    %s: Object\.freeze\(\[(.*?)\n    \]\)" % name, SHAPES, re.S)
    if match is None:
        raise AssertionError("mic-shapes.js: the list %s cannot be read" % name)
    return match.group(1)


def app_constant(source, name):
    found = re.findall(r"const val %s(?:: \w+)? = (-?[\d.]+)f?\b" % name, source)
    if len(found) != 1:
        raise AssertionError("%s must be declared once, found %d" % (name, len(found)))
    return float(found[0])


def camel(name):
    head, *rest = name.split("-")
    return head + "".join(word.capitalize() for word in rest)


class MicArtParityTest(unittest.TestCase):

    def check(self, path, app, label):
        ops, numbers = web_shape(path)
        self.assertEqual(ops, app[0], "%s: the commands differ from the app" % label)
        self.assertEqual(numbers, app[1], "%s: the numbers differ from the app" % label)

    def test_every_part_of_the_body_and_the_ledge_is_the_app_shape(self):
        shapes = app_shapes()
        parts = re.findall(r"part\('([\w-]+)', '([^']+)'\)", web_list("body") + web_list("ledge"))
        self.assertEqual(len(parts), 16)
        for name, path in parts:
            self.check(path, shapes[camel(name)], name)

    def test_the_six_bars_are_the_app_slots(self):
        shapes = app_shapes()
        slots = re.findall(r"bar: '([^']+)', top: '([^']+)'", web_list("slots"))
        self.assertEqual(len(slots), 6)
        for index, (bar, top) in enumerate(slots):
            self.check(bar, shapes["slot%dBody" % index], "bar %d" % index)
            self.check(top, shapes["slot%dTop" % index], "strip %d" % index)

    def test_the_word_is_the_app_lettering(self):
        ops = re.search(r"val ops: IntArray = intArrayOf\((.*?)\)", LETTERS, re.S).group(1)
        numbers = re.search(r"val xy: FloatArray = floatArrayOf\((.*?)\n    \)", LETTERS, re.S).group(1)
        app = ("".join("MLCZ"[int(op)] for op in re.findall(r"\d", ops)), app_numbers(numbers))
        self.check("".join(re.findall(r"'([^']+)'", web_list("word"))), app, "word")

    def test_the_cross_and_the_check_are_the_app_control_art(self):
        for web, app in (("cancel", "cancelXy"), ("send", "sendXy")):
            path = re.search(r"\n  %s: Object\.freeze\(\{.*?'(M[^']+)'" % web, SHAPES, re.S).group(1)
            numbers = app_numbers(re.search(r"val %s = floatArrayOf\((.*?)\n    \)" % app, CONTROLS, re.S).group(1))
            self.check(path, ("M" + "L" * (len(numbers) // 2 - 1) + "Z", numbers), web)

    def test_the_glow_has_the_app_numbers(self):
        halo = dict(re.findall(r"(\w+): ([\d.]+)", re.search(r"HALO = Object\.freeze\(\{(.*?)\}\)", SHAPES, re.S).group(1)))
        want = {
            "layers": app_constant(GEOMETRY, "HALO_LAYERS"),
            "power": app_constant(GEOMETRY, "HALO_LAYER_POWER"),
            "alphaInner": app_constant(GEOMETRY, "HALO_ALPHA_INNER"),
            "alphaOuter": app_constant(GEOMETRY, "HALO_ALPHA_OUTER"),
            "centreX": app_constant(RULES, "SILHOUETTE_CENTRE_X"),
            "centreY": app_constant(RULES, "SILHOUETTE_CENTRE_Y"),
            "reach": float(re.search(r"val SCREEN: HaloReach = HaloReach\(sideways = ([\d.]+)f", GLOW).group(1)),
        }
        self.assertEqual({name: float(value) for name, value in halo.items()}, want)
        alphas = [float(a) for a in re.findall(r"^\s+\d -> ([\d.]+)f$", RULES, re.M)]
        self.assertEqual([float(a) for a in re.findall(r"dp: \d+, opacity: ([\d.]+)", SHAPES)], alphas)

    def test_the_cell_has_the_size_of_the_app_slot(self):
        slot = app_constant(read_text(HOME_GEOMETRY), "MIC_SLOT_MAX_DP")
        rule = re.search(r"\.cb-mic-button \{(.*?)\}", LOOK, re.S).group(1)
        self.assertIn("height: calc(%s * var(--u, 1px));" % json.dumps(slot), rule)

    def test_the_shades_are_the_app_factors(self):
        base = re.search(r"\n\.mic-controls \{(.*?)\}", LOOK, re.S).group(1)
        for variable, constant in (
            ("face-key", "TRIGGER_FACE"), ("face-stripe", "TRIGGER_STRIPE"), ("face-left", "LOWER_LEFT"),
            ("face-right", "LOWER_RIGHT"), ("face-ledge", "LEDGE_EDGE"), ("frame-left", "FRAME_LEFT"),
            ("frame-bottom", "FRAME_BOTTOM"), ("frame-right", "FRAME_RIGHT"), ("ledge-face", "LEDGE_FACE"),
            ("ledge-end", "LEDGE_END"), ("bar-top-lit", "SLOT_TOP"), ("bar-top-unlit", "SLOT_TOP"), ("halo", "HALO_LIGHT_SHADE"),
        ):
            factor = app_constant(RULES, constant)
            share, end = re.search(r"--mic-%s: color-mix\(in srgb, var\(--color-[a-z]+\) (\d+)%%, (black|white)\);" % variable, base).groups()
            self.assertEqual((int(share), end), (round(100 * (1 - abs(factor))), "white" if factor > 0 else "black"), variable)


if __name__ == "__main__":
    unittest.main()
