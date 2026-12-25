"""The app carries NOTICE, LICENSE and every text of licenses/ and of the speech engine, as plain assets.

The copies stand under android/app/src/main/assets/notices/, in the same places to
each other as in the repository, so that the names NOTICE gives point to the right
file inside the app too. A change of a text without its copy is red here.

The assets folder of the app holds these copies and nothing else, and no source set
of the app holds update_keys.txt: a release from a public build carries no key, and
the server that hands the app out adds its own.

What the built app file holds is not seen here; that needs the built file.
"""
import os
import tempfile
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))

ASSETS = "android/app/src/main/assets"
FOLDER = "notices"
# Where the texts stand: those of Breaker's own parts, and those of what the speech engine in the app is built from.
TEXT_FOLDERS = ("licenses", "tools/sherpa-asr/licenses")
# The libraries the website serves; its list of licenses is the app's list too. libsodium is in the same folder and is
# served by nobody.
WEB_LIBRARIES = "shared/modules/web-libs"
NOT_SERVED = ("libsodium",)
# NOTICE, LICENSE, the texts of both folders and those of the libraries. Fewer pairs means the reading found too little.
LEAST_PAIRS = 24


def files_below(folder):
    """Every file and link below [folder], by path from it with forward slashes."""
    found = set()
    for here, folders, names in os.walk(folder):
        links = [n for n in folders if os.path.islink(os.path.join(here, n))]
        for name in names + links:
            found.add(os.path.relpath(os.path.join(here, name), folder).replace(os.sep, "/"))
    return found


def library_texts(root):
    folder = os.path.join(root, WEB_LIBRARIES)
    names = sorted(os.listdir(folder)) if os.path.isdir(folder) else []
    return ["%s/%s/LICENSE" % (WEB_LIBRARIES, name) for name in names
            if name not in NOT_SERVED and os.path.isdir(os.path.join(folder, name))]


def texts(root):
    """The texts the app has to carry, by their path from the repository root."""
    return ["NOTICE", "LICENSE"] + sorted(folder + "/" + name for folder in TEXT_FOLDERS
                                          for name in files_below(os.path.join(root, folder))) + library_texts(root)


def name_problems(root):
    assets = os.path.join(root, ASSETS)
    wanted = {FOLDER + "/" + name for name in texts(root)}
    held = files_below(assets)
    problems = []
    problems += ["%s/ holds no text" % folder for folder in TEXT_FOLDERS
                 if not files_below(os.path.join(root, folder))]
    problems += ["%s is not in the repository" % name for name in texts(root)
                 if not os.path.isfile(os.path.join(root, name))]
    problems += ["%s/%s is missing: the app does not carry this text" % (ASSETS, name)
                 for name in sorted(wanted - held)]
    problems += ["%s/%s is not the copy of any text" % (ASSETS, name) for name in sorted(held - wanted)]
    # A link would compare equal here and need not be a file inside the app.
    problems += ["%s/%s is a link, not a copy" % (ASSETS, name) for name in sorted(held)
                 if os.path.islink(os.path.join(assets, name))]
    return problems


def byte_problems(root):
    """(problems, how many pairs were compared)."""
    problems, compared = [], 0
    for name in texts(root):
        original = os.path.join(root, name)
        copy = os.path.join(root, ASSETS, FOLDER, name)
        if not (os.path.isfile(original) and os.path.isfile(copy)):
            continue
        with open(original, "rb") as one, open(copy, "rb") as two:
            if one.read() != two.read():
                problems.append("%s/%s/%s differs from %s" % (ASSETS, FOLDER, name, name))
        compared += 1
    return problems, compared


def update_key_problems(root):
    sources = os.path.join(root, "android", "app", "src")
    sets = sorted(os.listdir(sources)) if os.path.isdir(sources) else []
    return ["android/app/src/%s/assets/%s must not be in the repository" % (one, name)
            for one in sets
            for name in sorted(files_below(os.path.join(sources, one, "assets")))
            if name.rsplit("/", 1)[-1] == "update_keys.txt"]


class AppCarriesTheNoticesTest(unittest.TestCase):

    def test_every_text_has_its_copy_and_the_assets_hold_nothing_else(self):
        self.assertEqual(name_problems(ROOT), [])

    def test_every_copy_is_equal_byte_for_byte(self):
        problems, compared = byte_problems(ROOT)
        self.assertEqual(problems, [])
        self.assertGreaterEqual(compared, LEAST_PAIRS, "too few pairs compared")

    def test_the_app_holds_no_update_key_file(self):
        self.assertEqual(update_key_problems(ROOT), [])


class TheReadingFiresTest(unittest.TestCase):
    """Made-up folders: each fault is reported by the name of its file."""

    ORIGINALS = {"NOTICE": b"n\n", "LICENSE": b"l\n", "licenses/toy.txt": b"t\n",
                 "tools/sherpa-asr/licenses/engine.txt": b"e\n",
                 "shared/modules/web-libs/toy/LICENSE": b"w\n"}

    def make(self, copies, more=()):
        holder = tempfile.TemporaryDirectory()
        self.addCleanup(holder.cleanup)
        root = holder.name
        files = dict(self.ORIGINALS)
        files.update({ASSETS + "/" + FOLDER + "/" + name: data for name, data in copies.items()})
        files.update(dict(more))
        for name, data in files.items():
            path = os.path.join(root, name)
            os.makedirs(os.path.dirname(path), exist_ok=True)
            with open(path, "wb") as fh:
                fh.write(data)
        return root

    def test_equal_copies_are_clean(self):
        root = self.make(self.ORIGINALS)
        self.assertEqual((name_problems(root), byte_problems(root)), ([], ([], 5)))
        self.assertEqual(update_key_problems(root), [])

    def test_no_assets_folder_is_a_failure(self):
        root = self.make({})
        self.assertEqual(len(name_problems(root)), 5)
        self.assertEqual(byte_problems(root), ([], 0))

    def test_each_fault_names_its_file(self):
        def without(gone):
            return {name: data for name, data in self.ORIGINALS.items() if name != gone}

        changed = dict(self.ORIGINALS, LICENSE=b"L\n")
        stranger = [(ASSETS + "/deeper/extra.bin", b"x")]
        key = [("android/app/src/release/assets/update_keys.txt", b"k")]
        cases = (
            ("licenses/toy.txt", name_problems(self.make(without("licenses/toy.txt")))),
            ("licenses/engine.txt", name_problems(self.make(without("tools/sherpa-asr/licenses/engine.txt")))),
            ("web-libs/toy/LICENSE", name_problems(self.make(without("shared/modules/web-libs/toy/LICENSE")))),
            ("notices/LICENSE differs", byte_problems(self.make(changed))[0]),
            ("deeper/extra.bin", name_problems(self.make(self.ORIGINALS, stranger))),
            ("release/assets/update_keys.txt", update_key_problems(self.make(self.ORIGINALS, key))),
        )
        for name, problems in cases:
            with self.subTest(name):
                self.assertEqual(len(problems), 1, problems)
                self.assertIn(name, problems[0])


if __name__ == "__main__":
    unittest.main()
