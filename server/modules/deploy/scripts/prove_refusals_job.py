"""Helpers for check 7 of the refusals proof script: the dictation transcript.

Check 7 uploads one audio file part, polls the job until it is done or failed, and reads
the transcript the owner gets back from the done body. The logs are read only after the
job is done. Standard library only. Nothing here prints a transcript or an audio byte.
"""

import json
import re
import struct
import subprocess
import time

import prove_refusals_lib as lib
from prove_refusals_source import _find_kotlin_file, _read_int_constant

BOUNDARY = "proof-upload-boundary-0001"
AUDIO_FILENAME = "proof.wav"
MIN_TRANSCRIPT_CHARS = 12
JOB_POLL_INTERVAL_SECONDS = 0.5
LOGS_TIMEOUT_SECONDS = 30
WHISPER_CONFIG_FILE = "WhisperConfig.kt"
# WhisperConfig.kt: the poll rate cap, polls per 60 s window per account (session tokens).
POLL_LIMIT_CONSTANT = "DEFAULT_POLL_RATE_LIMIT"
POLL_LINE_MISSING = ('the job poll line "GET /v1/jobs/<job_id>" is missing from the logs; '
                     'the proxy access log is needed')


def tiny_wav_bytes(seconds=0.25, rate=8000):
    """A short real mono 16-bit PCM WAV of silence, built at run time."""
    pcm = b"\x00\x00" * int(rate * seconds)
    fmt_chunk = struct.pack("<4sIHHIIHH", b"fmt ", 16, 1, 1, rate, rate * 2, 2, 16)
    data_chunk = struct.pack("<4sI", b"data", len(pcm)) + pcm
    body = fmt_chunk + data_chunk
    return struct.pack("<4sI4s", b"RIFF", len(body) + 4, b"WAVE") + body


def read_audio(path):
    """The bytes of the clip given with --audio, sent as the upload exactly as read."""
    with open(path, "rb") as handle:
        return handle.read()


def poll_limit(repo_root):
    """The poll cap: DEFAULT_POLL_RATE_LIMIT read from the whisper config source.
    None when the source cannot be read; the caller then FAILs and never guesses.
    """
    config = _find_kotlin_file(repo_root, WHISPER_CONFIG_FILE)
    return _read_int_constant(config, POLL_LIMIT_CONSTANT)


def poll_line_present(logs, job_id):
    """True when the logs carry the job's own proxy access line: "GET /v1/jobs/<job_id>"
    then a three-digit status. The id is matched whole, so job 1 does not match job 12.
    """
    pattern = '"GET /v1/jobs/%s" \\d{3}\\b' % re.escape(str(job_id))
    return re.search(pattern, logs) is not None


def _json_object(text):
    try:
        obj = json.loads(text)
    except ValueError:
        return {}
    return obj if isinstance(obj, dict) else {}


def poll_to_terminal(base_url, user_token, job_id, cap):
    """Poll GET /v1/jobs/{id} at most cap times and return (state, value).

    state is 'done' (value: the transcript text, which is result.text of the done body),
    'failed', 'rate_limited' (a 429), 'exhausted' (the cap was reached with no terminal
    status) or 'error' (value: the HTTP status of a poll that was neither 200 nor 429).
    The logs are not read here; the caller reads them only after 'done'.
    """
    for _ in range(cap):
        resp = lib.http_request("GET", base_url + "/v1/jobs/%s" % job_id,
                                headers=lib.bearer_headers(user_token))
        if resp.status == 429:
            return "rate_limited", None
        if resp.status != 200:
            return "error", resp.status
        answer = _json_object(resp.body)
        if answer.get("status") == "failed":
            return "failed", None
        if answer.get("status") == "done":
            result = answer.get("result")
            return "done", (result.get("text") if isinstance(result, dict) else None)
        time.sleep(JOB_POLL_INTERVAL_SECONDS)
    return "exhausted", None


def collect_logs(logs_file, logs_cmd):
    """Return (text, reason); reason is set when no log source is readable."""
    if logs_file:
        try:
            with open(logs_file, "r", encoding="utf-8", errors="replace") as handle:
                return handle.read(), None
        except OSError:
            return None, "the log file %s is not readable" % logs_file
    if not logs_cmd:
        return None, "no log source is set"
    try:
        proc = subprocess.run(logs_cmd, shell=True, capture_output=True,
                              text=True, errors="replace",
                              timeout=LOGS_TIMEOUT_SECONDS)
    except (OSError, subprocess.SubprocessError):
        return None, "the log command %s did not run" % logs_cmd
    if proc.returncode != 0:
        return None, "the log command %s exited %d" % (logs_cmd, proc.returncode)
    return (proc.stdout or "") + (proc.stderr or ""), None
