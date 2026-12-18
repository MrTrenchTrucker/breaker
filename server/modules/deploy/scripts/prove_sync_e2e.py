#!/usr/bin/env python3
"""End-to-end proof of the sync flow against a sync-api base URL (standard library only).

Usage: prove_sync_e2e.py BASE_URL --crypto-helper PATH [--node PATH=node] [--username NAME=probe]
       [--vectors PATH] [--allow-skip N]... [--selftest]

Prints one PASS, FAIL or SKIP line per check in the set order, then a NOTE line and
one RESULT line. Exit 0 on RESULT PASS or RESULT PASS WITH SKIP, 2 on RESULT INCOMPLETE,
1 on RESULT FAIL (a FAIL always wins). The password comes from PROVE_ACCOUNT_PASSWORD and
is never printed. Key derivation runs in the Node helper given by --crypto-helper; the
helper must reproduce the crypto vectors and Node must be 20.19 or newer, both before any
request. --selftest runs the same checks against an in-process fake server on loopback.
"""

import argparse
import secrets
import subprocess
import sys
from pathlib import Path

import prove_account_lib as lib
import prove_sync_lib as sl
from prove_sync_checks import run_checks


def vectors_default():
    return str(Path(__file__).resolve().parents[4]
               / "shared/modules/api-contracts/examples/crypto_vectors.json")


def tests_dir():
    return str(Path(__file__).resolve().parents[4] / "tests" / "unit" / "server" / "deploy")


def node_gate(node):
    """A reason when Node is missing or older than the minimum; empty when it is fine."""
    try:
        ver = subprocess.run([node, "--version"], capture_output=True, text=True, timeout=30,
                             stdin=subprocess.DEVNULL).stdout.strip()
    except (OSError, subprocess.SubprocessError):
        return "cannot run node"
    try:
        nums = tuple(int(x) for x in ver.lstrip("v").split(".")[:2])
    except ValueError:
        nums = (0, 0)
    if nums < lib.NODE_MIN:
        return "node is older than the minimum"
    return ""


def vectors_gate(helper, vectors):
    """A reason when the helper does not reproduce the crypto vectors; empty when it does."""
    try:
        proof = subprocess.run([helper, "--vectors", vectors], capture_output=True, text=True,
                               timeout=120, stdin=subprocess.DEVNULL)
    except (OSError, subprocess.SubprocessError):
        return "the crypto helper cannot run"
    if proof.returncode != 0 or "FAIL" in (proof.stdout + proof.stderr):
        return "the helper does not reproduce the vectors"
    return ""


def gate_reason(args):
    """The gate that stops the run before any request, when one does; empty when all pass."""
    if not args.crypto_helper:
        return "no --crypto-helper given"
    reason = node_gate(args.node)
    if reason:
        return reason
    return vectors_gate(args.crypto_helper, args.vectors or vectors_default())


def refuse(reason):
    print("FAIL setup: " + reason)
    print(sl.NOTE_LINE)
    print("RESULT FAIL")
    return 1


def execute(session, allow_skip):
    tally = sl.Tally()
    reason = sl.setup(session)
    if reason:
        tally.setup_failed(reason)
    else:
        run_checks(session, tally)
    return tally.finish(allow_skip)


def selftest(helper, vectors=None, break_check=None, **knobs):
    """The checks over real HTTP against FakeSyncServer on 127.0.0.1; no other network."""
    if not helper:
        return refuse("no --crypto-helper given")
    reason = vectors_gate(helper, vectors or vectors_default())
    if reason:
        return refuse(reason)
    fake_dir = tests_dir()
    if fake_dir not in sys.path:
        sys.path.insert(0, fake_dir)
    from sync_fake import FakeSyncServer
    from sync_fake_core import KDF_PARAMS, PROBE_SALT_B64
    password = lib.PASSWORD.strip() or secrets.token_hex(12)
    derived = lib.kdf(helper, password, lib.from_b64(PROBE_SALT_B64), dict(KDF_PARAMS))
    fake = FakeSyncServer(break_check=break_check,
                          probe_verifier=lib.to_b64(derived["verifier_hex"]), **knobs)
    base = fake.start()
    try:
        session = sl.Session(base, helper, "probe", password)
        return execute(session, [])
    finally:
        fake.stop()


def parse_args(argv):
    parser = argparse.ArgumentParser(
        prog="prove_sync_e2e.py",
        description="End-to-end sync-flow proof against a sync-api base URL.")
    parser.add_argument("base_url", nargs="?", default=None)
    parser.add_argument("--crypto-helper", default=None)
    parser.add_argument("--node", default="node")
    parser.add_argument("--username", default="probe")
    parser.add_argument("--vectors", default=None)
    parser.add_argument("--allow-skip", type=int, action="append", default=[], metavar="N")
    parser.add_argument("--selftest", action="store_true")
    return parser.parse_args(argv)


def run(argv):
    args = parse_args(argv)
    if args.selftest:
        return selftest(args.crypto_helper, args.vectors)
    reason = gate_reason(args)
    if reason:
        return refuse(reason)
    password, reason = sl.clean_password(lib.PASSWORD)
    if reason:
        return refuse(reason)
    reason = sl.clean_username(args.username)
    if reason:
        return refuse(reason)
    reason = sl.clean_base(args.base_url)
    if reason:
        return refuse(reason)
    session = sl.Session(args.base_url, args.crypto_helper, args.username, password)
    return execute(session, args.allow_skip)


def main(argv=None):
    try:
        return run(sys.argv[1:] if argv is None else argv)
    except sl.Stop as stop:
        print("FAIL run: " + stop.reason)
        print(sl.NOTE_LINE)
        print("RESULT FAIL")
        return 1
    except Exception as exc:
        print("FAIL run: unexpected error " + type(exc).__name__)
        print(sl.NOTE_LINE)
        print("RESULT FAIL")
        return 1


if __name__ == "__main__":
    sys.exit(main())
