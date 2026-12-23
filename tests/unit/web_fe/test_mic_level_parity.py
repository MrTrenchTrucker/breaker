import os
import re
import unittest

# The level bar's dBFS bounds are the app's own. This test reads FLOOR_DBFS and CEILING_DBFS
# from the app's level map and from the web level module, as text, and fails, naming the
# constant, when a web value differs from the app's. It does the same for the numbers of the
# noise floor and of the pace of the shown value.
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
APP_MAP_REL = "android/app/src/main/kotlin/dev/breaker/dictation/wiring/LevelMap.kt"
APP_METER_REL = "android/app/src/main/kotlin/dev/breaker/dictation/wiring/LevelMeter.kt"
APP_FLOOR_REL = "android/app/src/main/kotlin/dev/breaker/dictation/wiring/NoiseFloor.kt"
WEB_LEVEL_REL = "server/modules/web-fe/src/main/resources/web/js/mic-level.js"


def read_text(relative):
    with open(os.path.join(ROOT, relative), "r", encoding="utf-8") as handle:
        return handle.read()


def app_bound(source, name, file_label):
    # The app's constant: `const val NAME: Float = -60f`, declared exactly once.
    found = re.findall(r"^\s*const val %s: Float = (-?[0-9]+(?:\.[0-9]+)?)f\s*$" % name, source, re.M)
    if len(found) != 1:
        raise AssertionError("%s: %s must be declared exactly once as a Float constant" % (file_label, name))
    return float(found[0])


def web_bound(source, name, file_label):
    # The web constant: `const NAME = -60;`, declared exactly once.
    found = re.findall(r"^const %s = (-?[0-9]+(?:\.[0-9]+)?);\s*$" % name, source, re.M)
    if len(found) != 1:
        raise AssertionError("%s: %s must be declared exactly once as a number constant" % (file_label, name))
    return float(found[0])


APP_MAP = read_text(APP_MAP_REL)
WEB_LEVEL = read_text(WEB_LEVEL_REL)


class MicLevelParityTest(unittest.TestCase):

    def test_floor_dbfs_equals_app(self):
        app = app_bound(APP_MAP, "FLOOR_DBFS", APP_MAP_REL)
        web = web_bound(WEB_LEVEL, "FLOOR_DBFS", WEB_LEVEL_REL)
        self.assertEqual(web, app,
                         "mic-level.js: FLOOR_DBFS (%r) differs from the app constant LevelMap.FLOOR_DBFS (%r)"
                         % (web, app))

    def test_ceiling_dbfs_equals_app(self):
        app = app_bound(APP_MAP, "CEILING_DBFS", APP_MAP_REL)
        web = web_bound(WEB_LEVEL, "CEILING_DBFS", WEB_LEVEL_REL)
        self.assertEqual(web, app,
                         "mic-level.js: CEILING_DBFS (%r) differs from the app constant LevelMap.CEILING_DBFS (%r)"
                         % (web, app))

    def test_the_room_is_followed_with_the_numbers_of_the_app(self):
        source = read_text(APP_FLOOR_REL)
        for name in ("SEED_SAMPLES", "FALL_DB_PER_SECOND", "RISE_DB_PER_SECOND", "MARGIN_DB", "MIN_SPAN_DB",
                     "SAMPLE_RATE_HZ", "STEP_SAMPLES"):
            found = re.findall(r"^\s*const val %s: (?:Float|Int) = ([0-9_.]+)f?\s*$" % name, source, re.M)
            self.assertEqual(len(found), 1, "%s: %s must be declared exactly once" % (APP_FLOOR_REL, name))
            self.assertEqual(web_bound(WEB_LEVEL, name, WEB_LEVEL_REL), float(found[0].replace("_", "")),
                             "mic-level.js: %s differs from the app constant FloorTuning.%s" % (name, name))

    def test_the_shown_value_falls_by_the_step_of_the_app(self):
        found = re.findall(r"^\s*private const val FALL_PER_UPDATE: Float = 1f / ([0-9]+)f\s*$", read_text(APP_METER_REL), re.M)
        self.assertEqual(len(found), 1, "%s: FALL_PER_UPDATE must be declared exactly once" % APP_METER_REL)
        self.assertEqual(web_bound(WEB_LEVEL, "FALL_STEPS", WEB_LEVEL_REL), float(found[0]),
                         "mic-level.js: the fall of the shown value differs from LevelMeter.FALL_PER_UPDATE")


if __name__ == "__main__":
    unittest.main()
