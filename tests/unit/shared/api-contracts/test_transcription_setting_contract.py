"""Contract pins for the transcription service an admin saves: the way back (DELETE), when the
stored key is dropped, the refusal of a dictation while the service is switched off, and the
fixed words that say why the service is not answering.

The words are written here as literals, so a word added, renamed or dropped in the spec is seen.
The checks against the server code are in test_forwarder_check_contract.py and
test_route_spec_drift.py.

Run: python3 -m unittest discover -s tests/unit/shared/api-contracts -p 'test_transcription_setting_contract.py'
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

MODULE = ROOT / "shared" / "modules" / "api-contracts"
SPEC = MODULE / "openapi.yaml"
KOTLIN = MODULE / "src" / "main" / "kotlin" / "dev" / "breaker" / "shared" / "api"
SERVICE_PATH = "/v1/admin/transcription-service"
ERROR_REF = {"$ref": "#/components/schemas/Error"}
# Why the speech service is down, on /v1/status.
DOWN_WORDS = ["not_reachable", "key_refused", "switched_off", "setting_unknown"]
# The causes Test connection can name; without one the answer is just "not reachable".
TEST_WORDS = ["key_refused", "switched_off", "setting_unknown"]
# The subset reader returns every scalar as text.
EMPTY_SERVICE = {"name": "", "base_url": "", "api_key_set": "false", "enabled": "false"}


def _flat(text):
    return " ".join(text.split())


class SettingContract(unittest.TestCase):

    def setUp(self):
        spec = yaml_subset.loads(SPEC.read_text(encoding="utf-8"), "openapi.yaml")
        self.paths = spec["paths"]
        self.schemas = spec["components"]["schemas"]

    def operation(self, path, method):
        self.assertIn(method, self.paths[path], f"{path} has no {method}")
        return self.paths[path][method]

    def body(self, operation, status):
        self.assertIn(status, operation["responses"])
        return operation["responses"][status]["content"]["application/json"]


class RemoveTheSavedServiceTest(SettingContract):

    def setUp(self):
        super().setUp()
        self.delete = self.operation(SERVICE_PATH, "delete")

    def test_it_needs_a_bearer_token(self):
        self.assertEqual([{"bearerAuth": []}], self.delete.get("security"))

    def test_it_has_exactly_these_answers_and_takes_no_body(self):
        self.assertEqual({"200", "401", "403", "503"}, set(self.delete["responses"]))
        self.assertNotIn("requestBody", self.delete)

    def test_the_200_is_the_empty_service(self):
        body = self.body(self.delete, "200")
        self.assertEqual({"$ref": "#/components/schemas/TranscriptionService"}, body["schema"])
        self.assertEqual(EMPTY_SERVICE, body["example"])

    def test_the_refusals_are_the_bodies_put_sends(self):
        put = self.operation(SERVICE_PATH, "put")
        codes = {"401": "unauthorized", "403": "forbidden", "503": "unavailable"}
        for status, code in codes.items():
            body = self.body(self.delete, status)
            self.assertEqual(ERROR_REF, body["schema"], status)
            self.assertEqual(code, body["example"]["error"], status)
            self.assertEqual(self.body(put, status)["example"], body["example"], status)

    def test_the_text_says_the_key_goes_too_and_that_nothing_saved_is_no_error(self):
        text = _flat(self.delete["description"])
        self.assertIn("Admin-only", text)
        self.assertIn("together with its API key", text)
        self.assertIn("also when nothing is saved", text)


class SaveTheServiceTest(SettingContract):

    def test_the_put_text_says_when_the_stored_key_is_dropped(self):
        text = _flat(self.operation(SERVICE_PATH, "put")["description"])
        self.assertNotIn("leave the stored key unchanged", text)
        self.assertIn("keeps the stored key only when scheme, host and port of base_url stay the same", text)
        self.assertIn("a change of any of them drops it", text)

    def test_the_put_text_says_which_characters_a_key_may_have(self):
        text = _flat(self.operation(SERVICE_PATH, "put")["description"])
        self.assertIn("1 to 512 visible ASCII characters (0x21 to 0x7E)", text)
        self.assertIn("any other api_key answers 400", text)

    def test_in_use_is_an_optional_boolean_sent_only_as_false(self):
        schema = self.schemas["TranscriptionService"]
        self.assertIn("in_use", schema["properties"])
        member = schema["properties"]["in_use"]
        self.assertEqual("boolean", member["type"])
        self.assertNotIn("in_use", schema["required"])
        self.assertIn("Sent only as false", _flat(member["description"]))


class SwitchedOffDictationTest(SettingContract):

    def setUp(self):
        super().setUp()
        self.row = self.operation("/v1/audio/transcriptions", "post")["responses"]["503"]

    def test_the_503_names_the_case_and_its_place_in_the_order(self):
        text = _flat(self.row["description"])
        self.assertIn('switched off ("transcription is switched off")', text)
        self.assertIn("after the token check and before the limits, with nothing of the upload read", text)

    def test_the_503_sends_no_retry_after_for_it(self):
        """With the header the website microphone would come back by itself."""
        text = _flat(self.row["headers"]["Retry-After"]["description"])
        self.assertIn("a switched-off service sends none either", text)


class WhyTheServiceIsDownTest(SettingContract):

    def test_the_status_reason_is_one_of_four_words_and_optional(self):
        schema = self.schemas["ServiceStatus"]
        self.assertEqual(["name", "up", "reason"], list(schema["properties"]))
        self.assertEqual(["name", "up"], schema["required"])
        reason = schema["properties"]["reason"]
        self.assertEqual("string", reason["type"])
        self.assertEqual(DOWN_WORDS, reason["enum"])
        self.assertIn("Only when up is false", _flat(reason["description"]))

    def test_the_check_of_whisper_server_knows_the_same_words_and_reachable(self):
        schema = self.body(self.operation("/health/forwarder", "get"), "200")["schema"]
        words = schema["properties"]["forwarder"]["enum"]
        self.assertEqual({"reachable", *DOWN_WORDS}, set(words))
        text = _flat(self.operation("/health/forwarder", "get")["responses"]["200"]["description"])
        for word in words:
            self.assertIn(f"{word}:", text)

    def test_the_test_answer_names_three_causes_and_state_is_optional(self):
        schema = self.schemas["TestServiceResult"]
        self.assertEqual(["reachable"], schema["required"])
        self.assertEqual(["reachable", "state"], list(schema["properties"]))
        self.assertEqual("string", schema["properties"]["state"]["type"])
        self.assertEqual(TEST_WORDS, schema["properties"]["state"]["enum"])

    def test_the_test_text_says_what_is_asked_and_names_the_causes(self):
        text = _flat(self.operation("/v1/admin/test-service", "post")["description"])
        self.assertIn("the service in use", text)
        self.assertIn("only after a 404", text)
        self.assertIn("No address and no key is part of the answer", text)
        for word in TEST_WORDS:
            self.assertIn(word, text)


class StatusWordingTest(SettingContract):

    def setUp(self):
        super().setUp()
        self.status = self.operation("/v1/status", "get")
        self.text = _flat(self.status["description"])

    def test_the_text_names_the_reason_and_says_no_address(self):
        self.assertNotIn("names and booleans only", self.text)
        self.assertIn("one fixed reason word", self.text)
        self.assertIn("No versions, addresses, keys or error texts", self.text)
        for word in DOWN_WORDS:
            self.assertIn(word, self.text)

    def test_the_text_says_when_the_entry_is_listed_and_that_dictations_wait(self):
        self.assertIn("speech-service", self.text)
        self.assertIn("only while whisper-server is up", self.text)
        self.assertIn("dictations wait", self.text)

    def test_a_service_that_hangs_is_listed_as_down_and_not_left_out(self):
        """The phone reads a missing entry as fine: it says all is up when no listed service is down."""
        self.assertIn("Without an answer within 3 seconds it is listed all the same, "
                      "with up false and the reason not_reachable", self.text)
        self.assertNotIn("left out", self.text)

    def test_the_example_is_an_answer_the_server_can_send(self):
        """speech-service comes last, only beside a whisper-server that is up, and a reason needs a service that is down."""
        entries = self.body(self.status, "200")["example"]["services"]
        self.assertEqual(["sync-api", "whisper-server", "speech-service"], [entry["name"] for entry in entries])
        self.assertEqual("true", entries[1]["up"])
        for entry in entries:
            self.assertLessEqual(set(entry), {"name", "up", "reason"})
            if entry["up"] == "true":
                self.assertNotIn("reason", entry)
        self.assertEqual("false", entries[2]["up"])
        self.assertIn(entries[2]["reason"], DOWN_WORDS)


class KotlinDefaultsTest(unittest.TestCase):
    """The comparator ignores defaults; without one every caller would have to name the member."""

    def test_the_optional_members_default_to_null(self):
        for name, member in (
            ("ServiceStatus.kt", r"val reason: String\? = null"),
            ("TranscriptionService.kt", r"val inUse: Boolean\? = null"),
            ("TestServiceResult.kt", r"val state: String\? = null"),
        ):
            self.assertRegex((KOTLIN / name).read_text(encoding="utf-8"), re.compile(member), name)


if __name__ == "__main__":
    unittest.main()
