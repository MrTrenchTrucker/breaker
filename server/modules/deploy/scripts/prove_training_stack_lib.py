"""Helper library for the training stack proof. Net is the real network seam; SelfNet is the in-process model.
Standard library only. Checks return (status, reason). No token, sample byte, model byte or response body is printed."""

import hashlib
import http.client
import importlib
import json
import math
import re
import secrets
import struct
import urllib.error
import urllib.request

# The poll helpers live in prove_training_stack_wait; importlib keeps this script's own imports stdlib-only.
_wait = importlib.import_module("prove_training_stack_wait")

PLANTS = ("upload", "job-failed", "model-sha", "refusal-leak")
KINDS = ("wake", "send")
UPLOADS = 10  # samples uploaded per kind
MIN_CLIPS = 10  # usable clips per kind that a job needs
MODEL_MAX = 33554432
RATE = 16000
TONE_SAMPLES = 8000  # half a second at the rate
JOB_ID = re.compile(r"[A-Za-z0-9_-]{1,64}")
HEX64 = re.compile(r"[0-9a-f]{64}")
DIGITS = re.compile(r"[0-9]+")
UNKNOWN_JOB = hashlib.sha256(b"training-proof-unissued").hexdigest()[:32]
MODEL_BYTES = b"training-proof-model-archive" * 8
NOT_FOUND = {"error": "not_found", "message": "Training job not found"}
NOT_DONE = {"error": "conflict", "message": "The training job is not done"}
DELETE_BUDGET = "the DELETE budget is spent, wait 60 seconds and run again"  # RateLimits.kt DELETE(10) per minute


class RequestFailed(Exception):
    """A connection, read or protocol error. The check that meets it reads: the request failed."""


def emit(name, status, reason=""):
    """The one printer for check lines: PASS name, or FAIL name: reason."""
    print("%s %s: %s" % (status, name, reason) if reason else "%s %s" % (status, name))


def _parse(raw):
    try:
        return json.loads(raw)
    except ValueError:
        return None


def _json(code, obj):
    return code, {"content-type": "application/json"}, json.dumps(obj).encode()


class Net:
    """The real network seam: urllib against the service. request returns (status, headers, body)."""

    def __init__(self, base):
        self.base = base.rstrip("/")

    def request(self, method, path, token=None, body=None):
        headers = {"Authorization": "Bearer " + token} if token else {}
        if body is not None:
            headers["Content-Type"] = "application/octet-stream"
        req = urllib.request.Request(self.base + path, data=body, method=method, headers=headers)
        try:
            with urllib.request.urlopen(req, timeout=10) as r:
                return r.status, {k.lower(): v for k, v in r.headers.items()}, r.read()
        except urllib.error.HTTPError as e:
            return e.code, {k.lower(): v for k, v in e.headers.items()}, e.read()
        except (OSError, http.client.HTTPException):
            raise RequestFailed() from None


class SelfNet:
    """The in-process model of the routes for --selftest, with no socket. plant names one planted failure."""

    def __init__(self, plant=None):
        self.plant = plant
        self.user, self.other = secrets.token_urlsafe(24), secrets.token_urlsafe(24)
        self.accounts = {t: {"samples": {k: {} for k in KINDS}, "jobs": {}, "model": None} for t in (self.user, self.other)}
        self.seq = 0

    def request(self, method, path, token=None, body=None):
        acct = self.accounts.get(token) if token else None
        if acct is None:
            return _json(401, {"error": "unauthorized", "message": "Invalid or missing user session token"})
        parts = path.split("/")
        if method == "PUT" and len(parts) == 6 and parts[3] == "samples":
            return self._put(acct, parts[4], parts[5], body or b"")
        if method == "DELETE" and path == "/v1/training/samples":
            acct["samples"] = {k: {} for k in KINDS}
            for job in acct["jobs"].values():
                if job["state"] in ("queued", "running"):
                    job.update(state="failed", failure="too_few_samples")
            return 204, {}, b""
        if method == "POST" and path == "/v1/training/jobs":
            self.seq += 1
            jid = "job-%d" % self.seq
            acct["jobs"][jid] = {"id": jid, "acct": acct, "state": "queued", "failure": None}
            return _json(202, {"job_id": jid, "state": "queued"})
        if method == "GET" and len(parts) == 5 and parts[3] == "jobs":
            job = self._job(acct, parts[4])
            return _json(404, NOT_FOUND) if job is None else self._status(job)
        if method == "GET" and len(parts) == 6 and parts[3] == "jobs" and parts[5] == "model":
            job = self._job(acct, parts[4])
            if job is None:
                return _json(404, NOT_FOUND)
            return _json(409, NOT_DONE) if job["state"] != "done" else self._model(job)
        if method == "DELETE" and path == "/v1/training/model":
            acct["model"] = None
            return 204, {}, b""
        return _json(404, NOT_FOUND)

    def _put(self, acct, kind, sid, body):
        if self.plant == "upload":
            return _json(500, {"error": "internal"})
        store = acct["samples"][kind]
        store[sid] = len(body)
        return _json(200, {"sample_id": sid, "kind": kind, "size_bytes": len(body), "count": len(store)})

    def _job(self, acct, jid):
        if self.plant == "refusal-leak":
            return next((a["jobs"][jid] for a in self.accounts.values() if jid in a["jobs"]), None)
        return acct["jobs"].get(jid)

    def _status(self, job):
        if job["state"] == "queued":
            job["state"] = "running"
        elif job["state"] == "running":
            self._finish(job)
        body = {"job_id": job["id"], "state": job["state"]}
        if job["state"] == "failed":
            body["failure"] = job["failure"]
        return _json(200, body)

    def _finish(self, job):
        acct = job["acct"]
        if self.plant == "job-failed":
            job.update(state="failed", failure="training_error")
        elif min(len(acct["samples"][k]) for k in KINDS) < MIN_CLIPS:
            job.update(state="failed", failure="too_few_samples")
        else:
            job["state"] = "done"
            acct["model"] = (job["id"], MODEL_BYTES)

    def _model(self, job):
        acct = job["acct"]
        if acct["model"] is None or acct["model"][0] != job["id"]:
            return _json(404, NOT_FOUND)
        data = acct["model"][1]
        sha = "0" * 64 if self.plant == "model-sha" else hashlib.sha256(data).hexdigest()
        headers = {"content-type": "application/octet-stream", "x-model-sha256": sha,
                   "x-model-size-bytes": str(len(data)), "x-model-samples-used": str(2 * MIN_CLIPS)}
        return 200, headers, data


def make_wav(index):
    """A 16 kHz mono 16-bit WAV of half a second of sine tone. Each index has its own frequency."""
    pcm = struct.pack("<%dh" % TONE_SAMPLES,
                      *(int(8000 * math.sin(2 * math.pi * (200 + 20 * index) * i / RATE)) for i in range(TONE_SAMPLES)))
    return (b"RIFF" + struct.pack("<I", 36 + len(pcm)) + b"WAVE" + b"fmt " + struct.pack("<I", 16)
            + struct.pack("<HHIIHH", 1, 1, RATE, RATE * 2, 2, 16) + b"data" + struct.pack("<I", len(pcm)) + pcm)


def _started(code, answer):
    """The job id of a start answer, or None when the answer is not a valid start."""
    if code not in (200, 202) or not isinstance(answer, dict):
        return None
    jid = answer.get("job_id")
    if not isinstance(jid, str) or not JOB_ID.fullmatch(jid) or answer.get("state") not in ("queued", "running"):
        return None
    return jid


def check_upload(net, ctx):
    """Clear the samples, then upload both kinds. Each answer gives the size and the count so far for its kind."""
    code, _, _ = net.request("DELETE", "/v1/training/samples", ctx["user"])
    if code == 429:
        return "FAIL", "the samples could not be cleared: 429, " + DELETE_BUDGET
    if code != 204:
        return "FAIL", "the samples could not be cleared before the upload"
    for kind in KINDS:
        for n in range(1, UPLOADS + 1):
            body = make_wav(KINDS.index(kind) * UPLOADS + n)
            code, _, raw = net.request("PUT", "/v1/training/samples/%s/proof-%s-%02d" % (kind, kind, n),
                                       ctx["user"], body)
            answer = _parse(raw)
            if code != 200 or not isinstance(answer, dict):
                return "FAIL", "a sample is refused"
            if answer.get("size_bytes") != len(body):
                return "FAIL", "the stored size does not match the upload"
            if answer.get("count") != n:
                return "FAIL", "the stored count does not match the upload"
    return "PASS", ""


def check_start_poll(net, ctx):
    """Start a job and poll it until it is done. Passes only on done."""
    code, _, raw = net.request("POST", "/v1/training/jobs", ctx["user"])
    jid = _started(code, _parse(raw))
    if jid is None:
        return "FAIL", "the job could not be started"
    ctx["job_id"] = jid
    state, detail = _wait.wait_job(net, ctx, jid)
    if state == "done":
        ctx["done_job"] = jid
        return "PASS", ""
    if state == "failed":
        return "FAIL", "the job failed"
    if state is None:
        return "FAIL", "the job did not finish in time"
    if state == "unreadable":
        return "FAIL", _wait.unreadable_reason(detail)
    return "FAIL", "the job status is not a known state"


def check_model(net, ctx):
    """Download the archive: non-empty and under the limit, with a checksum and a size that match the headers."""
    code, headers, raw = net.request("GET", "/v1/training/jobs/%s/model" % ctx["job_id"], ctx["user"])
    if code != 200:
        return "FAIL", "the model could not be downloaded"
    if not 0 < len(raw) <= MODEL_MAX:
        return "FAIL", "the archive is empty or over the limit"
    sha, size = headers.get("x-model-sha256", ""), headers.get("x-model-size-bytes", "")
    if not HEX64.fullmatch(sha) or hashlib.sha256(raw).hexdigest() != sha:
        return "FAIL", "the archive checksum does not match its header"
    if not DIGITS.fullmatch(size) or int(size) != len(raw):
        return "FAIL", "the archive size does not match its header"
    return "PASS", ""


def check_refusal(net, ctx):
    """Another account gets the same not_found answer as an unknown job, and a request with no token gets 401."""
    jid = ctx["job_id"]
    for suffix, what in (("", "the job"), ("/model", "the model")):
        code, _, raw = net.request("GET", "/v1/training/jobs/" + jid + suffix, ctx["other"])
        if code == 200:
            return "FAIL", "another account could read " + what
        ucode, _, uraw = net.request("GET", "/v1/training/jobs/" + UNKNOWN_JOB + suffix, ctx["other"])
        if (code, raw) != (ucode, uraw):
            return "FAIL", "an unknown job and another account's job are answered differently"
        body = _parse(raw)
        if code != 404 or not isinstance(body, dict) or body.get("error") != "not_found":
            return "FAIL", what + " is not answered as not found"
    code, _, raw = net.request("GET", "/v1/training/jobs/" + jid, None)
    ucode, _, uraw = net.request("GET", "/v1/training/jobs/" + UNKNOWN_JOB, None)
    if code != 401:
        return "FAIL", "a request without a token is not refused"
    if (code, raw) != (ucode, uraw):
        return "FAIL", "a request without a token is answered differently for an unknown job"
    return "PASS", ""


def check_stop_by_delete(net, ctx):
    """Start a job, delete the samples: it must end failed as too_few_samples, and the start-poll model must go."""
    code, _, raw = net.request("POST", "/v1/training/jobs", ctx["user"])
    jid = _started(code, _parse(raw))
    if jid is None:
        return "FAIL", "the job could not be started"
    code, _, _ = net.request("DELETE", "/v1/training/samples", ctx["user"])
    if code == 429:
        return "FAIL", "the samples were not deleted: 429, " + DELETE_BUDGET
    if code != 204:
        return "FAIL", "the samples were not deleted"
    state, detail = _wait.wait_job(net, ctx, jid)
    if state == "unreadable":
        return "FAIL", _wait.unreadable_reason(detail)
    if state == "unknown":
        return "FAIL", "the job status is not a known state"
    if state != "failed":
        return "FAIL", "the job did not end failed after the sample delete"
    if detail != "too_few_samples":
        return "FAIL", "the job failure is not too_few_samples"
    code, _, _ = net.request("DELETE", "/v1/training/model", ctx["user"])
    if code == 429:
        return "FAIL", "the model could not be deleted: 429, " + DELETE_BUDGET
    if code != 204:
        return "FAIL", "the model could not be deleted"
    code, _, _ = net.request("GET", "/v1/training/jobs/%s/model" % ctx["done_job"], ctx["user"])
    if code != 404:
        return "FAIL", "the model is still served after its delete"
    return "PASS", ""


def cleanup(net, ctx):
    """Delete the samples and the model a failed run can leave. Answers (ok, statuses): statuses holds
    one status per clause: 204 when that delete answers 204, the refused code otherwise, and 0 when the
    request is dropped. ok is True only when both clauses answer 204. The result line never depends on cleanup."""
    statuses = {}
    for name, path in (("samples", "/v1/training/samples"), ("model", "/v1/training/model")):
        try:
            code, _, _ = net.request("DELETE", path, ctx["user"])
        except Exception:  # a dropped cleanup request: status 0, since no HTTP status is 0
            code = 0
        statuses[name] = code
    ok = all(code == 204 for code in statuses.values())
    return ok, statuses
