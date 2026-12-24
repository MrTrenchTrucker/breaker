"""Pins for GET /health/forwarder: the spec entry says what the whisper-server route answers.

The statuses, the state words and the error code are read from the Kotlin sources, so a change
on either side alone fails here. No Gradle, no server.

Run: python3 -m unittest tests.unit.shared.api-contracts.test_forwarder_check_contract
"""
import re
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[4]
TOOLS = str(ROOT / "tools")
if TOOLS not in sys.path:
    sys.path.insert(0, TOOLS)

import yaml_subset

SPEC = ROOT / "shared" / "modules" / "api-contracts" / "openapi.yaml"
WHISPER = ROOT / "server/modules/whisper-server/src/main/kotlin/dev/breaker/server/whisper"
ROUTES = WHISPER / "http" / "TranscriptionRoutes.kt"
CHECK = WHISPER / "worker" / "ForwarderHealthCheck.kt"
PATH = "/health/forwarder"
STATUS_CODES = {"OK": "200", "NotFound": "404"}


def _between(text, start, end):
    """The text from `start` up to the next `end`; both must be there."""
    begin = text.find(start)
    if begin < 0:
        raise AssertionError(f"{start!r} not found")
    stop = text.find(end, begin)
    if stop < 0:
        raise AssertionError(f"{end!r} not found after {start!r}")
    return text[begin:stop]


def _route():
    return _between(ROUTES.read_text(encoding="utf-8"), f'get("{PATH}") {{', "\n    }\n")


def _state_words():
    enum = _between(CHECK.read_text(encoding="utf-8"), "enum class ForwarderHealthState(", "\n}\n")
    return re.findall(r'^\s+[A-Z_]+\("([a-z_]+)"\)', enum, re.M)


class ForwarderCheckContractTest(unittest.TestCase):

    def setUp(self):
        paths = yaml_subset.loads(SPEC.read_text(encoding="utf-8"), "openapi.yaml")["paths"]
        self.assertIn(PATH, paths, f"{PATH} has no spec entry")
        self.assertEqual(["get"], sorted(paths[PATH]))
        self.op = paths[PATH]["get"]

    def _json(self, status):
        self.assertIn(status, self.op["responses"])
        content = self.op["responses"][status]["content"]
        self.assertEqual(["application/json"], sorted(content))
        return content["application/json"]

    def test_the_entry_is_open_like_health(self):
        """The route reads no token, so the entry carries an empty security list."""
        self.assertNotIn("resolveAccount", _route())
        self.assertEqual([], self.op.get("security"))

    def test_the_statuses_are_the_ones_the_route_sends(self):
        sent = {STATUS_CODES.get(name, name) for name in re.findall(r"HttpStatusCode\.(\w+)", _route())}
        self.assertEqual({"200", "404"}, sent)
        self.assertEqual(sent, set(self.op["responses"]))

    def test_the_200_body_is_one_state_word_and_nothing_else(self):
        """The one member is the key the route writes, its words are the enum's, and the body is closed."""
        words = _state_words()
        self.assertEqual(["reachable", "key_refused", "not_reachable", "switched_off", "setting_unknown"], words)
        keys = re.findall(r'\\"(\w+)\\":', _route())
        self.assertEqual(["forwarder"], keys)
        body = self._json("200")
        schema = body["schema"]
        self.assertEqual("object", schema["type"])
        self.assertEqual(keys, schema["required"])
        self.assertEqual(keys, list(schema["properties"]))
        self.assertEqual("false", schema["additionalProperties"])
        self.assertEqual("string", schema["properties"]["forwarder"]["type"])
        self.assertEqual(words, schema["properties"]["forwarder"]["enum"])
        self.assertEqual(keys, list(body["example"]))
        self.assertIn(body["example"]["forwarder"], words)

    def test_the_404_body_is_the_error_code_the_route_sends(self):
        codes = re.findall(r'respondError\(call, HttpStatusCode\.NotFound, "(\w+)"\)', _route())
        self.assertEqual(["not_found"], codes)
        body = self._json("404")
        self.assertEqual({"$ref": "#/components/schemas/Error"}, body["schema"])
        self.assertEqual({"error": codes[0]}, body["example"])

    def test_the_description_says_who_reads_it_and_that_it_is_not_published(self):
        text = " ".join(self.op["description"].split())
        self.assertIn("for sync-api", text)
        self.assertIn("proxy does not publish", text)
        self.assertIn("never an address or a key", text)


if __name__ == "__main__":
    unittest.main()
