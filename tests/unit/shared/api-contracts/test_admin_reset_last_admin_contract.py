"""Unit tests for the last-admin refusal of POST /v1/admin/reset-account.

Pins the 409 answer in the api-contracts spec, the description wording that
limits an admin's reset of their own account to the case where another usable
admin remains, and the position of the last-admin check in the order of the
checks (after the 404 check).

Run: python3 -m unittest discover -s tests/unit/shared/api-contracts -t tests/unit/shared/api-contracts
"""
import os
import sys
import unittest

# Add tools directory to path for yaml_subset
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))))
TOOLS = os.path.join(ROOT, "tools")
if TOOLS not in sys.path:
    sys.path.insert(0, TOOLS)

import yaml_subset

RESET_PATH = "/v1/admin/reset-account"
LAST_ADMIN_BODY = {
    "error": "conflict",
    "message": "The last admin cannot reset their own account",
}


def _load_spec():
    """Load and parse the openapi.yaml file."""
    spec_path = os.path.join(ROOT, "shared", "modules", "api-contracts", "openapi.yaml")
    if not os.path.isfile(spec_path):
        raise AssertionError(f"openapi.yaml not found at {spec_path}")
    with open(spec_path, encoding="utf-8") as fh:
        text = fh.read()
    return yaml_subset.loads(text, "openapi.yaml")


class ResetAccountConflictResponseTest(unittest.TestCase):
    """The 409 answer of the reset-account operation."""

    def setUp(self):
        self.spec = _load_spec()
        self.op = self.spec["paths"][RESET_PATH]["post"]
        self.schemas = self.spec.get("components", {}).get("schemas", {})

    def test_409_response_exists(self):
        self.assertIn("409", self.op["responses"])

    def test_409_schema_is_the_error_schema(self):
        media = self.op["responses"]["409"]["content"]["application/json"]
        self.assertIn("Error", self.schemas)
        self.assertEqual(media["schema"]["$ref"], "#/components/schemas/Error")

    def test_409_example_body_is_exact(self):
        media = self.op["responses"]["409"]["content"]["application/json"]
        self.assertEqual(media["example"], LAST_ADMIN_BODY)

    def test_409_description_names_the_last_admin_refusal(self):
        desc = self.op["responses"]["409"]["description"].lower()
        self.assertIn("last admin", desc)
        self.assertIn("own account", desc)


class ResetAccountSelfResetWordingTest(unittest.TestCase):
    """The operation description limits self-reset to the case with another usable admin."""

    def setUp(self):
        self.spec = _load_spec()
        self.desc = self.spec["paths"][RESET_PATH]["post"]["description"]
        self.lowered = self.desc.lower()

    def test_self_reset_is_qualified_by_another_usable_admin(self):
        self.assertIn(
            "may reset their own account only while another admin "
            "who is not waiting for a reset remains",
            self.lowered,
        )

    def test_no_unconditional_self_reset_sentence_remains(self):
        self.assertNotIn("may reset their own account;", self.lowered)

    def test_order_of_checks_places_409_after_404(self):
        self.assertIn("(404", self.desc)
        self.assertIn("(409", self.desc)
        self.assertGreater(self.desc.index("(409"), self.desc.index("(404"))


class SetRoleLastAdminWordingTest(unittest.TestCase):
    """The set-role last-admin refusal does not count an admin waiting for a reset."""

    def setUp(self):
        self.spec = _load_spec()
        self.op = self.spec["paths"]["/v1/admin/roles"]["post"]

    def test_set_role_last_admin_refusal_excludes_a_waiting_admin(self):
        desc = self.op["responses"]["409"]["description"].lower()
        self.assertIn("last admin", desc)
        self.assertIn("an admin waiting for a reset does not count", desc)


if __name__ == "__main__":
    unittest.main()
