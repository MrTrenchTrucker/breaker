"""Pins for the optional device_name of LoginRequest: the openapi.yaml schema and the api-contracts
Kotlin class. Additive only: the two required members stay required, and unknown members stay refused.

Run: python3 -m unittest discover -s tests/unit/shared/api-contracts -t tests/unit/shared/api-contracts -p test_login_device_name_pin.py
"""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[4]
MODULE = ROOT / "shared" / "modules" / "api-contracts"
SPEC = MODULE / "openapi.yaml"
LOGIN_KT = MODULE / "src" / "main" / "kotlin" / "dev" / "breaker" / "shared" / "api" / "LoginRequest.kt"


def _login_request_block():
    text = SPEC.read_text(encoding="utf-8")
    start = re.search(r"^    LoginRequest:\s*$", text, re.M)
    end = re.search(r"^    LoginResponse:\s*$", text, re.M)
    if start is None or end is None or end.start() <= start.start():
        raise AssertionError("LoginRequest block not found in openapi.yaml")
    return text[start.start():end.start()]


class LoginRequestDeviceNameSpecTest(unittest.TestCase):

    def test_device_name_is_a_nullable_string_of_1_to_64(self):
        """Protects: the schema states device_name as a nullable string of 1 to 64 characters, the bound the
        server applies to the name as sent, so a schema-checking client refuses what the server refuses."""
        block = _login_request_block()
        self.assertRegex(
            block,
            r"device_name:\n\s+type: string\n\s+nullable: true\n\s+minLength: 1\n\s+maxLength: 64\n",
            "LoginRequest must carry device_name as a nullable string, minLength 1, maxLength 64",
        )

    def test_device_name_is_optional(self):
        """Protects: the required list names only username and auth_verifier, so a login without a name stays valid."""
        block = _login_request_block()
        self.assertRegex(
            block,
            r"required:\n\s+- username\n\s+- auth_verifier\n",
            "required must stay exactly username and auth_verifier",
        )
        self.assertNotIn("- device_name", block)

    def test_unknown_members_are_refused(self):
        """Protects: additionalProperties false stays set, so an unknown member in a login body is refused."""
        self.assertIn("additionalProperties: false", _login_request_block())


class LoginRequestDeviceNameKotlinTest(unittest.TestCase):

    def test_kotlin_class_has_device_name_with_null_default(self):
        """Protects: LoginRequest keeps the optional deviceName with a null default, so callers that leave it out compile."""
        text = LOGIN_KT.read_text(encoding="utf-8")
        self.assertIn("val deviceName: String? = null", text)

    def test_kotlin_init_refuses_a_bad_device_name(self):
        """Protects: the init block of the contract class refuses a bad deviceName, so the class and the server agree."""
        text = LOGIN_KT.read_text(encoding="utf-8")
        self.assertRegex(text, r"require\(deviceName == null \|\|")


if __name__ == "__main__":
    unittest.main()
