"""Pin: GET /v1/auth/setup answers a visitor without a sign-in with exactly two
booleans. The schema is closed and names no count and no user, so the contract
gives no room for more; the route has the limit and the fixed 503 of its
neighbours.

Run: python3 -m unittest discover -s tests/unit/shared/api-contracts -p test_auth_setup_contract.py
"""
import os
import sys
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))))
TOOLS = os.path.join(ROOT, "tools")
if TOOLS not in sys.path:
    sys.path.insert(0, TOOLS)

import yaml_subset

SPEC_PATH = os.path.join(ROOT, "shared", "modules", "api-contracts", "openapi.yaml")
MEMBERS = ["needs_first_account", "registration_open"]
ERROR_REF = "#/components/schemas/Error"
# The YAML reader gives every plain value as text, so true and false are compared as text here.
FIXED_503 = {"error": "unavailable", "message": "The service is unavailable, try again later"}


class AuthSetupContractTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        with open(SPEC_PATH, encoding="utf-8") as fh:
            spec = yaml_subset.loads(fh.read(), "openapi.yaml")
        cls.path = spec["paths"]["/v1/auth/setup"]
        cls.get = cls.path["get"]
        cls.schema = spec["components"]["schemas"]["SetupState"]
        cls.salt_429 = spec["paths"]["/v1/auth/salt"]["post"]["responses"]["429"]

    def test_the_answer_is_two_required_booleans_and_nothing_else(self):
        self.assertEqual("object", self.schema["type"])
        self.assertEqual(MEMBERS, sorted(self.schema["properties"]))
        self.assertEqual(MEMBERS, sorted(self.schema["required"]))
        self.assertEqual("false", self.schema["additionalProperties"])
        for name in MEMBERS:
            with self.subTest(member=name):
                self.assertEqual("boolean", self.schema["properties"][name]["type"])

    def test_the_question_is_one_get_without_a_sign_in_and_without_input(self):
        self.assertEqual(["get"], list(self.path))
        self.assertEqual([], self.get["security"])
        self.assertNotIn("parameters", self.get)
        self.assertNotIn("requestBody", self.get)

    def test_the_answers_are_200_429_and_503(self):
        responses = self.get["responses"]
        self.assertEqual(["200", "429", "503"], sorted(responses))
        good = responses["200"]["content"]["application/json"]
        self.assertEqual("#/components/schemas/SetupState", good["schema"]["$ref"])
        self.assertEqual({"needs_first_account": "true", "registration_open": "false"}, good["example"])
        for status in ("429", "503"):
            with self.subTest(status=status):
                self.assertEqual(ERROR_REF, responses[status]["content"]["application/json"]["schema"]["$ref"])
        self.assertEqual(self.salt_429["headers"], responses["429"]["headers"])
        self.assertEqual(FIXED_503, responses["503"]["content"]["application/json"]["example"])
        self.assertIn("no part of the failure is echoed", responses["503"]["description"])


if __name__ == "__main__":
    unittest.main()
