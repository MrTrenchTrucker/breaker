"""Contract test for the `shared/modules/info-pages` module.

The structural contract this module has with the rest of the repository (registry entry, card, Gradle wiring,
declared dependencies) is inherited from `contract_support`. The module's own contract is below: one source for each
page, the golden files read by both test sets, every named picture present, and readers that use no other platform.
"""
import os
import re
import unittest

import contract_support

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
MODULE_DIR = "shared/modules/info-pages/"
INFO = MODULE_DIR + "src/main/resources/info-pages/"
KOTLIN = MODULE_DIR + "src/main/kotlin/dev/breaker/shared/infopages/"
CARD = MODULE_DIR + "AGENTS.md"
IMPORT_RE = re.compile(r"^\s*import\s+(\S+)", re.M)


def read(path):
    with open(os.path.join(ROOT, path), encoding="utf-8", newline="") as handle:
        return handle.read()


class InfoPagesContractTest(contract_support.ModuleContractTest):
    MODULE = "shared_info_pages"

    def test_the_module_ships_the_two_sources_the_pictures_and_the_website_reader(self):
        self.assertEqual(sorted(os.listdir(os.path.join(ROOT, INFO))),
                         ["about.txt", "how-it-works.txt", "info-pages.js", "pictures"])

    def test_both_sources_have_plain_line_ends_no_byte_order_mark_and_an_end(self):
        for name in ("about.txt", "how-it-works.txt"):
            text = read(INFO + name)
            self.assertNotIn("\r", text, name)
            self.assertFalse(text.startswith("\ufeff"), name)
            self.assertTrue(text.endswith("\n") and not text.endswith("\n\n"), name)

    def test_every_picture_a_source_names_is_there_as_png(self):
        named = [name for source in ("about.txt", "how-it-works.txt")
                 for name in re.findall(r"^picture: (\S+)$", read(INFO + source), re.M)]
        self.assertEqual(len(named), 10)
        for name in named:
            self.assertTrue(os.path.isfile(os.path.join(ROOT, INFO, "pictures", name + ".png")), name + ".png")

    def test_both_readers_are_held_to_the_same_golden_files(self):
        golden = "tests/fixtures/info-pages"
        self.assertEqual(sorted(os.listdir(os.path.join(ROOT, golden))),
                         ["good.app.txt", "good.txt", "good.web.txt", "refused.txt"])
        kotlin = read(MODULE_DIR + "src/test/kotlin/dev/breaker/shared/infopages/InfoPagesGoldenTest.kt")
        node = read("tests/unit/shared/info-pages/info-pages.test.mjs")
        for name in ("good.txt", "refused.txt"):
            self.assertIn('"%s"' % name, kotlin + read(MODULE_DIR + "src/test/kotlin/dev/breaker/shared/infopages/GoldenFiles.kt"))
            self.assertIn("'%s'" % name, node)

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
