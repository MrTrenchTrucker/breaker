"""Text pins for the UpdateManifest schema in shared/modules/api-contracts/
openapi.yaml: the six field descriptions, the 200 example, and the writer
regexes the schema text describes. One focused pin per test, each assertion
carries its own message.

Run: python3 tests/unit/server/deploy/test_manifest_schema_text.py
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
WRITER_PATH = os.path.join(ROOT, "server", "modules", "deploy", "scripts", "write-manifest.sh")
UPDATES_PATH = "/v1/updates/latest.json"
_SPEC_CACHE = []


def _spec():
    if not _SPEC_CACHE:
        with open(SPEC_PATH, encoding="utf-8") as fh:
            _SPEC_CACHE.append(yaml_subset.loads(fh.read(), "openapi.yaml"))
    return _SPEC_CACHE[0]


def _manifest():
    schemas = _spec().get("components", {}).get("schemas", {})
    if "UpdateManifest" not in schemas:
        raise AssertionError("UpdateManifest schema missing")
    return schemas["UpdateManifest"]


def _example():
    op = _spec().get("paths", {}).get(UPDATES_PATH, {}).get("get")
    if not isinstance(op, dict):
        raise AssertionError(f"{UPDATES_PATH} has no get operation")
    media = op.get("responses", {}).get("200", {}).get("content", {}).get("application/json", {})
    example = media.get("example")
    if not isinstance(example, dict):
        raise AssertionError("UpdateManifest 200 example missing")
    return example


def _desc(field):
    props = _manifest().get("properties", {})
    if field not in props:
        raise AssertionError(f"UpdateManifest property {field} missing")
    return props[field].get("description", "")


class ManifestSchemaTextTest(unittest.TestCase):
    def test_signature_description_names_the_signed_text_and_scope(self):
        """T1: the signature description pins the signed text, the length and the scope."""
        d = _desc("signature")
        self.assertIn("breaker-update-v1", d, "T1 signed text breaker-update-v1")
        self.assertIn("88 characters", d, "T1 length 88 characters")
        self.assertIn("does not cover the APK bytes", d, "T1 scope excludes the APK bytes")

    def test_apk_url_description_names_the_path_rule(self):
        """T2: the apk_url description pins the path rule and that the URL is not signed."""
        d = _desc("apk_url")
        self.assertIn("/releases/<version>-<version_code>/breaker.apk", d, "T2 path rule")
        self.assertIn("does not cover this URL", d, "T2 URL not signed")

    def test_version_description_names_four_parts_and_digit_range(self):
        """T3: the version description pins A.B.C.D and the 1-to-9 digit range."""
        d = _desc("version")
        self.assertIn("A.B.C.D", d, "T3 four parts A.B.C.D")
        self.assertIn("1 to 9 digits", d, "T3 digit range")

    def test_version_code_description_names_the_range_and_minimum(self):
        """T4: the version_code description pins the 1-to-18 digit range and the minimum."""
        d = _desc("version_code")
        self.assertIn("1 to 18 digits", d, "T4 digit range")
        self.assertIn("at least 1", d, "T4 minimum")

    def test_sha256_description_names_the_hex_length(self):
        """T5: the sha256 description pins 64 lowercase hex digits."""
        self.assertIn("64 lowercase hex digits", _desc("sha256"), "T5 hex length")

    def test_example_apk_url_matches_the_writer_path_rule(self):
        """T6: the example apk_url ends with the path the writer builds for the example version and code."""
        ex = _example()
        suffix = "/releases/%s-%s/breaker.apk" % (ex["version"], ex["version_code"])
        self.assertTrue(
            ex["apk_url"].endswith(suffix),
            f"T6 apk_url {ex['apk_url']} must end with the writer path {suffix}",
        )

    def test_example_sha256_and_signature_match_their_shapes(self):
        """T7: the example sha256 is 64 hex digits and the example signature is 86 base64 chars plus ==."""
        ex = _example()
        self.assertRegex(ex["sha256"], r"^[0-9a-f]{64}$", "T7 sha256 shape")
        self.assertRegex(ex["signature"], r"^[A-Za-z0-9+/]{86}==$", "T7 signature shape")

    def test_writer_regexes_still_match_the_schema_text(self):
        """T8: the writer still carries the version and code regexes the schema text describes."""
        with open(WRITER_PATH, encoding="utf-8") as fh:
            writer = fh.read()
        self.assertIn("[0-9]{1,9}(\\.[0-9]{1,9}){3}", writer, "T8 version regex")
        self.assertIn("[1-9][0-9]{0,17}", writer, "T8 code regex")


if __name__ == "__main__":
    unittest.main()
