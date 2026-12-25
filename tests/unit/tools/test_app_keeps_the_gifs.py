"""The app keeps the moving pictures of the information pages in its file and leaves the website's scripts out.

The pictures of the How it works page come from the shared module: a PNG for each section and a GIF that the app
plays on that page. The module also holds scripts that only the website runs. The build file of the app must keep
the pictures and leave every script out; this test reads that rule. What a finished app file holds is read only
when the environment variable BREAKER_APK names one.
"""
import os
import re
import unittest
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))

BUILD_FILE = "android/app/build.gradle.kts"
SOURCE = "shared/modules/info-pages/src/main/resources"
PAGES = "info-pages/"
PICTURES = "info-pages/pictures/"
LEFT_OUT = ("info-pages/*.js",)
TEXTS = ("info-pages/how-it-works.txt", "info-pages/about.txt")
PICTURE_COUNT = 10
GIF_COUNT = 10

QUOTED = r'"(?:[^"\\\n]|\\.)*"'
GLOB_SIGNS = {"**": ".*", "*": "[^/]*", "?": "[^/]"}


def without_comments(text):
    """Quoted texts stay whole: a pattern such as "**/*.js" holds the signs of a comment."""
    return re.sub(QUOTED + r"|//[^\n]*|/\*.*?\*/", lambda found: found.group(0) if found.group(0)[0] == '"' else " ",
                  text, flags=re.S)


def blocks(code, name):
    """The text inside each `name { ... }`; braces in quoted texts do not count."""
    found = []
    for start in re.finditer(r"\b%s\s*\{" % name, code):
        depth = 1
        for sign in re.finditer(QUOTED + r"|[{}]", code[start.end():]):
            depth += {"{": 1, "}": -1}.get(sign.group(0), 0)
            if depth == 0:
                found.append(code[start.end():start.end() + sign.start()])
                break
    return found


def expression(pattern):
    """The packaging pattern as a regular expression: `*` stops at a slash, `**` does not."""
    done = ""
    for part in re.split(r"(\*\*|[*?]|\{[^}]*\}|\[[^\]]+\])", pattern):
        if part[:1] == "{" and part[-1:] == "}":
            done += "(?:%s)" % "|".join(expression(choice) for choice in part[1:-1].split(","))
        elif part[:1] == "[" and part[-1:] == "]":
            done += re.sub(r"^\[!", "[^", part)
        else:
            done += GLOB_SIGNS.get(part, re.escape(part))
    return done


def matches(pattern, name):
    """Does the packaging pattern take in the file; a leading slash makes no difference."""
    return re.fullmatch(expression(pattern.lstrip("/")), name) is not None


def rule_problems(build_text, gifs):
    """What is wrong with the packaging rules of the build file, given the GIFs of the source."""
    code = without_comments(build_text)
    packaging = blocks(code, "packaging")
    excluded = [text for block in packaging for inner in blocks(block, "resources")
                for text in re.findall(r"\bexcludes\s*\+=\s*((?:listOf|setOf)\([^)]*\)|%s)" % QUOTED, inner)]
    listed = [text for rule in excluded for text in re.findall(r'"([^"]*)"', rule)]
    problems = ["%s is not left out of the app" % pattern for pattern in LEFT_OUT if pattern not in listed]
    # Any quoted text counts here, however it is written: a rule this test cannot read must not hide a lost picture.
    written = packaging + re.findall(r"\bpackaging\.[^\n]*", code) + blocks(code, r"packaging\.[\w.]+")
    patterns = dict.fromkeys(text for block in written for text in re.findall(r'"([^"]*)"', block))
    problems += ['the GIFs are left out of the app by "%s"' % pattern for pattern in patterns
                 if any(matches(pattern, gif) for gif in gifs)]
    return problems


def source_pictures(root, ending=".png"):
    folder = os.path.join(root, SOURCE, "info-pages", "pictures")
    return sorted(PICTURES + name for name in os.listdir(folder) if name.startswith("hiw-") and name.endswith(ending))


def problems_of(names, pictures, gifs):
    """What is wrong with the names inside an app file, given the pictures and the GIFs of the source."""
    problems = ["%s is in the app" % name for name in names if name.startswith(PAGES) and name.endswith(".js")]
    held = sorted(name for name in names
                  if name.endswith(".gif") or name.startswith(PICTURES + "hiw-") and name.endswith(".png"))
    for kind, wanted, count in (("pictures", pictures, PICTURE_COUNT), ("GIFs", gifs, GIF_COUNT)):
        if len(wanted) != count:
            problems.append("the source holds %d %s, not %d" % (len(wanted), kind, count))
        problems += ["%s is missing from the app" % name for name in wanted if name not in held]
    problems += ["%s is not a picture of the source" % name for name in held if name not in pictures + gifs]
    problems += ["%s is missing from the app" % name for name in TEXTS if name not in names]
    return problems


class TheBuildFileKeepsThemTest(unittest.TestCase):

    def test_the_build_file_keeps_the_gifs_and_leaves_the_scripts_out(self):
        with open(os.path.join(ROOT, BUILD_FILE), encoding="utf-8") as handle:
            self.assertEqual(rule_problems(handle.read(), source_pictures(ROOT, ".gif")), [])

    def test_the_source_holds_the_ten_pictures(self):
        self.assertEqual(len(source_pictures(ROOT)), PICTURE_COUNT)

    def test_the_source_holds_the_ten_gifs_each_with_its_still_picture(self):
        gifs = source_pictures(ROOT, ".gif")
        self.assertEqual(len(gifs), GIF_COUNT)
        self.assertIn(PICTURES + "hiw-01-home.gif", gifs)
        stills = source_pictures(ROOT)
        self.assertEqual([gif for gif in gifs if gif[:-4] + ".png" not in stills], [])


class TheReadingFiresTest(unittest.TestCase):
    """Made-up lists and build texts: each fault is reported by name."""

    PICTURES_MADE_UP = [PICTURES + "hiw-%02d.png" % number for number in range(1, PICTURE_COUNT + 1)]
    GIFS_MADE_UP = [PICTURES + "hiw-%02d.gif" % number for number in range(1, GIF_COUNT + 1)]
    GOOD = PICTURES_MADE_UP + GIFS_MADE_UP + list(TEXTS)
    RULE = 'packaging {\n resources { excludes += listOf("%s") }\n}' % LEFT_OUT

    def test_a_good_list_is_clean(self):
        self.assertEqual(problems_of(self.GOOD, self.PICTURES_MADE_UP, self.GIFS_MADE_UP), [])

    def test_each_fault_names_its_file(self):
        cases = (
            ([name for name in self.GOOD if name != PICTURES + "hiw-01.gif"], "hiw-01.gif is missing from the app"),
            (self.GOOD + ["info-pages/info-pages.js"], "info-pages.js is in the app"),
            (self.GOOD + ["info-pages/about-layout.js"], "about-layout.js is in the app"),
            (self.GOOD + ["info-pages/more/deep.js"], "deep.js is in the app"),
            (self.GOOD[1:], "hiw-01.png is missing"),
            (self.GOOD + [PICTURES + "hiw-11.png"], "hiw-11.png is not a picture of the source"),
            (self.GOOD + ["res/other.gif"], "other.gif is not a picture of the source"),
            (self.GOOD[:-1], "about.txt is missing"),
        )
        for names, wanted in cases:
            with self.subTest(wanted):
                problems = problems_of(names, self.PICTURES_MADE_UP, self.GIFS_MADE_UP)
                self.assertEqual(len(problems), 1, problems)
                self.assertIn(wanted, problems[0])

    def test_a_list_without_any_gif_names_each_missing_one(self):
        names = [name for name in self.GOOD if not name.endswith(".gif")]
        self.assertEqual(problems_of(names, self.PICTURES_MADE_UP, self.GIFS_MADE_UP),
                         ["%s is missing from the app" % name for name in self.GIFS_MADE_UP])

    def test_a_source_without_gifs_is_reported(self):
        names = [name for name in self.GOOD if not name.endswith(".gif")]
        self.assertEqual(problems_of(names, self.PICTURES_MADE_UP, []), ["the source holds 0 GIFs, not 10"])

    def test_a_build_file_without_the_rule_is_reported(self):
        lost = ["info-pages/*.js is not left out of the app"]
        self.assertEqual(rule_problems(self.RULE, self.GIFS_MADE_UP), [])
        self.assertEqual(rule_problems("android { }", self.GIFS_MADE_UP), lost)
        self.assertEqual(rule_problems("// " + self.RULE.replace("\n", " "), self.GIFS_MADE_UP), lost)
        self.assertEqual(rule_problems("/* %s */" % self.RULE, self.GIFS_MADE_UP), lost)
        self.assertEqual(rule_problems(self.RULE.replace("excludes", "pickFirsts"), self.GIFS_MADE_UP), lost)
        self.assertEqual(rule_problems(self.RULE.replace("resources", "jniLibs"), self.GIFS_MADE_UP), lost)
        self.assertEqual(rule_problems(self.RULE.replace("*.js", "pictures/*.gif"), self.GIFS_MADE_UP),
                         lost + ['the GIFs are left out of the app by "info-pages/pictures/*.gif"'])

    def test_a_rule_that_loses_a_gif_is_reported_wherever_it_stands(self):
        for pattern in ("**/*.gif", "**.gif", "/info-pages/pictures/*", "info-pages/**", "**/hiw-0?.gif",
                        "**/*.{webp,gif}", PICTURES + "hiw-0[1-9].gif", PICTURES + "hiw-10.gif"):
            wanted = ['the GIFs are left out of the app by "%s"' % pattern]
            second = 'packaging {\n resources {\n  excludes += "%s"\n  excludes += "%s"\n }\n}' % (LEFT_OUT[0], pattern)
            for text in (second, self.RULE + '\npackaging.resources.excludes.add("%s")' % pattern,
                         self.RULE + '\npackaging.resources {\n excludes += "%s"\n}' % pattern,
                         self.RULE + '\npackaging { resources { excludes.add("%s") } }' % pattern):
                with self.subTest(pattern=pattern, text=text):
                    self.assertEqual(rule_problems(text, self.GIFS_MADE_UP), wanted)

    def test_a_pattern_that_takes_in_no_gif_is_quiet(self):
        for pattern in ("*.gif", "info-pages/*", "info-pages/*.gif", "META-INF/{AL2.0,LGPL2.1}", "**/*.{png,webp}",
                        "**/hiw-?.gif", "**/hiw-[!01]*.gif"):
            with self.subTest(pattern):
                text = self.RULE.replace(LEFT_OUT[0] + '"', LEFT_OUT[0] + '", "%s"' % pattern)
                self.assertEqual(rule_problems(text, self.GIFS_MADE_UP), [])


class TheAppFileTest(unittest.TestCase):

    def test_the_app_file_holds_the_pictures_and_the_gifs(self):
        path = os.environ.get("BREAKER_APK")
        if not path:
            self.skipTest("no app file is named in BREAKER_APK; it runs on the built app file, outside this test run")
        with zipfile.ZipFile(path) as app:
            names = app.namelist()
        self.assertEqual(problems_of(names, source_pictures(ROOT), source_pictures(ROOT, ".gif")), [])


if __name__ == "__main__":
    unittest.main()
