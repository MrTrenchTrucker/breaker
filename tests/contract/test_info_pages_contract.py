"""Contract test for the `shared/modules/info-pages` module.

The structural contract this module has with the rest of the repository (registry entry, card, Gradle wiring,
declared dependencies) is inherited from `contract_support`. The module's own contract is below: one source for each
page, the project owner's words of About, the golden files read by both test sets, every named picture present and
small enough, a file for every license, readers that use no other platform, and a public list that is the code's.
"""
import json
import os
import re
import struct
import unittest

import contract_support

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
MODULE_DIR = "shared/modules/info-pages/"
INFO = MODULE_DIR + "src/main/resources/info-pages/"
KOTLIN = MODULE_DIR + "src/main/kotlin/dev/breaker/shared/infopages/"
CARD = MODULE_DIR + "AGENTS.md"
GOLDEN = "tests/fixtures/info-pages/"
REGISTRY = "shared/modules/model-registry/src/main/kotlin/dev/breaker/shared/models/ModelRegistry.kt"
APP_NOTICES = "android/app/src/main/assets/notices/"
IMPORT_RE = re.compile(r"^\s*import\s+(\S+)", re.M)

# The project owner's own sentences. A change of one of them is the owner's word, never a tidy-up.
WHAT = ("Breaker is a self-hosted voice-to-text transcription service built by MrTrenchTrucker, a professional driver "
        "with 19 years on the road, to take the pain out of typing for traveling professionals and everyone else.")
PRIVACY = "Your History on the server is sealed with your own key. The server cannot read it."

LICENSE_FILES = [
    "LICENSE", "NOTICE", "licenses/bouncycastle.LICENSE.md", "licenses/commons-codec.NOTICE.txt",
    "licenses/commons-compress.NOTICE.txt", "licenses/commons-io.NOTICE.txt", "licenses/commons-lang.NOTICE.txt",
    "licenses/parakeet-tdt-0.6b-v3.NOTICE.txt", "licenses/slf4j-api.LICENSE.txt", "licenses/sqlite-jdbc.LICENSE.txt",
    "licenses/sqlite-jdbc.LICENSE.zentus.txt",
]
# What the speech engine in the app is built from. Its texts stand beside the recipe that builds it.
ENGINE = "tools/sherpa-asr/licenses/"
ENGINE_FILES = [ENGINE + name for name in (
    "kaldi-decoder.LICENSE.txt", "kaldi-native-fbank.LICENSE.txt", "kaldifst.LICENSE.txt", "kissfft.LICENSE.txt",
    "nlohmann-json.LICENSE.txt", "onnxruntime.LICENSE.txt", "onnxruntime.ThirdPartyNotices.txt", "openfst.LICENSE.txt",
    "sherpa-onnx.LICENSE.txt", "simple-sentencepiece.LICENSE.txt",
)]

# The libraries the website serves. libsodium, in the same folder, is not served and has no row.
LIBRARIES = "shared/modules/web-libs/"
LIBRARY_FILES = [LIBRARIES + name + "/LICENSE" for name in ("noble-ciphers", "noble-curves", "noble-hashes")]

# The whole of How it works is loaded by a phone and by a browser, so its GIFs have a budget, in bytes.
ONE_GIF = 2000000
ALL_GIFS = 8000000

# Where the app takes the Parakeet archive from, as both copies of NOTICE say it.
PACKAGING = ("     (sherpa-onnx packaging: the k2-fsa/sherpa-onnx GitHub release; the app downloads it from your Breaker server,\n"
             "     or from that release, found by its file name, when no server is set).\n")

# A top-level declaration starts its line, alone or behind an annotation; one that is not public says so before its name.
KOTLIN_NAME = re.compile(r"^(?:@[\w.:]+(?:\([^)\n]*\))? )*(?:(?!internal|private)[a-z]+ )*"
                         r"(?:class|object|interface|typealias|val|var|fun) (?:<[^>]*> )?(?:[\w.<>?]+\.)?(\w+)", re.M)
SCRIPT_NAME = re.compile(r"^export (?:const|let|class|(?:async )?function) (\w+)", re.M)


def read_bytes(path):
    with open(os.path.join(ROOT, path), "rb") as handle:
        return handle.read()


def read(path):
    with open(os.path.join(ROOT, path), encoding="utf-8", newline="") as handle:
        return handle.read()


def listing(path):
    return sorted(os.listdir(os.path.join(ROOT, path)))


def about():
    """The sections of about.txt in file order: the id, the title and the paragraphs of each."""
    found = []
    for block in re.split(r"^## ", read(INFO + "about.txt"), flags=re.M)[1:]:
        head, _, body = block.partition("\n\n")
        title = re.search(r"^title:(.*)$", head, re.M).group(1).strip()
        found.append((head.split("\n")[0], title, body.strip().split("\n\n")))
    return found


def about_section(name):
    return next((title, paragraphs) for found, title, paragraphs in about() if found == name)


def gif_problems(pictures):
    """What is wrong with the GIFs, given the bytes of every picture by file name."""
    gifs = {name: data for name, data in sorted(pictures.items()) if name.endswith(".gif")}
    problems = ["%s is over %d bytes" % (name, ONE_GIF) for name, data in gifs.items() if len(data) > ONE_GIF]
    if sum(len(data) for data in gifs.values()) > ALL_GIFS:
        problems.append("all GIFs together are over %d bytes" % ALL_GIFS)
    for name, data in gifs.items():
        still = pictures.get(name[:-len(".gif")] + ".png")
        if still is None:
            problems.append("%s has no PNG" % name)
        elif struct.unpack("<HH", data[6:10]) != struct.unpack(">II", still[16:24]):
            problems.append("%s has another size than its PNG" % name)
    return problems


def gif_frames(data):
    """How many pictures a GIF holds. It walks the blocks, because the byte that starts a picture also stands in others."""
    def colours(flags):
        return 3 * 2 ** ((flags & 7) + 1) if flags & 0x80 else 0

    frames, at = 0, 13 + colours(data[10])
    while data[at] != 0x3B:
        if data[at] == 0x2C:
            frames += 1
            at += 11 + colours(data[at + 9])
        elif data[at] == 0x21:
            at += 2
        else:
            raise ValueError("no GIF block starts at byte %d" % at)
        while data[at]:
            at += 1 + data[at]
        at += 1
    return frames


class InfoPagesContractTest(contract_support.ModuleContractTest):
    MODULE = "shared_info_pages"

    def test_the_module_ships_the_two_sources_the_pictures_and_the_website_reader(self):
        self.assertEqual(sorted(os.listdir(os.path.join(ROOT, INFO))),
                         ["about-layout.js", "about.txt", "how-it-works.txt", "info-pages.js", "pictures"])

    def test_both_sources_have_plain_line_ends_no_byte_order_mark_and_an_end(self):
        for name in ("about.txt", "how-it-works.txt"):
            text = read(INFO + name)
            self.assertNotIn("\r", text, name)
            self.assertFalse(text.startswith("\ufeff"), name)
            self.assertTrue(text.endswith("\n") and not text.endswith("\n\n"), name)

    def test_about_is_the_block_of_the_card(self):
        card = contract_support._card_section(read(CARD), "## Public Interface")
        block = re.search(r"^- `about\.txt`.*?\n  ```\n(.*?\n)  ```$", card, re.M | re.S).group(1)
        self.assertEqual(read(INFO + "about.txt"), re.sub(r"^  ", "", block, flags=re.M))

    def test_about_has_the_four_sections_in_order(self):
        self.assertEqual([name for name, _title, _paragraphs in about()], ["what", "privacy", "credits", "convoy"])

    def test_about_first_sentence_is_the_owners(self):
        self.assertEqual(about_section("what"), ("", [WHAT]))

    def test_about_privacy_is_the_owners(self):
        self.assertEqual(about_section("privacy"), ("Privacy", [PRIVACY]))

    def test_about_link_word_once(self):
        self.assertEqual("\n".join(about_section("what")[1]).count("MrTrenchTrucker"), 1)

    def test_about_has_no_license_words(self):
        self.assertEqual(re.findall(r"apache license|cc by|notice|license", read(INFO + "about.txt"), re.I), [])

    def test_every_registry_notice_is_a_license_file(self):
        registry = read(REGISTRY)
        notices = re.findall(r'^\s*notice = "(.*)",$', registry, re.M)
        self.assertGreater(len(notices), 0, "the registry holds no notice")
        self.assertEqual(len(notices), registry.count('notice = "'), "a notice is written in a way this test cannot read")
        files = [read_bytes("licenses/" + name) for name in listing("licenses")]
        for notice in notices:
            self.assertNotRegex(notice, r"[\\$]", "a notice with an escape is not its own text")
            self.assertIn((notice + "\n").encode(), files, "no file below licenses/ holds this notice: " + notice)

    def test_license_list_matches_the_files(self):
        listed = [one["file"] for one in json.loads(read(GOLDEN + "about-layout.json"))["licenses"]]
        self.assertEqual(sorted(listed), LICENSE_FILES + LIBRARY_FILES + ENGINE_FILES)
        self.assertEqual(listed[-1], ENGINE + "onnxruntime.ThirdPartyNotices.txt", "a row stands below the longest text")
        for folder in ("", APP_NOTICES):
            self.assertEqual(["licenses/" + name for name in listing(folder + "licenses")], LICENSE_FILES[2:], folder)
            self.assertEqual([ENGINE + name for name in listing(folder + ENGINE)], ENGINE_FILES, folder)
        self.assertEqual(listing(APP_NOTICES + LIBRARIES), ["noble-ciphers", "noble-curves", "noble-hashes"])
        for name in LICENSE_FILES + LIBRARY_FILES + ENGINE_FILES:
            self.assertEqual(read_bytes(name), read_bytes(APP_NOTICES + name), name + " differs from the app's copy")

    def test_both_notices_say_where_the_parakeet_archive_comes_from(self):
        for path in ("NOTICE", APP_NOTICES + "NOTICE"):
            item = re.search(r"^11\. Parakeet .*?(?=^12\. )", read(path), re.M | re.S).group(0)
            self.assertIn(PACKAGING, item, path)
            self.assertEqual(item.count("sherpa-onnx packaging"), 1, path + " names the packaging twice")

    def test_gif_budget(self):
        pictures = {name: read_bytes(INFO + "pictures/" + name) for name in listing(INFO + "pictures")}
        self.assertEqual(sum(name.endswith(".gif") for name in pictures), 10)
        self.assertEqual(gif_problems(pictures), [])
        self.assertEqual([name for name, data in pictures.items() if name.endswith(".gif") and gif_frames(data) < 2], [],
                         "a GIF with one frame stands still")

    def test_the_frame_count_tells_a_still_gif_from_a_moving_one(self):
        head = b"GIF89a" + struct.pack("<HH", 2, 1) + b"\x80\0\0" + bytes(6)
        # The data of the picture holds the byte that starts a picture, twice.
        frame = b"\x21\xf9\x04\0\x0a\0\0\0" + b"\x2c" + struct.pack("<HHHH", 0, 0, 2, 1) + b"\0\x02\x02\x2c\x2c\0"
        own_colours = b"\x2c" + struct.pack("<HHHH", 0, 0, 2, 1) + b"\x80" + bytes(6) + b"\x02\x01\x2c\0"
        self.assertEqual(gif_frames(head + frame + b"\x3b"), 1)
        self.assertEqual(gif_frames(head + frame + own_colours + b"\x3b"), 2)

    def test_the_gif_budget_fires_on_made_up_pictures(self):
        gif = b"GIF89a" + struct.pack("<HH", 432, 828)
        png = bytes(16) + struct.pack(">II", 432, 828)
        full = gif.ljust(ONE_GIF, b"\0")
        self.assertEqual(gif_problems({"a.gif": full, "a.png": png}), [])
        self.assertEqual(gif_problems({"a.gif": full + b"\0", "a.png": png}), ["a.gif is over 2000000 bytes"])
        five = {"%s.%s" % (name, kind): data for name in "abcde" for kind, data in (("gif", full), ("png", png))}
        self.assertEqual(gif_problems(five), ["all GIFs together are over 8000000 bytes"])
        self.assertEqual(gif_problems({"a.gif": gif, "b.png": png}), ["a.gif has no PNG"])
        turned = bytes(16) + struct.pack(">II", 828, 432)
        self.assertEqual(gif_problems({"a.gif": gif, "a.png": turned}), ["a.gif has another size than its PNG"])

    def test_every_picture_a_source_names_is_there_as_png(self):
        named = [name for source in ("about.txt", "how-it-works.txt")
                 for name in re.findall(r"^picture: (\S+)$", read(INFO + source), re.M)]
        self.assertEqual(len(named), 10)
        for name in named:
            self.assertTrue(os.path.isfile(os.path.join(ROOT, INFO, "pictures", name + ".png")), name + ".png")

    def test_both_readers_are_held_to_the_same_golden_files(self):
        golden = "tests/fixtures/info-pages"
        self.assertEqual(sorted(os.listdir(os.path.join(ROOT, golden))),
                         ["about-layout.json", "good.app.txt", "good.txt", "good.web.txt", "refused.txt"])
        kotlin = read(MODULE_DIR + "src/test/kotlin/dev/breaker/shared/infopages/InfoPagesGoldenTest.kt")
        node = read("tests/unit/shared/info-pages/info-pages.test.mjs")
        for name in ("good.txt", "refused.txt"):
            self.assertIn('"%s"' % name, kotlin + read(MODULE_DIR + "src/test/kotlin/dev/breaker/shared/infopages/GoldenFiles.kt"))
            self.assertIn("'%s'" % name, node)

    def test_kotlin_and_js_layouts_are_held_to_one_golden(self):
        kotlin = read(MODULE_DIR + "src/test/kotlin/dev/breaker/shared/infopages/AboutLayoutTest.kt")
        node = read("tests/unit/shared/info-pages/about-layout.test.mjs")
        self.assertIn('GoldenFiles.read("about-layout.json")', kotlin)
        self.assertRegex(node, r"['/]about-layout\.json'")

    def test_modules_toml_public_matches_the_code(self):
        public = [one.strip() for one in self.entry["public"].split(",")]
        kotlin = sorted(name for file in listing(KOTLIN) for name in KOTLIN_NAME.findall(read(KOTLIN + file)))
        scripts = []
        for file in (one for one in listing(INFO) if one.endswith(".js")):
            names = SCRIPT_NAME.findall(read(INFO + file))
            self.assertEqual(len(names), len(re.findall(r"^export\b", read(INFO + file), re.M)), file + " exports in another way")
            scripts += ["%s %s" % (file, name) for name in names]
        self.assertEqual(sorted(one for one in public if re.fullmatch(r"\w+", one)), kotlin)
        self.assertEqual(sorted(one for one in public if ".js" in one), sorted(scripts))
        card = contract_support._card_section(read(CARD), "## Public Interface")
        on_card = re.findall(r"^- `(?:data class|enum class|class|object) (\w+)", card, re.M)
        self.assertEqual(sorted(on_card), kotlin)
        self.assertEqual(sorted(re.findall(r"`export (?:const|function) (\w+)", card)),
                         sorted(one.split(" ")[1] for one in scripts))

    def test_the_kotlin_reader_imports_nothing_and_the_website_reader_imports_nothing(self):
        for name in sorted(os.listdir(os.path.join(ROOT, KOTLIN))):
            self.assertEqual(IMPORT_RE.findall(read(KOTLIN + name)), [], name)
        self.assertEqual(IMPORT_RE.findall(read(INFO + "info-pages.js")), [])

    def test_the_card_and_the_reader_name_the_same_reasons(self):
        found = re.search(r"enum class InfoPagesError \{([^}]*)\}", read(KOTLIN + "InfoPages.kt"))
        reasons = [one.strip() for one in found.group(1).split(",")]
        on_card = re.search(r"enum class InfoPagesError \{([^}]*)\}", read(CARD))
        self.assertEqual([one.strip() for one in on_card.group(1).split(",")], reasons)
        website = set(re.findall(r"refuse\('([A-Z_]+)'", read(INFO + "info-pages.js")))
        self.assertEqual(website, set(reasons) - {"MISSING_SOURCE", "MISSING_PICTURE"})


if __name__ == "__main__":
    unittest.main()
