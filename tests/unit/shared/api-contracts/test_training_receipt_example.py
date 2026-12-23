"""The receipt of a stored training sample is one text on every side.

  - shared/modules/api-contracts/examples/training_sample_receipt.json  (the text, one line)
  - shared/modules/api-contracts/openapi.yaml                           (the example of the upload's 200)
  - server/modules/training/.../http/TrainingRoutes.kt                  (receiptJson, which writes it)

The phone deletes its copy of a recording only on this body. The Kotlin tests of both sides read the
same file: TrainingReceiptExampleTest on the server and HttpTrainingServerReceiptTest in the app.

Standard library only.
"""
import json
import os
import re
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from test_training_contract import TrainingContractBase, op_of  # noqa: E402

ROOT = os.path.abspath(__file__)
for _ in range(5):
    ROOT = os.path.dirname(ROOT)

EXAMPLE = os.path.join(
    ROOT, "shared", "modules", "api-contracts", "examples", "training_sample_receipt.json",
)
ROUTES = os.path.join(
    ROOT, "server", "modules", "training", "src", "main", "kotlin", "dev", "breaker",
    "server", "training", "http", "TrainingRoutes.kt",
)
TEMPLATE = re.compile(r'fun receiptJson\(r: SampleReceipt\): String =\s*"""(.*?)"""')


def read(path):
    with open(path, encoding="utf-8") as handle:
        return handle.read()


class TrainingReceiptExampleTest(TrainingContractBase):
    def test_the_file_is_one_line_with_the_four_fields_of_the_schema(self):
        text = read(EXAMPLE)
        self.assertEqual(text.count("\n"), 1, "the receipt example is not one line")
        required = self.spec["components"]["schemas"]["SampleReceipt"]["required"]
        self.assertEqual(list(json.loads(text)), list(required))

    def test_the_file_equals_the_example_in_the_spec(self):
        example = op_of(self.spec, "upload")["responses"]["200"]["content"]["application/json"]["example"]
        written = {name: str(value) for name, value in json.loads(read(EXAMPLE)).items()}
        self.assertEqual({name: str(value) for name, value in example.items()}, written)

    def test_the_text_the_route_writes_equals_the_file(self):
        found = TEMPLATE.search(read(ROUTES))
        self.assertIsNotNone(found, "TrainingRoutes.kt: no receiptJson with a text template")
        receipt = json.loads(read(EXAMPLE))
        body = found.group(1)
        for name, value in (
            ("${r.sampleId}", receipt["sample_id"]),
            ("${r.kind.wire()}", receipt["kind"]),
            ("${r.sizeBytes}", receipt["size_bytes"]),
            ("${r.count}", receipt["count"]),
        ):
            self.assertIn(name, body, "receiptJson does not write " + name)
            body = body.replace(name, str(value))
        self.assertEqual(read(EXAMPLE), body + "\n")


if __name__ == "__main__":
    unittest.main()
