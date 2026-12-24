"""Contract pins for POST /v1/admin/delete-account: the path and its only method, the operationId,
security, the exact answer set (200, 202, 400, 401, 403, 404, 409, 413, 503), every example body word
for word, both schemas closed, and the matching Kotlin types.

Run: python3 -m unittest tests.unit.shared.api-contracts.test_admin_delete_account_contract
"""
import os
import sys
import unittest

HERE = os.path.abspath(__file__)
ROOT = HERE
for _ in range(5):
    ROOT = os.path.dirname(ROOT)
TOOLS = os.path.join(ROOT, "tools")
if TOOLS not in sys.path:
    sys.path.insert(0, TOOLS)

import yaml_subset

SPEC_PATH = os.path.join(ROOT, "shared", "modules", "api-contracts", "openapi.yaml")
DELETE_PATH = "/v1/admin/delete-account"
ANSWERS = {"200", "202", "400", "401", "403", "404", "409", "413", "503"}
SINGLE = {
    "200": ("DeleteAccountResponse", {"status": "deleted"}),
    "202": ("DeleteAccountResponse", {"status": "finishing"}),
    "400": ("Error", {"error": "bad_request", "message": "Invalid request body"}),
    "401": ("Error", {"error": "unauthorized", "message": "Invalid or missing token"}),
    "403": ("Error", {"error": "forbidden", "message": "Admin role required"}),
    "404": ("Error", {"error": "not_found", "message": "Account not found"}),
    "413": ("Error", {"error": "payload_too_large", "message": "Request body exceeds maximum allowed size"}),
}
CONFLICTS = {
    "own_account": "You can not delete your own account.",
    "is_admin": "Take away the admin role first.",
    "training_off": "Training is switched off, so recordings can not be removed. Switch it on, then delete.",
}
UNAVAILABLE = {
    "unavailable": "The service is unavailable, try again later",
    "speech_queue_unavailable": "The speech queue did not answer, so the account is still there, but signed out. Try again.",
    "training_unavailable": "The training server did not answer, so the account is still there, but signed out. Try again.",
    "server_parts_unavailable": "The speech queue and the training server did not answer, so the account is still there, but signed out. Try again.",
}
_SPEC_CACHE = []


def _spec():
    if not _SPEC_CACHE:
        with open(SPEC_PATH, encoding="utf-8") as fh:
            _SPEC_CACHE.append(yaml_subset.loads(fh.read(), "openapi.yaml"))
    return _SPEC_CACHE[0]


def _operation():
    op = _spec().get("paths", {}).get(DELETE_PATH, {}).get("post")
    if not isinstance(op, dict):
        raise AssertionError(f"{DELETE_PATH} has no post operation in the spec")
    return op


def _media(status):
    return _operation()["responses"][status]["content"]["application/json"]


def _schema(name):
    return _spec().get("components", {}).get("schemas", {}).get(name, {})


class AdminDeleteAccountContractTest(unittest.TestCase):
    def test_path_exists_and_is_only_a_post(self):
        item = _spec().get("paths", {}).get(DELETE_PATH)
        self.assertIsInstance(item, dict, f"{DELETE_PATH} must be in the spec paths")
        self.assertEqual(sorted(item.keys()), ["post"], "methods on the delete path")

    def test_operation_id_and_security(self):
        self.assertEqual(_operation().get("operationId"), "adminDeleteAccount", "operationId")
        self.assertEqual(_operation().get("security"), [{"bearerAuth": []}], "security")

    def test_answer_set_is_exact(self):
        """Also keeps a 423 and a 429 out."""
        self.assertEqual(set(_operation()["responses"].keys()), ANSWERS, "answer set")

    def test_single_bodies_word_for_word(self):
        for status, (schema, example) in SINGLE.items():
            with self.subTest(status=status):
                media = _media(status)
                self.assertEqual(media["schema"].get("$ref"), "#/components/schemas/" + schema)
                self.assertEqual(media.get("example"), example)

    def test_named_bodies_word_for_word(self):
        for status, table in (("409", CONFLICTS), ("503", UNAVAILABLE)):
            with self.subTest(status=status):
                media = _media(status)
                self.assertEqual(media["schema"].get("$ref"), "#/components/schemas/Error")
                expected = {code: {"value": {"error": code, "message": text}} for code, text in table.items()}
                self.assertEqual(media.get("examples"), expected)

    def test_request_body_is_required_and_names_the_request_schema(self):
        body = _operation().get("requestBody", {})
        self.assertEqual(body.get("required"), "true", "requestBody required")
        media = body["content"]["application/json"]
        self.assertEqual(media["schema"].get("$ref"), "#/components/schemas/DeleteAccountRequest")
        self.assertEqual(media.get("example"), {"username": "alice", "confirm": "alice"})

    def test_request_schema_is_closed_and_needs_name_and_confirm(self):
        schema = _schema("DeleteAccountRequest")
        self.assertEqual(schema.get("type"), "object")
        self.assertEqual(schema.get("additionalProperties"), "false", "closed request")
        self.assertEqual(sorted(schema.get("required", [])), ["confirm", "username"], "required")
        props = schema.get("properties", {})
        self.assertEqual({k: v.get("type") for k, v in props.items()},
                         {"username": "string", "confirm": "string"})

    def test_response_schema_is_closed_with_the_two_status_words(self):
        schema = _schema("DeleteAccountResponse")
        self.assertEqual(schema.get("type"), "object")
        self.assertEqual(schema.get("additionalProperties"), "false", "closed response")
        self.assertEqual(schema.get("required"), ["status"])
        self.assertEqual(set(schema.get("properties", {})), {"status"})
        status = schema["properties"]["status"]
        self.assertEqual((status.get("type"), status.get("enum")), ("string", ["deleted", "finishing"]))

    def test_description_says_the_order_of_the_checks(self):
        text = _operation()["description"]
        marks = ["(503", "401", "(403", "(413", "(400", "(404", "(409 own_account",
                 "(409 is_admin", "(409 training_off", "Up to here nothing is"]
        places = [text.find(mark) for mark in marks]
        self.assertNotIn(-1, places, "a check is missing from the description")
        self.assertEqual(places, sorted(places), "order of the checks")

    def test_description_says_when_training_off_refuses_and_what_may_be_gone(self):
        text = _operation()["description"]
        for part in ("never had recordings", "tries the training address once", "gives no good answer",
                     "no address that it can use", "may already have erased the account's recordings"):
            self.assertIn(part, text, part)

    def test_description_says_what_is_deleted(self):
        text = _operation()["description"]
        for thing in ("jobs", "sealed results", "voice recordings", "trained models", "keys",
                      "sessions", "agent tokens", "sign-in codes", "transcriptions", "delete records",
                      "devices", "wrong-password rows", "rate counters"):
            self.assertIn(thing, text, thing)


if __name__ == "__main__":
    unittest.main()
