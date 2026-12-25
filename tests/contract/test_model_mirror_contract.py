"""Contract test for the `server/modules/model-mirror` module.

It pins the structural contract this module has with the rest of the repository
(registry entry, card, Gradle wiring, declared dependencies), and what other
modules build on: the members of `manifest.json`, the path length both archive
checks allow, where the upstream release comes from, and that the module has no
network route.
"""
import os
import re
import unittest

import contract_support

MODULE_DIR = "server/modules/model-mirror"
PACKAGE_DIR = MODULE_DIR + "/src/main/kotlin/dev/breaker/server/modelmirror"
REGISTRY = "shared/modules/model-registry/src/main/kotlin/dev/breaker/shared/models/ModelRegistry.kt"
PHONE_LIMITS = (
    "android/modules/stt-ondevice/src/main/kotlin/dev/breaker/dictation/stt/ondevice/ExtractionProfiles.kt"
)

COMPOSE = "server/modules/deploy/docker-compose.yml"

# What only a server side of a connection needs.
ROUTE_WORDS = ("ktor", "embeddedServer", "routing", "HttpServer", "ServerSocket")


def _read(rel):
    with open(os.path.join(contract_support.ROOT, rel), encoding="utf-8") as fh:
        return fh.read()


def _main_sources():
    """Every file of the module that ships, by its path from the repository root."""
    found = {}
    for folder, _, names in os.walk(os.path.join(contract_support.ROOT, MODULE_DIR, "src/main")):
        for name in names:
            rel = os.path.relpath(os.path.join(folder, name), contract_support.ROOT)
            found[rel] = _read(rel)
    return found


def _between(text, start, end):
    """The text from `start` to the next `end`; both have to be there."""
    at = text.index(start)
    return text[at:text.index(end, at + len(start))]


def _table_members(text):
    """The names in the first column of a card table, in order."""
    return re.findall(r"^\| `(\w+)` \|", text, re.M)


def _listed(source, name):
    """The strings of `val <name> = listOf(...)`, in order."""
    match = re.search(r"val %s = listOf\(([^)]*)\)" % name, source)
    assert match, "ManifestWriter.kt has no list %s" % name
    return re.findall(r'"([^"]*)"', match.group(1))


def _number(rel, name):
    found = re.findall(r"const val %s = (\d+)\b" % name, _read(rel))
    assert len(found) == 1, "%s gives %s %d times" % (rel, name, len(found))
    return int(found[0])


class ServerModulesModelMirrorContractTest(contract_support.ModuleContractTest):
    MODULE = "server_model_mirror"


class ManifestMembersTest(unittest.TestCase):
    """The writer's member names and their order are the ones of the card, section 5."""

    @classmethod
    def setUpClass(cls):
        cls.writer = _read(PACKAGE_DIR + "/ManifestWriter.kt")
        section = _between(_read(MODULE_DIR + "/AGENTS.md"), "### 5. `manifest.json`", "\nExample")
        cls.top, cls.copy = section.split("Each object in `models`")

    def _assert_same(self, name, card):
        self.assertGreater(len(card), 1, "the card table for %s was not found" % name)
        self.assertEqual(card, _listed(self.writer, name), "%s against the card" % name)

    def test_members_of_the_manifest(self):
        self._assert_same("MANIFEST_MEMBERS", _table_members(self.top))

    def test_members_of_a_copy(self):
        self._assert_same("COPY_MEMBERS", _table_members(self.copy))

    def test_members_of_a_running_download(self):
        row = _between(self.top, "| `fetching` |", "\n")
        self._assert_same("FETCHING_MEMBERS", re.findall(r'"(\w+)": <', row))


class ArchivePathLengthTest(unittest.TestCase):
    def test_the_server_and_the_phone_allow_the_same_length(self):
        self.assertEqual(
            _number(PHONE_LIMITS, "MAX_PATH_LENGTH"),
            _number(PACKAGE_DIR + "/ArchiveCheck.kt", "MAX_PATH_LENGTH"),
            "an archive the mirror publishes has to be one the phone unpacks",
        )


class UpstreamReleaseTest(unittest.TestCase):
    def test_the_release_comes_from_the_registry_entry(self):
        tags = set(re.findall(r'\brelease = "([^"]+)"', _read(REGISTRY)))
        self.assertGreater(len(tags), 1, "the registry names no releases")
        for rel, text in _main_sources().items():
            for tag in sorted(tags):
                self.assertNotIn(tag, text, "%s names the release %s itself" % (rel, tag))
        self.assertIn("entry.release", _read(PACKAGE_DIR + "/MirrorRun.kt"))


def _service_keys(text, name):
    """The keys of one compose service, in order; its block ends at the next line that is indented as little."""
    match = re.search(r"^  %s:\n((?:(?: {4}.*| *#.*| *)\n)+)" % re.escape(name), text, re.M)
    assert match, "the compose file has no service %s" % name
    return re.findall(r"^    (\w+):", match.group(1), re.M)


class NoRouteTest(unittest.TestCase):
    def test_the_compose_file_publishes_no_port(self):
        text = _read(COMPOSE)
        self.assertIn("ports", _service_keys(text, "proxy"), "the one published port is not found")
        keys = _service_keys(text, "model-mirror")
        self.assertIn("image", keys)
        for key in ("ports", "expose", "network_mode"):
            self.assertNotIn(key, keys, "the model mirror answers nobody, so it needs no %s" % key)

    def test_no_code_and_no_library_for_a_route(self):
        files = _main_sources()
        self.assertIn(PACKAGE_DIR + "/Main.kt", files)
        files[MODULE_DIR + "/build.gradle.kts"] = _read(MODULE_DIR + "/build.gradle.kts")
        for rel, text in files.items():
            for word in ROUTE_WORDS:
                self.assertNotIn(word, text, "%s has %s: the module answers nobody" % (rel, word))


if __name__ == "__main__":
    unittest.main()
