"""Text pins for the whisper-server wording in its README and in the repo docs (docs/03, docs/04,
docs/05 and docs/08).

Each pinned change is one sentence. The new sentence must occur exactly once in its file, the
wording it replaces must be gone, and broken samples built from the real text (one word changed,
the sentence removed, the sentence duplicated) must be rejected. The pins read the file text only
and never hard-code a line number or a count.
"""
import os
import unittest

HERE = os.path.abspath(__file__)
ROOT = HERE
for _ in range(5):
    ROOT = os.path.dirname(ROOT)

# key: (file under the repo root, new sentence, wording that must be gone, one word to change, its replacement)
SENTENCES = {
    "readme_status": (
        "server/modules/whisper-server/README.md",
        "Session and agent token auth is wired into the transcription routes",
        ("Session-token auth is wired into the transcription routes",),
        "agent", "owner",
    ),
    "readme_caller_kind": (
        "server/modules/whisper-server/README.md",
        "These routes require a caller session or agent token in the `Authorization: Bearer` header.",
        ("These routes require a caller session token in the `Authorization: Bearer` header;",),
        "session", "user",
    ),
    "readme_refusals": (
        "server/modules/whisper-server/README.md",
        "A missing, not-live or foreign-scheme token is refused with one plain 401; an unavailable token check answers 503.",
        ("a missing, not-live, unavailable, or foreign-scheme token is refused with one plain 401,",),
        "plain", "bare",
    ),
    "readme_owner": (
        "server/modules/whisper-server/README.md",
        "Each job is owned by the account the token resolves to.",
        ("and each job is owned by the account the token resolves to.",),
        "account", "user",
    ),
    "readme_model": (
        "server/modules/whisper-server/README.md",
        "The `model` part is optional and ignored; one fixed downstream model, `BREAKER_WHISPER_FORWARDER_MODEL` or `whisper-1` when unset, serves every job.",
        ("the configured downstream model serves every job today",),
        "fixed", "configured",
    ),
    "readme_per_request": (
        "server/modules/whisper-server/README.md",
        "Per-request model selection is a later schema change.",
        (),
        "later", "earlier",
    ),
    "readme_erased": (
        "server/modules/whisper-server/README.md",
        "Audio is erased on completion (ADR-010). The erased bytes stay in the write-ahead log until a checkpoint "
        "finishes, and an unfinished checkpoint is retried on the next purge tick.",
        ("Audio is erased on completion (ADR-010), unchanged.",),
        "unfinished", "finished",
    ),
    "threat_token_route_refusal": (
        "docs/03-security-threat-model.md",
        "If sync-api cannot be reached, whisper-server refuses the request with one plain 503 and enqueues nothing",
        ("refuses the request with one plain 401 and enqueues nothing",),
        "plain", "bare",
    ),
    "threat_agent_tokens": (
        "docs/03-security-threat-model.md",
        "(whisper-server: both job routes now accept a live session token or a live agent token;",
        ("both job routes now require a live session token",),
        "both", "each",
    ),
    "build_order_transport": (
        "docs/04-build-order.md",
        "plain HTTP; service key on the internal token check; VPN bind check on the proxy port.",
        ("TLS + API key; VPN bind check.",),
        "internal", "private",
    ),
    "build_order_fifo_workers": (
        "docs/04-build-order.md",
        "FIFO workers (one by default) forwarding audio to the transcription service at `BREAKER_WHISPER_FORWARDER_URL`",
        ("single FIFO worker forwarding audio to the admin-configured transcription service",),
        "transcription", "speech",
    ),
    "decisions_worker_default": (
        "docs/05-decisions-and-risks.md",
        "one worker by default (`BREAKER_WHISPER_WORKERS`, 1 to 16)",
        ("a single worker",),
        "default", "startup",
    ),
    "decisions_d18_queue": (
        "docs/05-decisions-and-risks.md",
        "one worker by default (`BREAKER_WHISPER_WORKERS`, 1 to 16) takes the jobs in order, and no two jobs of one "
        "account run at once;",
        ("one worker by default (`BREAKER_WHISPER_WORKERS`, 1 to 16)\nprocesses one job at a time;",),
        "jobs", "tasks",
    ),
    "decisions_token_owner": (
        "docs/05-decisions-and-risks.md",
        "The job routes check the caller's token, and each job is owned by the account that token resolves to.",
        ("Today the job API checks no token and every job has one fixed owner.",),
        "routes", "paths",
    ),
    "decisions_d21_hardcoded": (
        "docs/05-decisions-and-risks.md",
        "The transcription endpoint is not hardcoded: admins save it in the web FE, and "
        "`BREAKER_WHISPER_FORWARDER_URL` in the server's environment counts while none is saved.",
        ("The transcription endpoint is not hardcoded: admins configure it in the web FE",),
        "endpoint", "address",
    ),
    "decisions_d21_service_row": (
        "docs/05-decisions-and-risks.md",
        "The saved service is a container on the same Docker network, an IP or an external URL, with a connectivity "
        "test; `whisper-server` reads it through sync-api before each job.",
        ("(Docker network, IP, or external URL) with a connectivity test. The server",),
        "connectivity", "reachability",
    ),
    "decisions_d21_forwards": (
        "docs/05-decisions-and-risks.md",
        "`whisper-server` forwards the audio, so service API keys never reach phones and the FIFO queue works "
        "whatever service is set (F26).",
        ("proxies audio to it, so service API keys never reach phones and the FIFO queue",
         "works regardless of which service is configured (F26)."),
        "phones", "clients",
    ),
    "glossary_entry_intro": (
        "docs/08-glossary.md",
        "**Transcription service** — The downstream speech-to-text backend `whisper-server` forwards audio to.",
        ("forwards audio to. Admin-configured in the web FE (name,",),
        "downstream", "upstream",
    ),
    "glossary_entry_address": (
        "docs/08-glossary.md",
        "Its address is the one an admin saved in the web FE, or `BREAKER_WHISPER_FORWARDER_URL` in the server's "
        "environment while none is saved; the default target is the existing Whisper X container "
        "(`docs/01-requirements.md` F26).",
        ("the default configured target is the existing Whisper X",),
        "existing", "other",
    ),
    "glossary_entry_admin_row": (
        "docs/08-glossary.md",
        "The web FE has an admin form for it (name, base URL, optional API key, enabled) with a connectivity "
        "test; sync-api stores it, and `whisper-server` reads it before each job, so a change does not need a "
        "restart (`ADR-008-configurable-service.md`).",
        ("(name,\nbase URL, optional API key, enabled) with a connectivity test — never",
         "hardcoded; the default configured target"),
        "does", "did",
    ),
    "glossary_fifo_workers": (
        "docs/08-glossary.md",
        "through FIFO workers before forwarding to the",
        ("through one FIFO worker before forwarding to the",),
        "FIFO", "LIFO",
    ),
    "glossary_one_worker_default": (
        "docs/08-glossary.md",
        "One worker by default; `BREAKER_WHISPER_WORKERS` sets 1 to 16, and no two jobs of one account run at once.",
        (),
        "account", "owner",
    ),
}


def read_text(rel):
    with open(os.path.join(ROOT, rel), encoding="utf-8") as fh:
        return fh.read()


def problem(text, new, gone):
    """None unless the new sentence occurs once and none of the wording that must be gone is present."""
    found = text.count(new)
    if found != 1:
        return "the new sentence must occur once (found %d)" % found
    for old in gone:
        if old in text:
            return "the replaced wording is still present: %r" % old
    return None


class WhisperDocWordsPins(unittest.TestCase):
    def setUp(self):
        self.texts = {}
        for key, (rel, _new, _gone, _word, _repl) in SENTENCES.items():
            if rel not in self.texts:
                self.texts[rel] = read_text(rel)

    def _text(self, key):
        return self.texts[SENTENCES[key][0]]

    def _accepts(self, key):
        _rel, new, gone, _word, _repl = SENTENCES[key]
        self.assertIsNone(problem(self._text(key), new, gone),
                          "the real text of %s must be accepted" % key)

    def _rejects_word_change(self, key):
        self._accepts(key)
        _rel, new, gone, word, repl = SENTENCES[key]
        self.assertIn(word, new, "the word sample must name a word of the sentence")
        text = self._text(key)
        broken = text.replace(new, new.replace(word, repl, 1), 1)
        self.assertNotEqual(broken, text, "the word sample must change the text")
        self.assertIsNotNone(problem(broken, new, gone),
                             "a changed word in %s must be rejected" % key)

    def _rejects_removal(self, key):
        self._accepts(key)
        _rel, new, gone, _word, _repl = SENTENCES[key]
        text = self._text(key)
        broken = text.replace(new, "", 1)
        self.assertNotEqual(broken, text, "the removal sample must change the text")
        self.assertIsNotNone(problem(broken, new, gone),
                             "a removed %s sentence must be rejected" % key)

    def _rejects_duplicate(self, key):
        self._accepts(key)
        _rel, new, gone, _word, _repl = SENTENCES[key]
        text = self._text(key)
        broken = text.replace(new, new + " " + new, 1)
        self.assertNotEqual(broken, text, "the duplicate sample must change the text")
        self.assertIsNotNone(problem(broken, new, gone),
                             "a duplicated %s sentence must be rejected" % key)

    def _pins(self, key):
        self._rejects_word_change(key)
        self._rejects_removal(key)
        self._rejects_duplicate(key)

    def test_readme_status_pins(self):
        self._pins("readme_status")

    def test_readme_caller_kind_pins(self):
        self._pins("readme_caller_kind")

    def test_readme_refusals_pins(self):
        self._pins("readme_refusals")

    def test_readme_owner_pins(self):
        self._pins("readme_owner")

    def test_readme_model_pins(self):
        self._pins("readme_model")

    def test_readme_per_request_pins(self):
        self._pins("readme_per_request")

    def test_readme_erased_pins(self):
        self._pins("readme_erased")

    def test_threat_token_route_refusal_pins(self):
        self._pins("threat_token_route_refusal")

    def test_threat_agent_tokens_pins(self):
        self._pins("threat_agent_tokens")

    def test_build_order_transport_pins(self):
        self._pins("build_order_transport")

    def test_build_order_fifo_workers_pins(self):
        self._pins("build_order_fifo_workers")

    def test_decisions_worker_default_pins(self):
        self._pins("decisions_worker_default")

    def test_decisions_d18_queue_pins(self):
        self._pins("decisions_d18_queue")

    def test_decisions_token_owner_pins(self):
        self._pins("decisions_token_owner")

    def test_decisions_d21_hardcoded_pins(self):
        self._pins("decisions_d21_hardcoded")

    def test_decisions_d21_service_row_pins(self):
        self._pins("decisions_d21_service_row")

    def test_decisions_d21_forwards_pins(self):
        self._pins("decisions_d21_forwards")

    def test_glossary_entry_intro_pins(self):
        self._pins("glossary_entry_intro")

    def test_glossary_entry_address_pins(self):
        self._pins("glossary_entry_address")

    def test_glossary_entry_admin_row_pins(self):
        self._pins("glossary_entry_admin_row")

    def test_glossary_fifo_workers_pins(self):
        self._pins("glossary_fifo_workers")

    def test_glossary_one_worker_default_pins(self):
        self._pins("glossary_one_worker_default")


if __name__ == "__main__":
    unittest.main()
