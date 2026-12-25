#!/usr/bin/env python3
"""Tests for the served information pages: the one list of the files of shared/modules/info-pages that the website
serves under js/info-pages/, the license files beside them, the three tools that use the list, and the build task that
copies the same files.

Run: python3 -m unittest discover -s tests/unit/tools -p test_served_info_pages.py
"""
import hashlib
import importlib.util
import json
import os
import sys
import unittest
from unittest.mock import MagicMock, patch

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
FOLDER = os.path.join(ROOT, "shared", "modules", "info-pages", "src", "main", "resources", "info-pages")
LICENSE_FOLDERS = ("licenses", "tools/sherpa-asr/licenses")
LIBRARIES = ("noble-ciphers", "noble-hashes", "noble-curves")
LAYOUT = os.path.join(ROOT, "tests", "fixtures", "info-pages", "about-layout.json")
BUILD = os.path.join(ROOT, "server", "modules", "web-fe", "build.gradle.kts")
NOTICES = "js/info-pages/notices/"

sys.path.insert(0, os.path.join(ROOT, "tests", "contract"))
from app_sync_wiring_pins import _scan_kotlin  # noqa: E402  (the Kotlin comment remover of the contract tests)


def load(name, *parts):
    spec = importlib.util.spec_from_file_location(name, os.path.join(ROOT, *parts))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


ASSEMBLE = load("assemble_under_test", "tools", "assemble_weblibs_test_tree.py")
SRI = load("sri_under_test", "tools", "check_web_sri.py")
MANIFEST = load("manifest_under_test", "server", "modules", "deploy", "scripts", "write-web-manifest.py")


def read(path):
    with open(path, "rb") as handle:
        return handle.read()


def folder_files():
    """{served path: bytes} of what is served, found without the list under test: the folder and the license files."""
    found = {NOTICES + name + ".txt": read(os.path.join(ROOT, name)) for name in ("LICENSE", "NOTICE")}
    for name in LIBRARIES:
        license_file = "shared/modules/web-libs/%s/LICENSE" % name
        found[NOTICES + license_file + ".txt"] = read(os.path.join(ROOT, license_file))
    for folder in LICENSE_FOLDERS:
        for name in os.listdir(os.path.join(ROOT, folder)):
            found["%s%s/%s" % (NOTICES, folder, name)] = read(os.path.join(ROOT, folder, name))
    for top in os.listdir(FOLDER):
        path = os.path.join(FOLDER, top)
        if os.path.isdir(path):
            for name in os.listdir(path):
                found["js/info-pages/%s/%s" % (top, name)] = read(os.path.join(path, name))
        else:
            found["js/info-pages/" + top] = read(path)
    return found


class ServedInfoPagesTest(unittest.TestCase):

    def test_every_license_of_the_about_layout_is_served_once_with_the_bytes_of_the_repository(self):
        with open(LAYOUT, encoding="utf-8") as handle:
            files = [entry["file"] for entry in json.load(handle)["licenses"]]
        self.assertEqual(len(files), 24)
        served = {path: read(source) for path, source in ASSEMBLE.served_info_pages() if path.startswith(NOTICES)}
        want = {}
        for name in files:
            readable = name if "." in name.rsplit("/", 1)[-1] else name + ".txt"
            want[NOTICES + readable] = read(os.path.join(ROOT, name))
        self.assertEqual(sorted(served), sorted(want))
        self.assertEqual(served, want)

    def test_no_license_text_is_served_outside_the_folder_of_the_notices(self):
        paths = [path for path, _source in ASSEMBLE.served_info_pages() if not path.startswith(NOTICES)]
        self.assertEqual([path for path in paths if "NOTICE" in path or "LICENSE" in path], [])

    def test_the_list_is_every_file_of_the_folder_in_order(self):
        listed = ASSEMBLE.served_info_pages()
        paths = [path for path, _source in listed]
        self.assertEqual(paths, sorted(folder_files()))
        for path, source in listed:
            self.assertTrue(os.path.isabs(source), path)
            self.assertEqual(read(source), folder_files()[path], path)
        for name in ("info-pages.js", "how-it-works.txt", "about.txt", "pictures/hiw-01-home.gif"):
            self.assertIn("js/info-pages/" + name, paths)

    def test_the_integrity_check_takes_the_reader_and_the_layout_and_no_other_of_these_files(self):
        served = dict(SRI.served_files())
        mine = {path: data for path, data in served.items() if path.startswith("/js/info-pages/")}
        self.assertEqual(sorted(mine), ["/js/info-pages/about-layout.js", "/js/info-pages/info-pages.js"])
        self.assertEqual(mine["/js/info-pages/info-pages.js"], folder_files()["js/info-pages/info-pages.js"])
        self.assertEqual(mine["/js/info-pages/about-layout.js"], folder_files()["js/info-pages/about-layout.js"])

    def test_the_signed_list_takes_every_one_of_these_files_with_its_bytes(self):
        listed = {path: data for path, data in MANIFEST.served_tree() if path.startswith("js/info-pages/")}
        want = folder_files()
        self.assertEqual(sorted(listed), sorted(want))
        for path, data in listed.items():
            self.assertEqual(hashlib.sha256(data).hexdigest(), hashlib.sha256(want[path]).hexdigest(), path)

    def test_the_test_tree_of_the_node_tests_holds_them(self):
        seen = {}

        def node(_argv, cwd, **_keywords):
            web = os.path.join(cwd, "main", "resources", "web")
            for dirpath, _dirnames, filenames in os.walk(os.path.join(web, "js", "info-pages")):
                for name in filenames:
                    full = os.path.join(dirpath, name)
                    seen[os.path.relpath(full, web).replace(os.sep, "/")] = read(full)
            return MagicMock(returncode=0)

        with patch.object(ASSEMBLE.subprocess, "run", side_effect=node):
            self.assertEqual(ASSEMBLE.assemble_and_run(), 0)
        self.assertEqual(sorted(seen), sorted(folder_files()))
        self.assertEqual(seen, folder_files())

    def test_the_build_copies_the_folder_into_the_served_tree_at_assemble(self):
        code = _scan_kotlin(read(BUILD).decode("utf-8"), keep_strings=True)
        flat = " ".join(code.split())
        self.assertIn('val infoPages = rootProject.layout.projectDirectory.dir('
                      '"shared/modules/info-pages/src/main/resources/info-pages")', flat)
        start = flat.index('val copyInfoPages = tasks.register<Copy>("copyInfoPages") {')
        body = flat[start:flat.index("tasks.named", start)]
        self.assertIn("from(infoPages)", body)
        self.assertIn('into(layout.buildDirectory.dir("web/js/info-pages"))', body)
        for name in ("LICENSE", "NOTICE"):
            self.assertIn('from(rootProject.layout.projectDirectory.file("%s")) { into("notices") '
                          'rename("%s", "%s.txt") }' % (name, name, name), body)
        for folder in LICENSE_FOLDERS:
            self.assertIn('from(rootProject.layout.projectDirectory.dir("%s")) { into("notices/%s") }' % (folder, folder), body)
        self.assertIn('for (lib in listOf("noble-ciphers", "noble-hashes", "noble-curves")) { '
                      'from(webLibs.file("$lib/LICENSE")) { '
                      'into("notices/shared/modules/web-libs/$lib") rename("LICENSE", "LICENSE.txt") } }', body)
        self.assertEqual(body.count("from("), 6)
        self.assertNotIn("exclude", body)
        self.assertIn('tasks.named("assemble") { dependsOn(copyInfoPages) }', flat)


if __name__ == "__main__":
    unittest.main()
