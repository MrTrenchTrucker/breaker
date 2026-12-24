"""NOTICE names every library that a build file puts into the app or a server image.

The reading is text only: settings.gradle.kts, the version catalogue and the build
files of the root project, of the app, of the server modules and of every module
these depend on. A library counts when a shipping configuration names it, through
the catalogue or as a written coordinate. Its group:artifact stands in a numbered
NOTICE entry, and that entry has a licence line. The reading is of the build files,
not of the resolved runtime classpath. It does not compare versions or judge whether
a licence is the right one, and it does not see code copied into the repository.

The licence and notice texts in licenses/ and NOTICE name each other: every file
NOTICE names is there, and every file there is named.

Not seen here, because no text of the repository lists it: a library that comes
along through another one, and what an image takes from outside Gradle (base
image, system packages, Python wheels). Those NOTICE lines need a person.
"""
import os
import re
import tomllib
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))

APP = ":android:app"
SERVER_PREFIX = ":server:"
SHIPPING = r"(?:implementation|api|runtimeOnly|releaseImplementation|releaseApi|releaseRuntimeOnly)"
# The three ways a build file opens a dependency: cfg(x), "cfg"(x) and add("cfg", x).
OPENING = re.compile(
    r'(?<![\w.])%(c)s\s*\(|"%(c)s"\s*\(|(?<!\w)add\s*\(\s*"%(c)s"\s*,' % {"c": SHIPPING}
)
# A string, or a comment. Strings are matched first so that "https://..." stays whole.
STRING_OR_COMMENT = re.compile(r'("(?:\\.|[^"\\\n])*")|//[^\n]*|/\*.*?\*/', re.S)
COORDINATE = re.compile(r'"([A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+)(?=[:"])')
LICENCE_LINE = re.compile(r"^\s*(?:-\s+)?Licen[cs]e:\s*(\S.*)$", re.M)


# A file of the root licenses/ folder; "tools/x/licenses/y.txt" is another folder.
LICENCE_FILE = re.compile(r"(?<![\w/-])licenses/([\w.-]+\.(?:txt|md))")


def read(path):
    with open(path, encoding="utf-8") as fh:
        return fh.read()


def without_comments(text):
    return STRING_OR_COMMENT.sub(lambda m: m.group(1) or " ", text)


def catalogue(toml_text):
    """Accessor (libs.a.b) to group:artifact, for the [libraries] table."""
    found = {}
    for alias, spec in tomllib.loads(toml_text).get("libraries", {}).items():
        if isinstance(spec, str):
            module = ":".join(spec.split(":")[:2])
        else:
            module = spec.get("module") or "%s:%s" % (spec.get("group"), spec.get("name"))
        found["libs." + re.sub(r"[-_]", ".", alias)] = module
    return found


def argument(text, start):
    """The text from [start] up to the parenthesis that closes the open call."""
    depth = 1
    for i in range(start, len(text)):
        depth += {"(": 1, ")": -1}.get(text[i], 0)
        if depth == 0:
            return text[start:i].strip()
    return text[start:].strip()


def dependencies(build_text, libraries):
    """(coordinates, project paths, lines this reading does not understand)."""
    text = without_comments(build_text)
    coordinates, projects, unread = set(), set(), []
    for opening in OPENING.finditer(text):
        written = argument(text, opening.end())
        arg = re.sub(r"^(?:enforcedPlatform|platform)\s*\((.*)\)$", r"\1", written, flags=re.S).strip()
        project = re.fullmatch(r'project\(\s*"([^"]+)"\s*\)', arg)
        if project:
            projects.add(project.group(1))
            continue
        if arg in libraries:
            coordinates.add(libraries[arg])
            continue
        if re.fullmatch(r"[A-Za-z_]\w*", arg):
            value = re.search(r"\bval\s+%s\s*=\s*([^\n]*)" % arg, text)
            arg = value.group(1).strip() if value else arg
        literal = COORDINATE.match(arg)
        if literal:
            coordinates.add(literal.group(1))
        else:
            unread.append(written)
    return coordinates, projects, unread


def shipping_libraries(root):
    """(group:artifact set, problems) over the root build file and all shipping modules."""
    libraries = catalogue(read(os.path.join(root, "gradle", "libs.versions.toml")))
    settings = without_comments(read(os.path.join(root, "settings.gradle.kts")))
    included = set(re.findall(r'include\(\s*"([^"]+)"\s*\)', settings))
    starts = [p for p in included if p == APP or p.startswith(SERVER_PREFIX)]
    problems = [] if APP in included else ["settings.gradle.kts does not include %s" % APP]
    found, seen, waiting = set(), set(), [":"] + sorted(starts)
    while waiting:
        module = waiting.pop()
        if module in seen:
            continue
        seen.add(module)
        path = os.path.join(root, *module.strip(":").split(":"), "build.gradle.kts")
        if not os.path.isfile(path):
            problems.append("%s has no build file" % module)
            continue
        coordinates, projects, unread = dependencies(read(path), libraries)
        found |= coordinates
        waiting += sorted(projects)
        problems += ["%s: dependency not understood: %s" % (module, line) for line in unread]
    return found, problems


def entries(notice):
    """The numbered entries: the numbered line and the indented or blank lines under it."""
    blocks, current = [], None
    for line in notice.split("\n"):
        if re.match(r"\d+\. ", line):
            current = [line]
            blocks.append(current)
        elif current is not None and (not line or line[0] == " "):
            current.append(line)
        else:
            current = None
    return ["\n".join(block) for block in blocks]


def notice_problems(notice, coordinates):
    problems = []
    blocks = entries(notice)
    for name in sorted(coordinates):
        # A whole name: "a:b" is not found inside "a:b-jvm" or "x.a:b".
        whole = re.compile(r"(?<![\w.:-])%s(?![\w-]|\.\w)" % re.escape(name))
        named = [block for block in blocks if whole.search(block)]
        if not named:
            problems.append("%s: no NOTICE entry names it" % name)
        elif not any(LICENCE_LINE.search(block) for block in named):
            problems.append("%s: its NOTICE entry has no licence line" % name)
    for block in blocks:
        if "UNPROVEN" in block:
            problems.append("entry %r says UNPROVEN" % block.split("\n")[0])
    return problems


def folder_problems(notice, files):
    """NOTICE and the licence folder name the same files."""
    named = set(LICENCE_FILE.findall(notice))
    problems = ["licenses/%s: named in NOTICE, not in the folder" % n for n in sorted(named - files)]
    return problems + ["licenses/%s: in the folder, not named in NOTICE" % n for n in sorted(files - named)]


class NoticeNamesTheShippingLibrariesTest(unittest.TestCase):

    def test_every_dependency_line_is_understood(self):
        found, problems = shipping_libraries(ROOT)
        self.assertEqual(problems, [])
        self.assertTrue(found, "no shipping library found, so the other test proves nothing")

    def test_notice_names_each_shipping_library_with_a_licence(self):
        found, _ = shipping_libraries(ROOT)
        self.assertEqual(notice_problems(read(os.path.join(ROOT, "NOTICE")), found), [])

    def test_notice_and_the_licence_folder_name_the_same_files(self):
        folder = os.path.join(ROOT, "licenses")
        files = set(os.listdir(folder)) if os.path.isdir(folder) else set()
        self.assertTrue(files, "no licence text in licenses/")
        self.assertEqual(folder_problems(read(os.path.join(ROOT, "NOTICE")), files), [])


class TheReadingFiresTest(unittest.TestCase):
    """Samples with made-up names: each form is read, and each fault is reported."""

    LIBRARIES = catalogue('[libraries]\ntoy-core = { module = "org.example:toy-core" }\n'
                          'toy-pair = { group = "org.example", name = "pair" }\ntoy-text = "org.example:text:1.0"\n')

    def test_shipping_forms_are_read(self):
        build = """
            val plain = "org.example:held:" + libs.versions.toy.get() + "@aar"
            dependencies {
                implementation(libs.toy.core)
                api(platform(libs.toy.pair))
                "releaseImplementation"(libs.toy.text)
                runtimeOnly(plain)
                add("implementation", "org.example:added:2.0") { because("x // y") }
                implementation(project(":a:b"))
            }
        """
        coordinates, projects, unread = dependencies(build, self.LIBRARIES)
        self.assertEqual(coordinates, {"org.example:" + n for n in ("toy-core", "pair", "text", "held", "added")})
        self.assertEqual((projects, unread), ({":a:b"}, []))

    def test_other_configurations_and_comments_are_left_out(self):
        build = """
            // implementation("org.example:line:1")
            /* api("org.example:block:1") */
            testImplementation(libs.toy.core)
            compileOnly("org.example:only:1")
            androidTestImplementation(libs.toy.pair)
            add(holder.name, plain)
        """
        self.assertEqual(dependencies(build, self.LIBRARIES), (set(), set(), []))

    def test_an_unknown_form_is_reported(self):
        _, _, unread = dependencies("implementation(libs.bundles.toys)", self.LIBRARIES)
        self.assertEqual(unread, ["libs.bundles.toys"])

    def test_notice_faults_are_reported(self):
        good = "12. Toy\n   - Ships as: org.example:toy, org.example:toy-jvm.\n   - License: MIT\n"
        self.assertEqual(notice_problems(good, {"org.example:toy"}), [])
        faults = {
            "no entry": good.replace("org.example:toy,", ""),
            "no licence line": good.replace("License: MIT", "MIT"),
            "UNPROVEN": good.replace("MIT", "UNPROVEN"),
            "outside an entry": "Toy org.example:toy\n   - License: MIT\n",
        }
        for label, notice in faults.items():
            with self.subTest(label):
                self.assertTrue(notice_problems(notice, {"org.example:toy"}))

    def test_folder_faults_are_reported(self):
        notice = "Text: licenses/toy.LICENSE.txt, and tools/toy/licenses/other.txt\n"
        self.assertEqual(folder_problems(notice, {"toy.LICENSE.txt"}), [])
        self.assertEqual(len(folder_problems(notice, set())), 1)
        self.assertEqual(len(folder_problems(notice, {"toy.LICENSE.txt", "extra.txt"})), 1)


if __name__ == "__main__":
    unittest.main()
