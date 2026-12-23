"""Test fixture: the submit, job-poll and pending-sealed state used by dictation_fake.py.

JobRoutes is a mixin that FakeDictationServer inherits. It reads the host's _who(), breaks,
service, polls_before_done, extra_sealed and sealed_delay_polls. The routes copied here:
POST /v1/audio/transcriptions (whisper/http/TranscriptionRoutes.kt:47-145),
GET /v1/jobs/{job_id} (TranscriptionRoutes.kt:147-232) and GET /v1/sync/pending-sealed
(sync-api/transcriptions/PendingSealedRoute.kt:44-47). The reply helpers are defined here so the
host module can import them without an import cycle.
"""

import base64
import json
import re
import uuid

from dictation_seal import seal

MAX_AUDIO = 25 * 1024 * 1024
RESULT = '{"text":"Dictation proof result.","segments":[],"words":[],"language":"en"}'
RESULT_NO_TEXT = '{"segments":[],"words":[],"language":"en"}'
FAIL_PREFIX = "failed after 4 attempts: whisper-server: the transcription service "
FAIL_TEXT = {"unreachable": FAIL_PREFIX + "is unreachable", "timed_out": FAIL_PREFIX + "timed out",
             "request_failed": FAIL_PREFIX + "request failed"}
UNKNOWN = "unknown or expired"  # whisper/http/TranscriptionRoutes.kt:31
PS_401 = {"error": "unauthorized", "message": "Invalid or missing user session token"}  # transcriptions/SyncResponses.kt:32
PS_403 = {"error": "forbidden", "message": "User session token required; an agent token is refused"}  # SyncResponses.kt:36


def _copy_plain(stored, breaks):
    """The plaintext of the sealed copy: the History body of the stored answer, or a broken form of it."""
    if "sealed_raw" in breaks:
        return stored.encode()
    text = json.loads(stored).get("text", "")
    if "sealed_other_text" in breaks:
        text += " changed"
    body = {"v": 1, "text": text, "source": "server", "model": "server", "duration_ms": 0,
            "created_at": "2026-12-17T00:00:00.000Z"}
    if "sealed_swapped" in breaks:
        body = {key: body[key] for key in ("v", "text", "model", "source", "duration_ms", "created_at")}
    if "sealed_missing" in breaks:
        del body["duration_ms"]
    return json.dumps(body, separators=(",", ":")).encode()


def _b64(data):
    return base64.b64encode(data).decode()


def _file_part(headers, raw):
    """The bytes of the multipart part named file (with a filename), or None."""
    m = re.search(r"boundary=([^;]+)", headers.get("Content-Type") or "")
    if not m:
        return None
    for chunk in raw.split(b"--" + m.group(1).strip('"').encode())[1:]:
        head, _, data = chunk.lstrip(b"\r\n").partition(b"\r\n\r\n")
        if re.search(rb'\bname="file"', head) and b"filename=" in head:
            return data[:-2] if data.endswith(b"\r\n") else data
    return None


def _json(code, obj):
    return code, json.dumps(obj, separators=(",", ":")).encode(), "application/json"


def _raw(code, text):
    return code, text.encode(), "application/json"


class JobRoutes:
    """Mixin for FakeDictationServer: the job and pending-sealed state and routes."""

    def _init_jobs(self):
        self.jobs, self.next_job, self.copies, self.ps_calls = {}, 1, [], 0

    def _submit(self, tok, headers, raw):
        # TranscriptionRoutes.kt:47-145: auth (401), size (413), empty (400), then 202 with the job id
        who = self._who(tok, submit=True)
        if who is None:
            return _json(401, {"error": "unauthorized"})
        audio = _file_part(headers, raw)
        if audio is not None and len(audio) > MAX_AUDIO:  # TranscriptionRoutes.kt:122
            return _json(413, {"error": "the audio is larger than the limit"})
        if not audio:  # TranscriptionRoutes.kt:125
            return _json(400, {"error": "the file part is required"})
        jid, self.next_job = self.next_job, self.next_job + 1
        # TranscriptionRoutes.kt:129-135: only an agent token on an account with keys seals
        seal_to = self.keys["box_pubkey"] if who[0] == "agent" and self.keys else None
        self.jobs[jid] = {"polls": 0, "seal_to": seal_to, "copied": False}
        return _json(200 if "submit_wrong_status" in self.breaks else 202,  # 202 body: :139
                     {"job_id": str(jid), "status": "queued"})

    def _poll_job(self, tok, ident):
        # TranscriptionRoutes.kt:147-232: auth (401), unknown id (404), queued, processing, then done
        if self._who(tok, poll=True) is None:
            return _json(401, {"error": "unauthorized"})
        job = self.jobs.get(int(ident)) if ident.isdigit() else None
        if job is None:
            return _json(404, {"error": UNKNOWN})
        job["polls"] += 1
        if job["polls"] <= self.polls_before_done or "poll_never_done" in self.breaks:
            if job["polls"] == 1:
                return _raw(200, '{"status":"queued","result":null,"queue_position":1}')  # :208-210
            return _raw(200, '{"status":"processing","result":null}')
        if self.service != "up":  # TranscriptionRoutes.kt:213-215
            return _raw(200, '{"status":"failed","result":null,"error":%s}' % json.dumps(FAIL_TEXT[self.service]))
        stored = RESULT_NO_TEXT if "result_no_text" in self.breaks else RESULT
        if job["seal_to"] and not job["copied"]:
            job["copied"] = True
            self._seal_copy(job["seal_to"], stored)
        return _raw(200, '{"status":"done","result":' + stored + "}")  # JobFormat.kt:34 doneResultBody

    def _seal_copy(self, seal_to, stored):
        plain = _copy_plain(stored, self.breaks)
        box = seal(base64.b64decode(seal_to), plain)  # ResultSealer.kt: seal to the job's key
        if "sealed_flipped" in self.breaks:
            box = box[:-1] + bytes([box[-1] ^ 1])
        for _ in range(2 if self.extra_sealed else 1):
            self.copies.append({"id": str(uuid.uuid4()), "box": box,
                                "at": self.ps_calls + self.sealed_delay_polls})

    def _pending(self, tok):
        # PendingSealedRoute.kt:44-47 with SyncRoutes.kt:166-185: a user session only
        who = self._who(tok)
        if who is None:
            return _json(401, PS_401)
        if who[0] != "session":
            return _json(403, PS_403)
        self.ps_calls += 1
        rows = [{"id": c["id"], "sealed_box": _b64(c["box"]), "created_at": "2026-12-17T00:00:00Z"}
                for c in self.copies if c["at"] <= self.ps_calls]
        return _json(200, rows)
