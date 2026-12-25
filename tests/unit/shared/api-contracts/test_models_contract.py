"""Contract pins for the two routes that hand out the server's model copies: open to anyone, the closed
list of answers with their headers, the member order of the manifest, and the matching Kotlin types.

Run: python3 -m unittest discover -s tests/unit/shared/api-contracts -p test_models_contract.py
"""
import os
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(HERE))))
for folder in (os.path.join(ROOT, "tools"), HERE):
    if folder not in sys.path:
        sys.path.insert(0, folder)

from api_contracts_support import compare_fields, get_schemas, load_spec, parse_all_kotlin

MANIFEST_PATH = "/v1/models/manifest.json"
FILE_PATH = "/v1/models/files/{sha256}"
ERROR_REF = "#/components/schemas/Error"
SHA256 = "^[0-9a-f]{64}$"
# In the order the server writes them.
MEMBERS = {
    "ModelManifest": ["format", "generated_at", "models", "fetching"],
    "ModelManifestEntry": ["archive_name", "sha256", "size_bytes", "path", "previous_sha256", "digest_source",
                           "upstream_release", "upstream_asset_id", "upstream_updated_at", "fetched_at"],
    "ModelManifestFetch": ["archive_name", "started_at"],
}


class ModelsContractTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.spec = load_spec()
        cls.schemas = get_schemas(cls.spec)

    def path(self, path):
        self.assertTrue(path in self.spec["paths"], path + " is missing from the spec")
        return self.spec["paths"][path]

    def answers(self, path):
        return self.path(path)["get"]["responses"]

    def schema(self, name):
        self.assertTrue(name in self.schemas, "the schema " + name + " is missing")
        return self.schemas[name]

    def test_both_routes_are_one_get_that_needs_no_sign_in(self):
        for path, operation in ((MANIFEST_PATH, "getModelManifest"), (FILE_PATH, "downloadModelFile")):
            with self.subTest(path=path):
                self.assertEqual(["get"], list(self.path(path)))
                self.assertEqual([], self.path(path)["get"].get("security"))
                self.assertEqual(operation, self.path(path)["get"]["operationId"])

    def test_the_lists_of_answers_are_closed(self):
        self.assertEqual(["200", "404", "429", "503"], sorted(self.answers(MANIFEST_PATH)))
        self.assertEqual(["200", "206", "404", "416", "429"], sorted(self.answers(FILE_PATH)))

    def test_the_error_bodies_are_the_ones_the_server_sends(self):
        limited = {"error": "rate_limited", "message": "Too many requests."}
        for path, status, body in ((MANIFEST_PATH, "404", {"error": "not_found"}),
                                   (MANIFEST_PATH, "503", {"error": "models_unavailable"}),
                                   (MANIFEST_PATH, "429", limited),
                                   (FILE_PATH, "404", {"error": "not_found"}),
                                   (FILE_PATH, "429", limited)):
            with self.subTest(path=path, status=status):
                media = self.answers(path)[status]["content"]["application/json"]
                self.assertEqual(ERROR_REF, media["schema"]["$ref"])
                self.assertEqual(body, media["example"])
        self.assertNotIn("content", self.answers(FILE_PATH)["416"])

    def test_a_limited_request_is_told_to_wait_at_most_one_window(self):
        for path in (MANIFEST_PATH, FILE_PATH):
            with self.subTest(path=path):
                wait = self.answers(path)["429"]["headers"]["Retry-After"]["schema"]
                self.assertEqual(("integer", "1", "60"), (wait["type"], wait["minimum"], wait["maximum"]))

    def test_the_file_route_names_its_headers(self):
        answers = self.answers(FILE_PATH)
        self.assertEqual(["Cache-Control", "ETag"], sorted(answers["200"]["headers"]))
        self.assertEqual(["Cache-Control", "Content-Range", "ETag"], sorted(answers["206"]["headers"]))
        self.assertEqual(["Content-Range"], sorted(answers["416"]["headers"]))
        for status in ("200", "206"):
            with self.subTest(status=status):
                self.assertEqual(["application/octet-stream"], list(answers[status]["content"]))

    def test_the_file_route_takes_a_sha256_and_two_optional_headers(self):
        asked = {(p["in"], p["name"]): p for p in self.path(FILE_PATH)["get"]["parameters"]}
        self.assertEqual([("header", "If-Range"), ("header", "Range"), ("path", "sha256")], sorted(asked))
        self.assertEqual(SHA256, asked[("path", "sha256")]["schema"]["pattern"])
        self.assertEqual("true", asked[("path", "sha256")]["required"])
        self.assertEqual("false", asked[("header", "Range")]["required"])
        self.assertEqual("false", asked[("header", "If-Range")]["required"])

    def test_the_members_stand_in_the_order_the_server_writes_them(self):
        for name, members in MEMBERS.items():
            with self.subTest(schema=name):
                self.assertEqual(members, list(self.schema(name)["properties"]))

    def test_only_the_copy_that_was_replaced_may_be_null(self):
        for name, members in MEMBERS.items():
            with self.subTest(schema=name):
                schema = self.schema(name)
                nullable = [m for m, rule in schema["properties"].items() if rule.get("nullable") == "true"]
                self.assertEqual([m for m in members if m == "previous_sha256"], nullable)
                self.assertEqual([m for m in members if m != "previous_sha256"], schema["required"])

    def test_the_example_is_a_manifest_in_that_order(self):
        media = self.answers(MANIFEST_PATH)["200"]["content"]["application/json"]
        self.assertEqual("#/components/schemas/ModelManifest", media["schema"]["$ref"])
        example = media["example"]
        self.assertEqual(MEMBERS["ModelManifest"], list(example))
        self.assertGreaterEqual(len(example["models"]), 1)
        self.assertGreaterEqual(len(example["fetching"]), 1)
        for entry in example["models"]:
            self.assertEqual(MEMBERS["ModelManifestEntry"], list(entry))
            self.assertRegex(entry["sha256"], SHA256)
            self.assertEqual("/v1/models/files/" + entry["sha256"], entry["path"])
        for entry in example["fetching"]:
            self.assertEqual(MEMBERS["ModelManifestFetch"], list(entry))

    def test_the_kotlin_types_have_the_same_fields(self):
        kotlin = parse_all_kotlin()
        for name in MEMBERS:
            with self.subTest(schema=name):
                self.assertTrue(name in kotlin, "the Kotlin type " + name + " is missing")
                self.assertTrue(compare_fields(name, self.schema(name), kotlin[name], kotlin, self.schemas))


if __name__ == "__main__":
    unittest.main()
