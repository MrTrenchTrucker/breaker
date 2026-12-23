"""Contract pins for the upload and queue refusals of POST /v1/audio/transcriptions.

The error words and the wait of a full queue are read from whisper-server's
source, so the contract and the code cannot drift apart. The expected words are
also written here, so a change of both sides is seen too.

Run: python3 -m unittest discover -s tests/unit/shared/api-contracts -p 'test_transcriptions_refusals_contract.py'
"""
import os
import re
import sys
import unittest

ROOT = os.path.abspath(__file__)
for _ in range(5):
    ROOT = os.path.dirname(ROOT)
TOOLS = os.path.join(ROOT, "tools")
if TOOLS not in sys.path:
    sys.path.insert(0, TOOLS)

import yaml_subset

SPEC_PATH = os.path.join(ROOT, "shared", "modules", "api-contracts", "openapi.yaml")
WHISPER = os.path.join(ROOT, "server", "modules", "whisper-server", "src", "main", "kotlin",
                       "dev", "breaker", "server", "whisper")
ERROR_REF = "#/components/schemas/Error"
FULL_QUEUE = "the queue is full"
FULL_ACCOUNT = "this account has too many queued jobs"


def _read(path):
    with open(path, encoding="utf-8") as handle:
        return handle.read()


def _source(*parts):
    return _read(os.path.join(WHISPER, *parts))


def _responses():
    spec = yaml_subset.loads(_read(SPEC_PATH), "openapi.yaml")
    return spec["paths"]["/v1/audio/transcriptions"]["post"]["responses"]


def _row(status):
    rows = _responses()
    if status not in rows:
        raise AssertionError("the route has no %s response" % status)
    return rows[status]


def _wait_header(status):
    header = _row(status).get("headers", {}).get("Retry-After")
    if header is None:
        raise AssertionError("the %s response has no Retry-After header" % status)
    return header


def _full_queue_wait():
    found = re.search(r"QUEUE_FULL_RETRY_AFTER_SECONDS: Int = (\d+)", _source("http", "UploadGate.kt"))
    if found is None:
        raise AssertionError("UploadGate.kt has no QUEUE_FULL_RETRY_AFTER_SECONDS")
    return found.group(1)


class HeaderRefusals(unittest.TestCase):

    def test_411_names_both_causes_and_comes_before_the_upload(self):
        text = _row("411")["description"]
        for words in ("No Content-Length", "any Transfer-Encoding", "length_required",
                      "before the upload is read"):
            self.assertIn(words, text)

    def test_411_body_is_the_error_the_code_sends(self):
        media = _row("411")["content"]["application/json"]
        self.assertEqual(media["schema"], {"$ref": ERROR_REF})
        self.assertEqual(media["example"], {"error": "length_required"})
        self.assertIn('HeaderRefusal(HttpStatusCode.LengthRequired, "length_required")',
                      _source("http", "UploadGate.kt"))

    def test_400_names_the_bad_length_beside_the_missing_file(self):
        text = _row("400")["description"]
        for words in ("the file part is required", "bad_content_length",
                      "not exactly one value of plain digits that fits a 64-bit number",
                      "before the upload is read"):
            self.assertIn(words, text)
        self.assertIn('HeaderRefusal(HttpStatusCode.BadRequest, "bad_content_length")',
                      _source("http", "UploadGate.kt"))


class QueueRefusals(unittest.TestCase):

    def test_429_names_the_rate_limits_and_the_full_account(self):
        text = _row("429")["description"]
        for words in ("BREAKER_WHISPER_AGENT_RATE_LIMIT_PER_MIN",
                      "BREAKER_WHISPER_USER_RATE_LIMIT_PER_MIN",
                      FULL_ACCOUNT, "after the upload is read", "nothing stored"):
            self.assertIn(words, text)

    def test_429_wait_covers_both_cases(self):
        text = _wait_header("429")["description"]
        self.assertIn("whole seconds left in the window, rounded up, minimum 1", text)
        self.assertIn("Full account: %s." % _full_queue_wait(), text)

    def test_503_names_the_token_check_and_the_full_queue(self):
        text = _row("503")["description"]
        for words in ("A failed token check", FULL_QUEUE, "after the upload is read",
                      "nothing stored"):
            self.assertIn(words, text)

    def test_503_wait_belongs_to_the_full_queue_only(self):
        header = _wait_header("503")
        # The subset reader returns every scalar as text.
        self.assertEqual(header["schema"], {"type": "integer", "minimum": "1"})
        self.assertIn("Full queue: %s." % _full_queue_wait(), header["description"])
        self.assertIn("A failed token check sends no Retry-After", header["description"])

    def test_the_queue_words_are_the_ones_the_store_throws(self):
        store = _source("jobs", "JobStore.kt")
        self.assertIn('QueueCap.TOTAL, "whisper-server: %s"' % FULL_QUEUE, store)
        self.assertIn('QueueCap.PER_ACCOUNT, "whisper-server: %s"' % FULL_ACCOUNT, store)


if __name__ == "__main__":
    unittest.main()
