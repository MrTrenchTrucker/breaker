import importlib.util
import os
import re
import struct
import unittest

# The page How it works beside what it rests on: the words of the app's first run, read from the app's source, and the
# picture files of the shared information pages. Every picture the tour names is there as a moving picture and as its
# first frame, in the size the page gives it, and no other file lies beside them.
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
WEB = "server/modules/web-fe/src/main/resources/web/"
SETUP_TEXTS = "android/ui/src/main/kotlin/dev/breaker/dictation/ui/screen/onboarding/SetupTexts.kt"
PERMISSIONS = ("MICROPHONE", "OVERLAY", "NOTIFICATIONS", "ACCESSIBILITY")
MANIFEST_SCRIPT = "server/modules/deploy/scripts/write-web-manifest.py"
IMAGE_IGNORE = "server/modules/deploy/images/web-fe/Dockerfile.dockerignore"
MOVING_CAP = 2 * 1024 * 1024


def read_text(relative):
    with open(os.path.join(ROOT, relative), "r", encoding="utf-8") as handle:
        return handle.read()


PAGE = read_text(WEB + "js/how-page.js")
INFO = "shared/modules/info-pages/src/main/resources/info-pages/"
TOUR = read_text(INFO + "how-it-works.txt")


def table():
    """Return {name: (width, height)}: the pictures the tour names, in the one size js/how-page.js gives them."""
    size = re.search(r"HOW_PICTURE = Object\.freeze\(\{ width: (\d+), height: (\d+) \}\)", PAGE)
    if size is None:
        raise AssertionError("js/how-page.js: no size of the pictures (HOW_PICTURE)")
    return {name: (int(size[1]), int(size[2])) for name in re.findall(r"^picture: (\S+)$", TOUR, re.M)}


def picture_files():
    """Return {file name: bytes} for the pictures of the shared module."""
    folder = os.path.join(ROOT, INFO, "pictures")
    found = {}
    for name in sorted(os.listdir(folder)):
        with open(os.path.join(folder, name), "rb") as handle:
            found[name] = handle.read()
    return found


def size_of(name, data):
    """Return (width, height) from the head of a picture, or None when the bytes are not what the name says."""
    if name.endswith(".gif") and data[:6] in (b"GIF87a", b"GIF89a") and len(data) >= 10:
        return struct.unpack("<HH", data[6:10])
    if name.endswith(".png") and data[:8] == b"\x89PNG\r\n\x1a\n" and len(data) >= 24:
        return struct.unpack(">II", data[16:24])
    return None


def problems_of(files, rows):
    problems = []
    for name, data in files.items():
        stem = os.path.splitext(name)[0]
        if stem not in rows or not name.endswith((".gif", ".png")):
            problems.append("%s: the page names no such picture" % name)
        elif size_of(name, data) is None:
            problems.append("%s: the bytes are not the kind of picture the name says" % name)
        elif size_of(name, data) != rows[stem]:
            problems.append("%s: the file is %d x %d, the page gives %d x %d" % ((name,) + size_of(name, data) + rows[stem]))
        elif name.endswith(".gif") and len(data) >= MOVING_CAP:
            problems.append("%s: a moving picture stays under 2 MB" % name)
    return problems


def kotlin_text(name):
    """Return the value of one constant of SetupTexts.kt, its pieces put together."""
    found = re.search(r'const val %s\s*=((?:\s*"(?:[^"\\]|\\.)*"\s*\+?)+)' % name, read_text(SETUP_TEXTS))
    if found is None:
        raise AssertionError("SetupTexts.kt: no constant " + name)
    return "".join(re.findall(r'"((?:[^"\\]|\\.)*)"', found.group(1))).replace('\\"', '"')


class HowPageTest(unittest.TestCase):

    def test_the_permissions_have_the_words_of_the_app(self):
        for name in PERMISSIONS + ("KEYBOARD_TILE",):
            why = kotlin_text("WHY_" + name).replace(" as the page before.", ".")
            block = "title: %s\n" % kotlin_text("HEADING_" + name)
            self.assertIn(block, TOUR, "how-it-works.txt: the heading of %s is not the one of the first run" % name)
            body = TOUR.split(block, 1)[1].split("\n\n", 2)[1].replace("\n", " ").strip()
            self.assertEqual(body, why, "how-it-works.txt: the words of %s are not those of the first run" % name)

    def test_every_picture_file_is_one_the_page_names_in_its_size(self):
        self.assertGreater(len(table()), 1, "js/how-page.js: the table of the sections is not found")
        self.assertEqual(problems_of(picture_files(), table()), [])

    def test_every_picture_the_tour_names_is_there_in_both_kinds(self):
        self.assertEqual(sorted(picture_files()), sorted(name + kind for name in table() for kind in (".gif", ".png")))

    def test_the_picture_check_sees_a_strange_name_a_wrong_size_a_wrong_kind_and_a_heavy_file(self):
        rows = {"hiw-a": (4, 8)}
        gif = b"GIF89a" + struct.pack("<HH", 4, 8)
        png = b"\x89PNG\r\n\x1a\n" + b"\0\0\0\rIHDR" + struct.pack(">II", 4, 8)
        self.assertEqual(problems_of({"hiw-a.gif": gif, "hiw-a.png": png}, rows), [])
        self.assertEqual(problems_of({}, rows), [])
        for files in ({"hiw-b.gif": gif}, {"hiw-a.webp": gif}, {"hiw-a.gif": png}, {"hiw-a.png": gif},
                      {"hiw-a.gif": b"GIF89a" + struct.pack("<HH", 4, 9)}, {"hiw-a.gif": gif + b"\0" * MOVING_CAP}):
            self.assertEqual(len(problems_of(files, rows)), 1, sorted(files))

    def test_git_keeps_the_bytes_of_both_kinds_of_picture(self):
        lines = read_text(".gitattributes").splitlines()
        for kind in ("gif", "png"):
            self.assertIn("*.%s binary" % kind, lines, ".gitattributes: a .%s file may be changed as text" % kind)

    def test_the_image_and_the_signed_list_take_every_picture_that_is_there(self):
        rules = [line for line in read_text(IMAGE_IGNORE).splitlines() if line and not line.startswith("#")]
        self.assertIn("!server/modules/web-fe/build/web/js/info-pages/**", rules)
        self.assertEqual([rule for rule in rules if not rule.startswith("!")], ["*"], "a rule keeps files out of the image")
        spec = importlib.util.spec_from_file_location("write_web_manifest", os.path.join(ROOT, MANIFEST_SCRIPT))
        script = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(script)
        listed = {path for path, _data in script.served_tree()}
        self.assertEqual({"js/info-pages/pictures/" + name for name in picture_files()} - listed, set())


if __name__ == "__main__":
    unittest.main()
