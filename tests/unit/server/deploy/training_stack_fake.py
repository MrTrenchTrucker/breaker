"""Test fixture: a strict fake of the training routes for the training stack proof.

Loopback only: FakeTrainingServer serves on 127.0.0.1 from a daemon thread; each run gets its own
fake with empty state. Route shapes and constant bodies follow the real code named in the comments
(TrainingRoutes.kt, TrainingStore.kt, TrainingContract.kt). break_ is None or a BREAKS name."""

import hashlib
import json
import re
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

KINDS = ("wake", "send")
SAMPLE_CAP = 20  # TrainingContract.kt:19, per kind
MIN_CLIPS = 10  # TrainingContract.kt:16, per kind, checked at job time
POLLS_TO_DONE = 2  # polls that move a claimed job to done
MODEL_BYTES = b"training-stack-fake-archive-0001"  # the deterministic archive body
SAMPLE_ID = re.compile(r"[A-Za-z0-9_-]{1,64}")  # TrainingRoutes.kt:32
UNAUTH = {"error": "unauthorized", "message": "Invalid or missing user session token"}  # :36
SAMPLES_FULL = {"error": "conflict", "message": "At most 20 samples per kind are kept"}  # :45
JOB_NOT_FOUND = {"error": "not_found", "message": "Training job not found"}  # :46
JOB_NOT_DONE = {"error": "conflict", "message": "The training job is not done"}  # :47
BAD_REQUEST = {"error": "bad_request", "message": "Invalid sample upload"}  # not in the survey
NO_ROUTE = {"error": "not_found", "message": "Route not found"}  # not in the survey
UNKNOWN_JOB = {"error": "not_found", "message": "Unknown job"}  # the differing body of the break
# The answer of BREAK_REFUSAL_BLIND: the same non-200, non-not_found body for any job route of the other account.
BLIND = {"error": "forbidden", "message": "Not allowed for this account"}
INTERNAL = {"error": "internal_error", "message": "Internal error"}  # the 500 of the upload and delete breaks
UNAVAILABLE = {"error": "unavailable", "message": "The service is unavailable, try again later"}  # the 503 of TrainingRoutes.kt:162,199
RATE_LIMITED = {"error": "rate_limited", "message": "Too many requests."}  # the 429 of TrainingRoutes.kt:174
# The 401 of BREAK_NO_TOKEN_JOB_DIFFERS for a known job id sent without a token.
NO_TOKEN_JOB = {"error": "unauthorized", "message": "Job access needs a signed-in session"}

BREAKS = frozenset({
    "BREAK_UPLOAD", "BREAK_UPLOAD_COUNT", "BREAK_NEVER_DONE", "BREAK_JOB_FAILS",
    "BREAK_MODEL_SHA", "BREAK_MODEL_SIZE", "BREAK_MODEL_EMPTY",
    "BREAK_REFUSAL_READS_JOB", "BREAK_REFUSAL_READS_MODEL", "BREAK_REFUSAL_UNKNOWN_DIFFERS",
    "BREAK_REFUSAL_BLIND", "BREAK_NO_TOKEN_OK", "BREAK_STOP_NOT_204", "BREAK_STOP_JOB_SURVIVES",
    "BREAK_STOP_WRONG_FAILURE", "BREAK_MODEL_SURVIVES", "BREAK_NO_TOKEN_JOB_DIFFERS",
    "BREAK_DELETE_SAMPLES_REFUSED", "BREAK_DELETE_SAMPLES_200",
    "BREAK_JOB_UNAVAILABLE_ONCE", "BREAK_JOB_RATE_LIMITED_ONCE", "BREAK_JOB_DROP_ONCE",
    "BREAK_DELETE_429", "BREAK_CLEANUP_REFUSED",
})


def _reply(code, body=None, ctype="application/json", extra=None):
    if body is None:
        data = b""
    elif isinstance(body, bytes):
        data = body
    else:
        data = json.dumps(body).encode()
    return code, data, ctype, extra or {}


def _bearer(headers):
    scheme, _, tok = (headers.get("Authorization") or "").partition(" ")
    return tok.strip() if scheme.lower() == "bearer" else ""


def _make_handler(fake):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def _serve(self, method):
            raw = self.rfile.read(int(self.headers.get("Content-Length") or 0))
            reply = fake.handle(method, self.path, self.headers, raw)
            if reply is None:  # a dropped request: close the connection with no answer
                self.close_connection = True
                return
            code, body, ctype, extra = reply
            self.send_response(code)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(len(body)))
            for key, value in extra.items():
                self.send_header(key, value)
            self.end_headers()
            self.wfile.write(body)

        def do_GET(self):
            self._serve("GET")

        def do_PUT(self):
            self._serve("PUT")

        def do_POST(self):
            self._serve("POST")

        def do_DELETE(self):
            self._serve("DELETE")

    return Handler


class FakeTrainingServer:
    """The accounts user and other, each keyed by its session token. start() serves on 127.0.0.1."""

    def __init__(self, user_token, other_token, break_=None):
        if break_ is not None and break_ not in BREAKS:
            raise ValueError("training fake: unknown break " + str(break_))
        self.break_ = break_
        self.tokens = {user_token: "user", other_token: "other"}
        self.accounts = {name: {"samples": {k: {} for k in KINDS}, "model": None}
                         for name in ("user", "other")}
        self.jobs, self.next_job = {}, 1
        self.requests = []
        self.status_reads, self.delete_counts = 0, {}
        self.lock = threading.Lock()
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), _make_handler(self))
        self.base = "http://127.0.0.1:%d" % self.server.server_address[1]
        self._thread = None

    def start(self):
        self._thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self._thread.start()

    def stop(self):
        if self._thread is not None:
            self.server.shutdown()
            self._thread.join(timeout=10)
        self.server.server_close()

    def samples_held(self, name):
        """The number of samples the named account holds, over both kinds."""
        with self.lock:
            return sum(len(store) for store in self.accounts[name]["samples"].values())

    def seed_sample(self, kind, name):
        """Leave a sample of one kind on the proof account, as a failed run can."""
        with self.lock:
            self.accounts["user"]["samples"][kind][name] = 1

    def handle(self, method, raw_path, headers, raw):
        path = raw_path.split("?")[0]
        with self.lock:
            self.requests.append((method, path))
            return self._route(method, path, headers, raw)

    def _route(self, method, path, headers, raw):
        tok = _bearer(headers)
        who = self.tokens.get(tok)
        if who is None and not tok and self.break_ == "BREAK_NO_TOKEN_OK" and method == "GET" \
                and path.startswith("/v1/training/jobs/"):
            who = "user"
        if who is None and not tok and self.break_ == "BREAK_NO_TOKEN_JOB_DIFFERS" and method == "GET" \
                and path.startswith("/v1/training/jobs/") and path[len("/v1/training/jobs/"):] in self.jobs:
            return _reply(401, NO_TOKEN_JOB)
        if who is None:
            return _reply(401, UNAUTH)
        if method == "DELETE" and self.break_ == "BREAK_DELETE_429":
            return _reply(429, RATE_LIMITED, extra={"Retry-After": "60"})  # the DELETE bucket is spent
        if who == "other" and self.break_ == "BREAK_REFUSAL_BLIND" and method == "GET" \
                and path.startswith("/v1/training/jobs/"):
            return _reply(403, BLIND)  # the same answer for every job id, so only the not-found line can see it
        if method == "PUT" and path.startswith("/v1/training/samples/"):
            return self._upload(who, path[len("/v1/training/samples/"):], raw)
        if method == "DELETE" and path == "/v1/training/samples":
            return self._delete_samples(who)
        if method == "POST" and path == "/v1/training/jobs":
            return self._start(who)
        if method == "GET" and path.startswith("/v1/training/jobs/"):
            rest = path[len("/v1/training/jobs/"):]
            if rest.endswith("/model"):
                return self._model(who, rest[:-len("/model")])
            return self._status(who, rest)
        if method == "DELETE" and path == "/v1/training/model":
            return self._delete_model(who)
        return _reply(404, NO_ROUTE)

    def _upload(self, who, rest, raw):
        if self.break_ == "BREAK_UPLOAD":
            return _reply(500, INTERNAL)
        parts = rest.split("/")
        if len(parts) != 2 or parts[0] not in KINDS or not SAMPLE_ID.fullmatch(parts[1]) or not raw:
            return _reply(400, BAD_REQUEST)
        kind, sid = parts
        store = self.accounts[who]["samples"][kind]
        if sid in store:  # TrainingStore.kt:79-80: an existing id keeps its stored size and the current count
            return _reply(200, {"sample_id": sid, "kind": kind, "size_bytes": store[sid], "count": len(store)})
        if len(store) >= SAMPLE_CAP:
            return _reply(409, SAMPLES_FULL)
        store[sid] = len(raw)
        count = len(store) + (1 if self.break_ == "BREAK_UPLOAD_COUNT" else 0)
        return _reply(200, {"sample_id": sid, "kind": kind, "size_bytes": len(raw), "count": count})

    def _cleanup_refused(self, who):
        """True when the cleanup break refuses the model delete: a second model delete once every job of the account has ended."""
        if self.break_ != "BREAK_CLEANUP_REFUSED":
            return False
        self.delete_counts["model"] = self.delete_counts.get("model", 0) + 1
        jobs = [job for job in self.jobs.values() if job["acct"] == who]
        return self.delete_counts["model"] > 1 and bool(jobs) and all(job["state"] in ("done", "failed") for job in jobs)

    def _delete_samples(self, who):
        if self.break_ == "BREAK_DELETE_SAMPLES_REFUSED":
            return _reply(500, INTERNAL)
        queued = [job for job in self.jobs.values() if job["acct"] == who and job["state"] == "queued"]
        for store in self.accounts[who]["samples"].values():
            store.clear()
        if self.break_ != "BREAK_STOP_JOB_SURVIVES":
            failure = "training_error" if self.break_ == "BREAK_STOP_WRONG_FAILURE" else "too_few_samples"
            for job in queued:
                self._fail(job, failure)
        # NOT_204 applies to the stop-by-delete call only: the one that has a queued job.
        if self.break_ == "BREAK_DELETE_SAMPLES_200" or (self.break_ == "BREAK_STOP_NOT_204" and queued):
            return _reply(200)
        return _reply(204)

    def _start(self, who):
        for job in self.jobs.values():
            if job["acct"] == who and job["state"] in ("queued", "running"):
                return _reply(200, {"job_id": job["id"], "state": job["state"]})
        job_id = "j%04d" % self.next_job
        self.next_job += 1
        samples = self.accounts[who]["samples"]
        clips = {k: len(samples[k]) for k in KINDS}
        self.jobs[job_id] = {"id": job_id, "acct": who, "state": "queued", "failure": None,
                             "polls": 0, "clips": clips}
        return _reply(202, {"job_id": job_id, "state": "queued"})

    def _advance(self, job):
        if job["state"] in ("done", "failed") or self.break_ == "BREAK_NEVER_DONE":
            return
        job["polls"] += 1
        job["state"] = "running"
        if job["polls"] >= POLLS_TO_DONE:
            self._finish(job)

    def _finish(self, job):
        acct = self.accounts[job["acct"]]
        if self.break_ == "BREAK_JOB_FAILS":
            return self._fail(job, "training_error")
        if self.break_ == "BREAK_STOP_JOB_SURVIVES":
            counts = job["clips"]  # the delete never reached this job
        else:
            counts = {k: len(acct["samples"][k]) for k in KINDS}
        if any(counts[k] < MIN_CLIPS for k in KINDS):
            return self._fail(job, "too_few_samples")
        job["state"] = "done"
        acct["model"] = {"job": job["id"], "bytes": MODEL_BYTES, "samples": sum(counts.values())}

    @staticmethod
    def _fail(job, failure):
        job["state"], job["failure"] = "failed", failure

    def _job_for(self, who, job_id, breach):
        """The job when this account may see it. Another account's job and an unknown id are both None."""
        job = self.jobs.get(job_id)
        if job is None or (job["acct"] != who and self.break_ != breach):
            return None
        return job

    def _status(self, who, job_id):
        self.status_reads += 1
        if self.status_reads == 1 and self.break_ == "BREAK_JOB_UNAVAILABLE_ONCE":
            return _reply(503, UNAVAILABLE)  # the store error of TrainingRoutes.kt:162,199
        if self.status_reads == 1 and self.break_ == "BREAK_JOB_RATE_LIMITED_ONCE":
            return _reply(429, RATE_LIMITED, extra={"Retry-After": "1"})  # the read bucket of TrainingRoutes.kt:173
        if self.status_reads == 1 and self.break_ == "BREAK_JOB_DROP_ONCE":
            return None  # the connection closes with no answer: the client reads a dropped request
        job = self._job_for(who, job_id, "BREAK_REFUSAL_READS_JOB")
        if job is None:
            if self.break_ == "BREAK_REFUSAL_UNKNOWN_DIFFERS" and job_id not in self.jobs:
                return _reply(404, UNKNOWN_JOB)
            return _reply(404, JOB_NOT_FOUND)
        if job["acct"] == who:
            self._advance(job)
        body = {"job_id": job["id"], "state": job["state"]}
        if job["state"] == "failed":
            body["failure"] = job["failure"]
        return _reply(200, body)

    def _model(self, who, job_id):
        job = self._job_for(who, job_id, "BREAK_REFUSAL_READS_MODEL")
        if job is None:
            return _reply(404, JOB_NOT_FOUND)
        if job["state"] != "done":  # TrainingStore.kt:252: any non-done job is NotDone, before the model row
            return _reply(409, JOB_NOT_DONE)
        model = self.accounts[job["acct"]]["model"]
        if model is None or model["job"] != job["id"]:
            return _reply(404, JOB_NOT_FOUND)
        data = model["bytes"]
        sha, size = hashlib.sha256(data).hexdigest(), str(len(data))
        if self.break_ == "BREAK_MODEL_EMPTY":
            data, sha, size = b"", hashlib.sha256(b"").hexdigest(), "0"
        elif self.break_ == "BREAK_MODEL_SHA":
            sha = "0" * 64
        elif self.break_ == "BREAK_MODEL_SIZE":
            size = str(len(data) + 1)
        extra = {"X-Model-Sha256": sha, "X-Model-Size-Bytes": size,
                 "X-Model-Samples-Used": str(model["samples"])}
        return _reply(200, data, "application/octet-stream", extra)

    def _delete_model(self, who):
        if self._cleanup_refused(who):
            return _reply(503, UNAVAILABLE)
        if self.break_ != "BREAK_MODEL_SURVIVES":
            self.accounts[who]["model"] = None
        return _reply(204)
