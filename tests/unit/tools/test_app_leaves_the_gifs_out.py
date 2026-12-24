"""The app leaves the website's moving pictures and script of the information pages out of its file.

The pictures of the How it works page come from the shared module, which also holds one GIF for each of them for
the website, several megabytes in all. The build file of the app keeps the GIFs and the script out; this test
reads that rule. What a finished app file holds is read only when the environment variable BREAKER_APK names one.
"""
import os
import re
import unittest
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))

BUILD_FILE = "android/app/build.gradle.kts"
SOURCE = "shared/modules/info-pages/src/main/resources"
PICTURES = "info-pages/pictures/"
LEFT_OUT = ("info-pages/pictures/*.gif", "info-pages/info-pages.js")
TEXTS = ("info-pages/how-it-works.txt", "info-pages/about.txt")
PICTURE_COUNT = 10


def rule_problems(build_text):
    """The patterns that no packaging rule of the build file leaves out."""
    code = re.sub(r"//[^\n]*", "", build_text)
    found = re.search(r"packaging\s*\{\s*resources\s*\{\s*excludes\s*\+=\s*([^\n]*)", code)
    listed = re.findall(r'"([^"]*)"', found.group(1)) if found else []
    return ["%s is not left out of the app" % pattern for pattern in LEFT_OUT if pattern not in listed]


def source_pictures(root):
    folder = os.path.join(root, SOURCE, "info-pages", "pictures")
    return sorted(PICTURES + name for name in os.listdir(folder) if name.startswith("hiw-") and name.endswith(".png"))


def problems_of(names, pictures):
    """What is wrong with the names inside an app file, given the pictures of the source."""
    problems = ["%s is in the app" % name for name in names if name.endswith(".gif")]
    problems += ["info-pages/info-pages.js is in the app" for name in names if name == "info-pages/info-pages.js"]
    held = sorted(name for name in names if name.startswith(PICTURES + "hiw-") and name.endswith(".png"))
    if len(pictures) != PICTURE_COUNT:
        problems.append("the source holds %d pictures, not %d" % (len(pictures), PICTURE_COUNT))
    problems += ["%s is missing from the app" % name for name in pictures if name not in held]
    problems += ["%s is not a picture of the source" % name for name in held if name not in pictures]
    problems += ["%s is missing from the app" % name for name in TEXTS if name not in names]
    return problems


class TheBuildFileLeavesThemOutTest(unittest.TestCase):

    def test_the_build_file_leaves_the_gifs_and_the_script_out(self):
        with open(os.path.join(ROOT, BUILD_FILE), encoding="utf-8") as handle:
            self.assertEqual(rule_problems(handle.read()), [])

    def test_the_source_holds_the_ten_pictures(self):
        self.assertEqual(len(source_pictures(ROOT)), PICTURE_COUNT)


class TheReadingFiresTest(unittest.TestCase):
    """Made-up lists and build texts: each fault is reported by name."""

    PICTURES_MADE_UP = [PICTURES + "hiw-%02d.png" % number for number in range(1, PICTURE_COUNT + 1)]
    GOOD = PICTURES_MADE_UP + list(TEXTS)

    def test_a_good_list_is_clean(self):
        self.assertEqual(problems_of(self.GOOD, self.PICTURES_MADE_UP), [])

    def test_each_fault_names_its_file(self):
        cases = (
            (self.GOOD + [PICTURES + "hiw-01.gif"], "hiw-01.gif is in the app"),
            (self.GOOD + ["info-pages/info-pages.js"], "info-pages.js is in the app"),
            (self.GOOD[1:], "hiw-01.png is missing"),
            (self.GOOD + [PICTURES + "hiw-11.png"], "hiw-11.png is not a picture of the source"),
            (self.GOOD[:-1], "about.txt is missing"),
        )
        for names, wanted in cases:
            with self.subTest(wanted):
                problems = problems_of(names, self.PICTURES_MADE_UP)
                self.assertEqual(len(problems), 1, problems)
                self.assertIn(wanted, problems[0])

    def test_a_build_file_without_the_rule_is_reported(self):
        good = 'packaging {\n resources { excludes += listOf("%s", "%s") }\n}' % LEFT_OUT
        self.assertEqual(rule_problems(good), [])
        self.assertEqual(len(rule_problems("android { }")), 2)
        self.assertEqual(len(rule_problems("// " + good.replace("\n", " "))), 2)
        self.assertEqual(rule_problems(good.replace(', "%s"' % LEFT_OUT[1], "")),
                         ["%s is not left out of the app" % LEFT_OUT[1]])


class TheAppFileTest(unittest.TestCase):

    def test_the_app_file_holds_the_pictures_and_no_gif(self):
        path = os.environ.get("BREAKER_APK")
        if not path:
            self.skipTest("no app file is named in BREAKER_APK; it runs on the built app file, outside this test run")
        with zipfile.ZipFile(path) as app:
            self.assertEqual(problems_of(app.namelist(), source_pictures(ROOT)), [])


if __name__ == "__main__":
    unittest.main()
