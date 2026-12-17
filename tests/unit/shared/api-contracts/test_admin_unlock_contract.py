"""Contract pins for POST /v1/admin/unlock-account: the path and its only method,
the operationId, security, the exact answer set (204, 400, 401, 403, 404, 413,
503), the fixed error bodies, the 204 that carries no content, and the request
schema (one closed object with a string username).

Run: python3 -m unittest tests.unit.shared.api-contracts.test_admin_unlock_contract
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
UNLOCK_PATH = "/v1/admin/unlock-account"
REQUEST_REF = "#/components/schemas/AdminUnlockAccountRequest"
ERROR_REF = "#/components/schemas/Error"
ANSWERS = {"204", "400", "401", "403", "404", "413", "503"}
BAD_REQUEST = {"error": "bad_request", "message": "Invalid request body"}
UNAUTHORIZED = {"error": "unauthorized", "message": "Invalid or missing token"}
FORBIDDEN = {"error": "forbidden", "message": "Admin role required"}
NOT_FOUND = {"error": "not_found", "message": "Account not found"}
TOO_LARGE = {"error": "payload_too_large", "message": "Request body exceeds maximum allowed size"}
UNAVAILABLE = {"error": "unavailable", "message": "The service is unavailable, try again later"}
_SPEC_CACHE = []


def _spec():
    if not _SPEC_CACHE:
        with open(SPEC_PATH, encoding="utf-8") as fh:
            _SPEC_CACHE.append(yaml_subset.loads(fh.read(), "openapi.yaml"))
    return _SPEC_CACHE[0]


def _operation():
    item = _spec().get("paths", {}).get(UNLOCK_PATH)
    if not isinstance(item, dict):
        raise AssertionError(f"{UNLOCK_PATH} is missing from the spec paths")
    op = item.get("post")
    if not isinstance(op, dict):
        raise AssertionError(f"{UNLOCK_PATH} has no post operation")
    return op


def _schema():
    return _spec().get("components", {}).get("schemas", {}).get("AdminUnlockAccountRequest", {})


def _error_media(status):
    return _operation()["responses"][status]["content"]["application/json"]


class AdminUnlockAccountContractTest(unittest.TestCase):
    def test_unlock_path_exists_and_is_only_a_post(self):
        """Catches a missing or renamed path, or an extra method on it."""
        item = _spec().get("paths", {}).get(UNLOCK_PATH)
        self.assertIsInstance(item, dict, f"{UNLOCK_PATH} must be in the spec paths")
        self.assertEqual(sorted(item.keys()), ["post"], "methods on the unlock path")

    def test_unlock_operation_id_is_admin_unlock_account(self):
        """Catches a renamed operationId (the client wires by this name)."""
        self.assertEqual(_operation().get("operationId"), "adminUnlockAccount", "operationId")

    def test_unlock_security_requires_bearer_auth(self):
        """Catches an open route or a missing bearerAuth requirement."""
        self.assertEqual(_operation().get("security"), [{"bearerAuth": []}], "security")

    def test_unlock_answer_set_is_exact(self):
        """Catches an answer code added or dropped: exactly 204, 400, 401, 403, 404, 413, 503."""
        self.assertEqual(set(_operation()["responses"].keys()), ANSWERS, "answer set")

    def test_unlock_has_no_200_423_or_429(self):
        """Catches a success body (200), a lock answer (423) or a rate-limit answer (429) added."""
        responses = _operation()["responses"]
        for code in ("200", "423", "429"):
            self.assertNotIn(code, responses, f"{code} must not be an answer")

    def test_unlock_204_has_no_content(self):
        """Catches a 204 answer that wrongly carries a body."""
        responses = _operation()["responses"]
        self.assertIn("description", responses["204"], "204 description")
        self.assertNotIn("content", responses["204"], "204 content")

    def test_unlock_400_body(self):
        """Catches the 400 body drifting off the fixed bad_request answer."""
        media = _error_media("400")
        self.assertEqual(media.get("schema", {}).get("$ref"), ERROR_REF, "400 schema")
        self.assertEqual(media.get("example"), BAD_REQUEST, "400 example")

    def test_unlock_401_body(self):
        """Catches the 401 body drifting off the fixed unauthorized answer."""
        media = _error_media("401")
        self.assertEqual(media.get("schema", {}).get("$ref"), ERROR_REF, "401 schema")
        self.assertEqual(media.get("example"), UNAUTHORIZED, "401 example")

    def test_unlock_403_body(self):
        """Catches the 403 body drifting off the fixed admin-refused answer."""
        media = _error_media("403")
        self.assertEqual(media.get("schema", {}).get("$ref"), ERROR_REF, "403 schema")
        self.assertEqual(media.get("example"), FORBIDDEN, "403 example")

    def test_unlock_404_body(self):
        """Catches a 404 body that echoes the name or differs from the fixed not_found answer."""
        media = _error_media("404")
        self.assertEqual(media.get("schema", {}).get("$ref"), ERROR_REF, "404 schema")
        self.assertEqual(media.get("example"), NOT_FOUND, "404 example")

    def test_unlock_413_body(self):
        """Catches the 413 body drifting off the fixed payload_too_large answer."""
        media = _error_media("413")
        self.assertEqual(media.get("schema", {}).get("$ref"), ERROR_REF, "413 schema")
        self.assertEqual(media.get("example"), TOO_LARGE, "413 example")

    def test_unlock_503_body(self):
        """Catches a 503 body that differs from the fixed unavailable answer."""
        media = _error_media("503")
        self.assertEqual(media.get("schema", {}).get("$ref"), ERROR_REF, "503 schema")
        self.assertEqual(media.get("example"), UNAVAILABLE, "503 example")

    def test_unlock_request_body_names_the_request_schema(self):
        """Catches a request body that points at another schema (reset-account's, for one)."""
        media = _operation().get("requestBody", {}).get("content", {}).get("application/json", {})
        self.assertEqual(media.get("schema", {}).get("$ref"), REQUEST_REF, "requestBody schema")

    def test_unlock_request_schema_requires_username_only(self):
        """Catches a request schema that drops username from required or requires another member."""
        self.assertEqual(set(_schema().get("required", [])), {"username"}, "required")

    def test_unlock_request_schema_is_a_closed_object(self):
        """Catches a request schema that accepts extra members (type object, additionalProperties false)."""
        self.assertEqual(_schema().get("type"), "object", "type")
        self.assertEqual(_schema().get("additionalProperties"), "false", "additionalProperties")

    def test_unlock_request_username_is_a_string(self):
        """Catches a username typed as anything but a string, or a second property."""
        props = _schema().get("properties", {})
        self.assertEqual(set(props.keys()), {"username"}, "properties")
        self.assertEqual(props["username"].get("type"), "string", "username type")

    def test_unlock_description_says_admin_only(self):
        """Catches a description that drops the admin-only statement."""
        self.assertIn("admin only", _operation()["description"].lower())

    def test_unlock_description_touches_no_session_token_password_or_key(self):
        """Catches a description that stops saying the route touches no session, token, password or key."""
        self.assertIn("touches no session, token, password or key", _operation()["description"])

    def test_unlock_description_names_every_wrong_password_row(self):
        """Catches a description that stops saying what is deleted: every wrong-password row of the account name."""
        lowered = _operation()["description"].lower()
        self.assertIn("every wrong-password row", lowered)
        self.assertIn("account name", lowered)

    def test_unlock_description_says_a_bad_name_gets_one_404(self):
        """Catches a description that stops saying an invalid or unknown name gets the one 404 answer."""
        desc = _operation()["description"]
        self.assertIn("not valid", desc.lower())
        self.assertIn("404", desc)


if __name__ == "__main__":
    unittest.main()
