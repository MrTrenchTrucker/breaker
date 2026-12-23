"""Pins for the optional device_name of the complete-reset request body in openapi.yaml.
The body is inline in the path, so the block is cut from the path key to its responses key.
Additive only: the six required members stay required and unknown members stay refused.

Run: python3 -m unittest discover -s tests/unit/shared/api-contracts -t tests/unit/shared/api-contracts -p test_complete_reset_device_name_pin.py
"""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[4]
SPEC = ROOT / "shared" / "modules" / "api-contracts" / "openapi.yaml"


def _complete_reset_body():
    text = SPEC.read_text(encoding="utf-8")
    start = re.search(r"^  /v1/auth/complete-reset:\s*$", text, re.M)
    if start is None:
        raise AssertionError("complete-reset path missing from openapi.yaml")
    rest = text[start.start():]
    request = re.search(r"^      requestBody:\s*$", rest, re.M)
    responses = re.search(r"^      responses:\s*$", rest, re.M)
    if request is None or responses is None or responses.start() <= request.start():
        raise AssertionError("complete-reset requestBody block not found")
    return rest[request.start():responses.start()]


class CompleteResetDeviceNameSpecTest(unittest.TestCase):

    def test_device_name_is_a_nullable_string_of_1_to_64(self):
        """Protects: the complete-reset body states device_name as a nullable string of 1 to 64 characters, the
        bound the server applies to the name as sent."""
        block = _complete_reset_body()
        self.assertRegex(
            block,
            r"device_name:\n\s+type: string\n\s+nullable: true\n\s+minLength: 1\n\s+maxLength: 64\n",
            "complete-reset body must carry device_name as a nullable string, minLength 1, maxLength 64",
        )

    def test_required_members_are_unchanged(self):
        """Protects: the six required members stay required and device_name is not one of them, so a reset
        body without a name stays valid."""
        block = _complete_reset_body()
        self.assertRegex(
            block,
            r"required:\n\s+- username\n\s+- reset_code\n\s+- salt\n\s+- kdf_params\n\s+- kdf_version\n\s+- auth_verifier\n",
        )
        self.assertNotRegex(block, r"required:\n(?:\s+- \w+\n)*\s+- device_name\n")

    def test_unknown_members_are_refused(self):
        """Protects: additionalProperties false stays set, so an unknown member in a reset body is refused."""
        self.assertIn("additionalProperties: false", _complete_reset_body())


if __name__ == "__main__":
    unittest.main()
