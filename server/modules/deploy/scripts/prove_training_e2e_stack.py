#!/usr/bin/env python3
"""Proof script for the training stack: prove_training_e2e_stack.py BASE_URL [options].

Options: [--interval SECONDS=5] [--timeout SECONDS=900] [--selftest].
The proof account tokens come only from PROVE_USER_TOKEN and PROVE_OTHER_TOKEN.
Prints one line per check, in this order: upload, start-poll, model, refusal, stop-by-delete
(PASS name, or FAIL name: reason). Then RESULT PASS, RESULT FAIL or RESULT INCOMPLETE (a check
that is neither PASS nor FAIL). Exit 0 only on RESULT PASS, 1 on RESULT FAIL, 2 on RESULT
INCOMPLETE or a usage error. Standard library only. Never prints a token, a sample byte, a model
byte or a response body.
"""

import argparse
import contextlib
import io
import os
import sys

import prove_training_stack_lib as lib

SELFTEST_INTERVAL = 0.01
SELFTEST_TIMEOUT = 2.0
PLAN = (
    ("upload", lib.check_upload, None),
    ("start-poll", lib.check_start_poll, "upload"),
    ("model", lib.check_model, "start-poll"),
    ("refusal", lib.check_refusal, "start-poll"),
    ("stop-by-delete", lib.check_stop_by_delete, "start-poll"),
)


def _parse(argv):
    p = argparse.ArgumentParser(prog="prove_training_e2e_stack.py")
    p.add_argument("base", nargs="?")
    p.add_argument("--interval", type=float, default=5.0)
    p.add_argument("--timeout", type=float, default=900.0)
    p.add_argument("--selftest", action="store_true")
    args = p.parse_args(argv)
    if args.selftest:
        return args
    if not args.base or not args.base.startswith(("http://", "https://")):
        p.error("a base URL starting with http:// or https:// is required unless --selftest")
    if not (args.interval > 0 and args.timeout > 0):
        p.error("--interval and --timeout must be above zero")
    return args


def _guarded(fn, net, ctx):
    try:
        return fn(net, ctx)
    except lib.RequestFailed:
        return "FAIL", "the request failed"
    except Exception:  # a check that cannot run still ends in a FAIL line, never a traceback
        return "FAIL", "internal error"


def run(net, ctx):
    """Run the checks in order, print their lines, and return the status of each one."""
    results, blame = {}, {}
    for name, fn, dep in PLAN:
        if dep is not None and results[dep] == "FAIL":
            blame[name] = blame[dep]
            status, reason = "FAIL", "not run: %s failed" % blame[name]
        else:
            blame[name] = name
            status, reason = _guarded(fn, net, ctx)
        lib.emit(name, status, reason)
        results[name] = status
    return results


def finish(statuses):
    """Print the one RESULT line and return the exit code: FAIL if any status is FAIL, PASS only when
    every status is PASS, and INCOMPLETE (exit 2) for any other status or for no statuses at all."""
    statuses = list(statuses)
    if "FAIL" in statuses:
        word, code = "FAIL", 1
    elif statuses and all(s == "PASS" for s in statuses):
        word, code = "PASS", 0
    else:
        word, code = "INCOMPLETE", 2
    print("RESULT " + word)
    return code


def _ctx(user, other, interval, timeout):
    return {"user": user, "other": other, "interval": interval, "timeout": timeout}


def _tokens():
    """The proof tokens from the environment, and a gate reason for each missing or repeated one."""
    user = os.environ.get("PROVE_USER_TOKEN", "").strip()
    other = os.environ.get("PROVE_OTHER_TOKEN", "").strip()
    gates = []
    for name, value in (("PROVE_USER_TOKEN", user), ("PROVE_OTHER_TOKEN", other)):
        if not value:
            gates.append("%s is not set" % name)
    if user and user == other:
        gates.append("PROVE_OTHER_TOKEN is the same as PROVE_USER_TOKEN")
    return user, other, gates


def selftest():
    """Run the checks on the clean in-process model, then on each planted failure. Each must be caught."""
    net = lib.SelfNet()
    clean = run(net, _ctx(net.user, net.other, SELFTEST_INTERVAL, SELFTEST_TIMEOUT))
    ok = all(status == "PASS" for status in clean.values())
    for plant in lib.PLANTS:
        model = lib.SelfNet(plant)
        with contextlib.redirect_stdout(io.StringIO()):
            planted = run(model, _ctx(model.user, model.other, SELFTEST_INTERVAL, SELFTEST_TIMEOUT))
        caught = "FAIL" in planted.values()
        lib.emit("selftest-" + plant, "PASS" if caught else "FAIL", "caught" if caught else "not caught")
        ok = ok and caught
    return finish(["PASS" if ok else "FAIL"])


def main(argv):
    args = _parse(argv)
    if args.selftest:
        return selftest()
    user, other, gates = _tokens()
    if gates:
        for reason in gates:
            lib.emit("gate-token", "FAIL", reason)
        return finish(["FAIL"])
    net = lib.Net(args.base)
    ctx = _ctx(user, other, args.interval, args.timeout)
    results = run(net, ctx)
    ok, statuses = lib.cleanup(net, ctx)
    if ok:
        print("cleanup: ok")
    else:
        clauses = ["cleanup: the %s could not be deleted: status %d" % (name, statuses[name])
                   for name in ("samples", "model") if statuses[name] != 204]
        print("; ".join(clauses))
    return finish(results.values())


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
