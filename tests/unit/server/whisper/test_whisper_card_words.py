"""Pins for the wording of the whisper-server card.

Each pinned change is one new sentence (or one new block) of server/modules/whisper-server/AGENTS.md.
The new wording must occur exactly once in the card, the wording it replaces must be gone, and broken
samples built from the card (the wording removed, one word changed, the wording duplicated, and the
replaced wording put back) must be rejected. Each check reads the card text only and never states a
count of scripts, tests or files.
"""
import os
import re
import unittest

REPO_ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..', '..', '..'))
CARD_REL = 'server/modules/whisper-server/AGENTS.md'

# key: (new wording, replaced wording that must be gone)
PINS = [
    ('C01',
     "- **Result retention:** a completed job's `result` stays fetchable for the result window after the job finished. The window is set by `BREAKER_WHISPER_RESULT_TTL_S` (default 600 seconds, that is 10 minutes; range 1 to 86400). Every `GET /v1/jobs/{job_id}` inside that window returns the same result. After the window the answer is `404` (unknown or expired), and the purge deletes the finished row at most about 60 seconds later. Until then the result sits here in **plaintext**, same as the queued audio does before the job finishes.",
     ['- **Result retention (ADR-018):**']),
    ('C02',
     'then truncates the write-ahead log; a truncation that does not finish is retried on the next purge tick, until one finishes',
     ['then truncates the write-ahead log; `queued`']),
    ('C03',
     'The erased bytes stay in the write-ahead log file until a checkpoint finishes; a checkpoint that does not finish is retried on the next purge tick.',
     ['- audio deleted on completion (F28).\n']),
    ('C04',
     'audio is erased from the database at that point, and from the write-ahead log once a checkpoint finishes',
     ['audio does not persist past that point']),
    ('C05',
     'The deploy backup scrubs the whisper-server copy it makes: queued and processing jobs are removed from that copy, and the audio and result text of every job are erased. A copy that cannot be scrubbed is not kept. So queued jobs are not restorable from a backup.',
     []),
    ('C06',
     "The link is plain HTTP, and the service key is sent in a header on each call, so the sync-api internal address is meant to stay inside the server stack. The deploy sets that address to the stack's own address and does not check it.",
     []),
    ('C07',
     '- The answer is `Live(accountId)` for a 200 whose body parses as `"account_id":N` with N a whole number of 1 to 18 digits, N at least 1, followed by optional white space and then a comma or closing brace, and whose top-level `"kind"` is exactly `session` or `agent`; `NotLive` for a 401; and `Unavailable` for anything else (403, 3xx, 5xx, a 200 without a clean account number, a 200 with account number 0, a 200 with no top-level kind or another kind, 19+ digits, `12abc`, `7.5`, `-3`, a refused connection, a timeout). No redirect is followed. The caller answers 503 on `Unavailable` and enqueues nothing.',
     ['with N a whole number of 1 to 18 digits followed by optional white space']),
    ('C08',
     '- Written in Kotlin on the JVM with Ktor (ADR-017). The body of the sealed copy is built with the sync body codec of api-contracts (`worker/SealedCopyBody.kt`). The sealing code comes from the shared seal module.',
     ["compiled against api-contracts' Kotlin types", 'but no source file imports its types']),
    ('C09',
     'the forwarder sends one model name for every job, `BREAKER_WHISPER_FORWARDER_MODEL`, `whisper-1` when unset',
     ['configured downstream model for every job']),
    ('C10',
     "It forwards the WAV to the service saved on the admin page, or to the URL in `BREAKER_WHISPER_FORWARDER_URL` while none is saved (F26), as one OpenAI-style multipart request. The file part is named `audio.wav` with content type `audio/wav`. The other parts (model, response format, and language or word timestamps when set) are set by this module. The downstream service must accept that request shape; by default the target is Whisper X's existing interface.",
     ['It forwards the WAV to whatever']),
    ('Q4',
     "This module reads the admin's transcription-service row from sync-api before each job and keeps the answer for 10 seconds.",
     []),
    ('C11',
     'The deploy stack does not set this variable, so the default applies.',
     []),
    ('C12',
     'The deploy stack does not use this route: it passes the key to whisper-server as an environment value (`BREAKER_WHISPER_SYNC_API_SERVICE_KEY`).',
     []),
    ('C13',
     'The deploy stack does not set either variable, so both defaults apply.',
     []),
    ('C14',
     'writes one warning line at most once an hour (the first line of a refusal at once)',
     ['alarms at most once an hour (the first alarm at once)']),
    ('C15',
     'A second scan, `SealedBoxOpenSpellingFenceTest`, also fails on a constructor call, a call split over lines, a lower-case instance call, and any file that names `SealedBox` and calls `.open(`.',
     []),
    ('C16',
     'the sealed-copy failure line, the outbox cap refusal line and,',
     ['the sealed-copy failure line and,']),
    ('C17',
     'through its function `logWorkerLine` (defined in `worker/QueueWorker.kt`), the purge-failure line (`worker/PurgeLoop.kt`), the sealed-forward lines (`worker/SealedForwardLoop.kt`) and the sealed-copy refusal line (`worker/ResultSealer.kt`)',
     ['through its function `logWorkerLine`, the purge-failure line and the sealed-forward count lines']),
    ('C18',
     'A `CancellationException` is always rethrown first (it is a shutdown, not a store failure, so it is never logged or retried).',
     ['(it is a shutdown, not a store\n']),
    ('C19',
     'The forwarder sets a 10 second connect timeout on its client and the configured request timeout (300 seconds when unset) on each request, so each call is bounded. The body read after the response has no timer of its own.',
     []),
    ('C22',
     'The forwarder adds an `Authorization` header only when a key is saved with the service, and sends it only to the address saved with that key; the service of the environment line gets none.',
     []),
]


def read_card():
    with open(os.path.join(REPO_ROOT, CARD_REL), 'r', encoding='utf-8') as handle:
        return handle.read()


def wording_problem(text, new, gone):
    found = text.count(new)
    if found != 1:
        return 'the new wording occurs %d times, not once' % found
    for old in gone:
        if old in text:
            return 'the replaced wording is still present: %r' % old[:60]
    return None


def altered(new):
    return re.sub(r'[A-Za-z]{4,}', 'altered', new, count=1)


class CardWordingPins(unittest.TestCase):
    """The whisper-server card carries each new wording once and no replaced wording."""

    def setUp(self):
        self.real = read_card()

    def test_real_card_carries_each_new_wording_once(self):
        for key, new, gone in PINS:
            with self.subTest(pin=key):
                self.assertIsNone(wording_problem(self.real, new, gone))

    def test_one_word_changed_sample_is_rejected(self):
        for key, new, gone in PINS:
            with self.subTest(pin=key):
                self.assertEqual(self.real.count(new), 1, 'the new wording is not in the card')
                broken = self.real.replace(new, altered(new), 1)
                self.assertNotEqual(broken, self.real)
                self.assertTrue(wording_problem(broken, new, gone))

    def test_removed_wording_sample_is_rejected(self):
        for key, new, gone in PINS:
            with self.subTest(pin=key):
                self.assertEqual(self.real.count(new), 1, 'the new wording is not in the card')
                broken = self.real.replace(new, '', 1)
                self.assertNotEqual(broken, self.real)
                self.assertTrue(wording_problem(broken, new, gone))

    def test_duplicated_wording_sample_is_rejected(self):
        for key, new, gone in PINS:
            with self.subTest(pin=key):
                self.assertEqual(self.real.count(new), 1, 'the new wording is not in the card')
                broken = self.real + '\n' + new
                self.assertTrue(wording_problem(broken, new, gone))

    def test_reintroduced_replaced_wording_sample_is_rejected(self):
        for key, new, gone in PINS:
            if not gone:
                continue
            with self.subTest(pin=key):
                self.assertEqual(self.real.count(new), 1, 'the new wording is not in the card')
                broken = self.real + '\n' + gone[0]
                self.assertTrue(wording_problem(broken, new, gone))


if __name__ == '__main__':
    unittest.main()
