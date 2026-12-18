"""Text pins for the UpdateManifest schema in shared/modules/api-contracts/
openapi.yaml: the six field descriptions, the 200 example, and the writer
regexes the schema text describes. One focused pin per test, each assertion
carries its own message.

Run: python3 tests/unit/server/deploy/test_manifest_schema_text.py
"""
import os
import re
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
SIGN_PATH = os.path.join(ROOT, "server", "modules", "deploy", "scripts", "sign-manifest.sh")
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


def _prop(field):
    props = _manifest().get("properties", {})
    if field not in props:
        raise AssertionError(f"UpdateManifest property {field} missing")
    return props[field]


def _writer():
    with open(WRITER_PATH, encoding="utf-8") as fh:
        return fh.read()


def _sign():
    with open(SIGN_PATH, encoding="utf-8") as fh:
        return fh.read()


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


    def test_version_pattern_matches_the_writer_regex(self):
        """T9: the version pattern is the writer version regex with anchors added, read from write-manifest.sh at test time."""
        pattern = _prop("version").get("pattern", "")
        writer = _writer()
        m = re.search(r'fullmatch\(r"([^"]+)",\s*text\)', writer)
        self.assertIsNotNone(m, "T9 writer version regex (re.fullmatch on text) not found in write-manifest.sh")
        self.assertEqual(
            pattern,
            "^" + m.group(1) + "$",
            "T9 version pattern must equal the writer version regex with ^ and $ added",
        )

    def test_signature_pattern_matches_the_writer_regex(self):
        """T10: the signature pattern is the writer signature regex with anchors added, read from write-manifest.sh at test time."""
        pattern = _prop("signature").get("pattern", "")
        writer = _writer()
        m = re.search(r'fullmatch\(r"([^"]+)",\s*sig\)', writer)
        self.assertIsNotNone(m, "T10 writer signature regex (re.fullmatch on sig) not found in write-manifest.sh")
        self.assertEqual(
            pattern,
            "^" + m.group(1) + "$",
            "T10 signature pattern must equal the writer signature regex with ^ and $ added",
        )

    def test_sha256_pattern_is_exactly_lowercase_hex_64(self):
        """T11: the sha256 pattern is exactly lowercase hex, 64 characters."""
        pattern = _prop("sha256").get("pattern", "")
        self.assertEqual(pattern, "^[0-9a-f]{64}$", "T11 sha256 pattern must be exactly ^[0-9a-f]{64}$")

    def test_write_manifest_sha256_hex_facts(self):
        """T12: write-manifest.sh checks the digest with the hex glob and the 64-length check, read at test time."""
        writer = _writer()
        self.assertIn("*[!0-9a-f]*", writer, "T12 write-manifest.sh lost the sha256 hex glob *[!0-9a-f]*")
        self.assertIn("${#sha}", writer, "T12 write-manifest.sh lost the sha256 length operand ${#sha}")
        self.assertIn("!= 64", writer, "T12 write-manifest.sh lost the sha256 length check != 64")

    def test_sign_manifest_sha256_hex_facts(self):
        """T13: sign-manifest.sh states the same digest rule: the hex glob and the 64-length check, read at test time."""
        sign = _sign()
        self.assertIn("*[!0123456789abcdefABCDEF]*", sign, "T13 sign-manifest.sh lost the sha256 hex glob *[!0123456789abcdefABCDEF]*")
        self.assertIn("${#sha}", sign, "T13 sign-manifest.sh lost the sha256 length operand ${#sha}")
        self.assertIn("!= 64", sign, "T13 sign-manifest.sh lost the sha256 length check != 64")

    def test_sha256_pattern_verdicts_match_the_writer_rule(self):
        """T14: the sha256 pattern's verdict equals the writer's rule on a sample table."""
        pattern = _prop("sha256").get("pattern", "")
        writer = _writer()
        self.assertIn("*[!0-9a-f]*", writer, "T14 writer hex glob missing; cannot apply the writer rule")
        self.assertIn("!= 64", writer, "T14 writer length check missing; cannot apply the writer rule")
        hexset = set("0123456789abcdef")

        def writer_verdict(sha):
            if any(c not in hexset for c in sha):
                return False
            return len(sha) == 64

        def pattern_verdict(sha):
            return re.fullmatch(pattern[1:-1], sha) is not None

        table = [
            ("64 lowercase hex", "a" * 64, True),
            ("63 hex", "a" * 63, False),
            ("65 hex", "a" * 65, False),
            ("one uppercase hex", "a" * 63 + "A", False),
            ("one non-hex char", "a" * 63 + "g", False),
            ("empty", "", False),
        ]
        for name, sha, expected in table:
            self.assertEqual(
                pattern_verdict(sha),
                writer_verdict(sha),
                f"T14 sample {name!r}: pattern verdict {pattern_verdict(sha)} != writer verdict {writer_verdict(sha)}",
            )
            self.assertEqual(
                pattern_verdict(sha),
                expected,
                f"T14 sample {name!r}: pattern verdict {pattern_verdict(sha)} != expected {expected}",
            )

    def test_version_code_maximum_and_minimum(self):
        """T15: version_code is an integer carrying minimum 1 and maximum 999999999999999999, and no pattern."""
        prop = _prop("version_code")
        self.assertEqual(str(prop.get("minimum")), "1", "T15 version_code minimum must be 1")
        self.assertEqual(str(prop.get("maximum")), "999999999999999999", "T15 version_code maximum must be 999999999999999999")
        self.assertNotIn("pattern", prop, "T15 version_code is an integer; it must not carry a pattern")


if __name__ == "__main__":
    unittest.main()
