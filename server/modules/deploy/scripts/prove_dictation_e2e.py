#!/usr/bin/env python3
"""Proof script for the dictation flow: prove_dictation_e2e.py <base-url> [options].

Options: [--username NAME=probe] [--timeout SECONDS=120] [--interval SECONDS=2]
[--crypto-helper PATH] [--node PATH=node] [--allow-account-reset] [--selftest] [--vectors PATH].
Prints one line per check in this order: agent-submit, job-poll, result-text, sealed-copy-opened,
wrong-token-refused (PASS, FAIL name: reason, or SKIP name: reason). Then NOTE lines, a SKIPPED
line when a check skipped, and RESULT PASS or RESULT FAIL. Exit 0 only on RESULT PASS.
The password comes only from PROVE_ACCOUNT_PASSWORD. Operator notes: the poll interval is 2 s and
the default timeout 120 s, because the server code sets none; the agent token expires after 1 h
and is revoked at the end of the run; each run leaves one unconverted pending-sealed copy (cap 100
per account, cleared by a reset or a key store); a keyed account needs --allow-account-reset.
Standard library only; the crypto runs in the Node helper. Never prints a password, token, key,
sealed text or result text.
"""

import argparse
import datetime
import json
import secrets
import subprocess
import sys
import uuid
from pathlib import Path

import prove_account_lib as lib
import prove_dictation_lib as dl

VECTOR_REL = "shared/modules/api-contracts/examples/sealed_copy_vector.json"
POLL_PREFIX = b'{"status":"done","result":'
WRAP = lib.to_b64("00" * 60)
PUB = lib.to_b64("00" * 32)


def _j(obj):
    return json.dumps(obj).encode()


class SelfNet:
    """The in-process model for --selftest: the same routes, no socket. Serves one vector row: the
    poll answers the agent result, the owner gets the sealed copy."""

    def __init__(self, helper, password, sealed_b64, agent_result_utf8):
        self.sealed_b64, self.result = sealed_b64, agent_result_utf8.encode()
        self.salt = secrets.token_bytes(16)
        self.verifier = lib.to_b64(lib.kdf(helper, password, self.salt.hex())["verifier_hex"])
        self.user, self.agent = secrets.token_urlsafe(32), None
        self.rows, self.copies = [], []

    def request(self, method, path, token=None, body=None, content_type=None):
        body = body if isinstance(body, dict) else {}
        if method == "POST" and path == "/v1/auth/salt":
            return 200, _j({"salt": lib.to_b64(self.salt.hex()), "kdf_params": lib.KDF_PARAMS,
                            "kdf_version": lib.KDF_VERSION})
        if method == "POST" and path == "/v1/auth/login":
            if body.get("auth_verifier") != self.verifier:
                return 401, _j({"error": "unauthorized"})
            return 200, _j({"token": self.user, "role": "admin", "wrapped_dek": WRAP,
                            "wrapped_box_privkey": WRAP, "box_pubkey": PUB, "key_version": 1})
        if method == "POST" and path == "/v1/admin/agent-tokens" and token == self.user:
            self.agent = secrets.token_urlsafe(32)
            row = {"id": len(self.rows) + 1, **{k: body.get(k) for k in ("name", "owner_username", "scope", "expires_at")}}
            self.rows.append(row)
            return 201, _j(dict(row, token=self.agent))
        if method == "GET" and path == "/v1/admin/agent-tokens" and token == self.user:
            return 200, _j(self.rows)
        if method == "DELETE" and path.startswith("/v1/admin/agent-tokens/") and token == self.user:
            self.rows = [r for r in self.rows if path != "/v1/admin/agent-tokens/%s" % r["id"]]
            return 204, b""
        if method == "GET" and path == "/v1/sync/pending-sealed" and token == self.user:
            return 200, _j(self.copies)
        if method == "POST" and path == "/v1/audio/transcriptions":
            if self.agent is None or token != self.agent:
                return 401, _j({"error": "unauthorized"})
            return 202, _j({"job_id": "1", "status": "queued"})
        if method == "GET" and path == "/v1/jobs/1":
            if self.agent is None or token != self.agent:
                return 401, _j({"error": "unauthorized"})
            if not self.copies:
                self.copies.append({"id": str(uuid.uuid4()), "sealed_box": self.sealed_b64,
                                    "created_at": datetime.datetime.now(datetime.timezone.utc).strftime(dl.STAMP)})
            return 200, POLL_PREFIX + self.result + b"}"
        return 404, _j({"error": "not_found"})


def _default_vectors():
    """The shared vector file under the repo root; None when this script is too shallow to have one."""
    try:
        return str(Path(__file__).resolve().parents[4] / VECTOR_REL)
    except IndexError:
        return None


def _parse(argv):
    p = argparse.ArgumentParser(prog="prove_dictation_e2e.py")
    p.add_argument("base", nargs="?")
    p.add_argument("--username", default="probe")
    p.add_argument("--timeout", type=float, default=120.0)
    p.add_argument("--interval", type=float, default=2.0)
    p.add_argument("--crypto-helper")
    p.add_argument("--node", default="node")
    p.add_argument("--allow-account-reset", action="store_true",
                   help="reset a keyed account's keys first; the account must not be the only admin")
    p.add_argument("--selftest", action="store_true")
    p.add_argument("--vectors", default=None)
    args = p.parse_args(argv)
    if not args.selftest and not args.base:
        p.error("a base URL is required unless --selftest")
    return args


def _node_reason(node):
    """Empty when node runs and is 20.19 or newer; otherwise the reason for gate-node."""
    try:
        ver = subprocess.run([node, "--version"], capture_output=True, text=True, timeout=30).stdout.strip()
    except (OSError, subprocess.SubprocessError):
        return "cannot run node"
    try:
        nums = tuple(int(x) for x in ver.lstrip("v").split(".")[:2])
    except ValueError:
        nums = (0, 0)
    if nums < lib.NODE_MIN:
        return "%s is older than %d.%d" % (ver, lib.NODE_MIN[0], lib.NODE_MIN[1])
    return ""


def _vector_row(path):
    with open(path, encoding="utf-8") as fh:
        return json.load(fh)["rows"][0]


def _guarded(fn, net, ctx):
    try:
        return fn(net, ctx)
    except dl.RequestFailed:
        return "FAIL", "request failed"
    except Exception:  # a check that cannot run still ends in a FAIL line, never a traceback
        return "FAIL", "internal error"


def _cleanup(net, ctx):
    """Revoke the minted agent token. Returns its NOTE line, or None when no token was minted."""
    name = ctx.get("minted_name")
    if not name:
        return None
    try:
        code, rows = dl.get_json(net, "/v1/admin/agent-tokens", ctx["user_token"])
        ids = []
        if code == 200 and isinstance(rows, list):
            ids = [r.get("id") for r in rows if isinstance(r, dict) and r.get("name") == name]
        if ids:
            code, _ = net.request("DELETE", "/v1/admin/agent-tokens/%s" % ids[0], token=ctx["user_token"])
            if code == 204:
                return "NOTE agent-token-revoked"
    except dl.RequestFailed:
        pass
    return "NOTE agent-token-expires"


def run(net, ctx):
    """Run the five checks in order, print their lines, and return the exit code."""
    results, blame = {}, {}

    def go(name, fn, dep=None):
        if dep is not None and results[dep] == "FAIL":
            blame[name] = blame[dep]
            status, reason = "FAIL", "not run: %s failed" % blame[name]
        else:
            blame[name] = name
            status, reason = _guarded(fn, net, ctx)
        dl.emit(name, status, reason)
        results[name] = status

    go("agent-submit", dl.check_agent_submit)
    go("job-poll", dl.check_job_poll, "agent-submit")
    go("result-text", dl.check_result_text, "job-poll")
    go("sealed-copy-opened", dl.check_sealed_copy_opened, "result-text")
    go("wrong-token-refused", dl.check_wrong_token_refused)
    note = _cleanup(net, ctx)
    if note:
        print(note)
    skipped = [n for n in dl.CHECKS if results[n] == "SKIP"]
    if skipped:
        print("SKIPPED " + " ".join(skipped))
    ok = (results["agent-submit"] == "PASS" and results["wrong-token-refused"] == "PASS"
          and "FAIL" not in results.values())
    print("RESULT " + ("PASS" if ok else "FAIL"))
    return 0 if ok else 1


def main(argv):
    args = _parse(argv)
    reason = _node_reason(args.node)
    if reason:
        dl.emit("gate-node", "FAIL", reason)
        print("RESULT FAIL")
        return 1
    if not args.crypto_helper:
        dl.emit("gate-helper", "FAIL", "no --crypto-helper given")
        print("RESULT FAIL")
        return 1
    password = lib.PASSWORD or (secrets.token_urlsafe(16) if args.selftest else "")
    ctx = {"helper": args.crypto_helper, "password": password, "username": args.username,
           "owner_priv": None, "allow_reset": args.allow_account_reset,
           "interval": args.interval, "timeout": args.timeout}
    if args.selftest:
        vectors = args.vectors
        if vectors is None:
            vectors = _default_vectors()
            if vectors is None or not Path(vectors).is_file():
                dl.emit("gate-vectors", "FAIL", "no --vectors given and the default file is not found")
                print("RESULT FAIL")
                return 1
        try:
            row = _vector_row(vectors)
            sealed, result = row["sealed_b64"], row["agent_result_utf8"]
            owner = bytes.fromhex(row["recipient_private_hex"])
        except (OSError, ValueError, KeyError, IndexError):
            dl.emit("selftest-vectors", "FAIL", "cannot read the vector file")
            print("RESULT FAIL")
            return 1
        net = SelfNet(args.crypto_helper, password, sealed, result)
        ctx["owner_priv"] = owner
    else:
        net = dl.Net(args.base)
    return run(net, ctx)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
