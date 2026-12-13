#!/usr/bin/env python3
"""kotlin_junit_check.py — the named-list check for the Kotlin JUnit XML.

Reads the TEST-*.xml files Gradle writes, the per-testcase <skipped> children and
the testsuite names, and the two named lists (tools/expected_skips.txt and
tools/kotlin_test_classes.txt). checks.yml's "Kotlin tests ran and passed" step
calls this; tools/gate.py step_junit imports MODE from here so both sides share
one mode source.

MODE is "report" or "enforce", read from the KOTLIN_JUNIT_MODE env var, a
--mode=<report|enforce> argument, or the _DEFAULT_MODE constant below (enforce).

  report  — print every skipped test id and every list mismatch; never fail on
            them. Real test failures and errors still fail.
  enforce — an unlisted skip, a listed class that did not run, or a class that
            ran but is not listed is a RED reason.

Real failures and errors fail in BOTH modes, as the step does today. Stdlib
only; runs on Python 3.12.
"""

import glob
import os
import sys
import xml.etree.ElementTree as ET

# The one mode constant.
_DEFAULT_MODE = "enforce"
_VALID_MODES = ("report", "enforce")


def resolve_mode(argv=None, env=None):
    """MODE from the env var, then --mode=..., then the _DEFAULT_MODE constant."""
    env = os.environ if env is None else env
    argv = sys.argv if argv is None else argv
    val = env.get("KOTLIN_JUNIT_MODE")
    if val in _VALID_MODES:
        return val
    for arg in argv:
        if arg.startswith("--mode="):
            cand = arg.split("=", 1)[1]
            if cand in _VALID_MODES:
                return cand
    return _DEFAULT_MODE


# Module constant so gate.py can import the one mode source.
MODE = resolve_mode()


def read_list(path):
    """One entry per non-blank line; a trailing '#' comment is stripped."""
    entries = []
    if not os.path.exists(path):
        return entries
    with open(path, encoding="utf-8") as handle:
        for line in handle:
            line = line.split("#", 1)[0].strip()
            if line:
                entries.append(line)
    return entries


def parse_xml(files):
    """Walk TEST-*.xml paths.

    Returns (total, failures, errors, ran_classes, skipped_ids):
      ran_classes  — set of testsuite name attributes with tests > 0
      skipped_ids  — "classname.name" for every testcase with a <skipped> child
    """
    total = failures = errors = 0
    ran_classes = set()
    skipped_ids = []
    for path in files:
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError:
            continue
        for suite in root.iter("testsuite"):
            try:
                t = int(suite.get("tests", "0") or 0)
                f = int(suite.get("failures", "0") or 0)
                e = int(suite.get("errors", "0") or 0)
            except ValueError:
                continue
            total += t
            failures += f
            errors += e
            name = suite.get("name", "")
            if t > 0 and name:
                ran_classes.add(name)
            for case in suite.iter("testcase"):
                if case.find("skipped") is not None:
                    cls = case.get("classname", "")
                    nm = case.get("name", "")
                    if cls and nm:
                        skipped_ids.append("%s.%s" % (cls, nm))
                    elif nm:
                        skipped_ids.append(nm)
    return total, failures, errors, ran_classes, skipped_ids


def check(root, mode, xml_files=None, expected_skips=None, kotlin_classes=None,
          plan_mode="full"):
    """The whole check. Returns (exit_code, reasons, notices).

    failures/errors always fail. Skips and list mismatches fail only in enforce;
    in report they are returned as notices (printed, never a RED). A listed skip
    that no longer skips is always a notice, never a failure.

    plan_mode is the Gradle plan mode (full | targeted | none), passed in from the
    workflow step's MODE env. The class list is checked both ways only in a full
    plan run: a targeted or none plan runs only the planned modules, so most listed
    classes legitimately did not run and checking the list would fail almost every
    PR. The unlisted-skip check applies in every plan mode.
    """
    if xml_files is None:
        xml_files = glob.glob(os.path.join(
            root, "android", "**", "build", "test-results", "**", "TEST-*.xml"),
            recursive=True)
    if expected_skips is None:
        expected_skips = read_list(os.path.join(root, "tools", "expected_skips.txt"))
    if kotlin_classes is None:
        kotlin_classes = read_list(os.path.join(root, "tools", "kotlin_test_classes.txt"))

    total, failures, errors, ran_classes, skipped_ids = parse_xml(xml_files)
    reasons = []
    notices = []

    # today's checks — these fail in BOTH modes
    if total == 0:
        reasons.append("no Kotlin JUnit XML: 0 tests ran")
    if failures:
        reasons.append("%d Kotlin test failure(s)" % failures)
    if errors:
        reasons.append("%d Kotlin test error(s)" % errors)

    allowed = set(expected_skips)
    listed_classes = set(kotlin_classes)
    ran = set(skipped_ids)

    # skip allowlist: an unlisted skip is a mismatch, in every plan mode
    unlisted = [s for s in skipped_ids if s not in allowed]
    # a listed Kotlin skip that no longer skips: notice only. Only ids whose class
    # is in the Kotlin class list can be Kotlin skips; Python ids are gate.py's
    # step_unit concern and are never treated as Kotlin skips here.
    listed_stale = [a for a in allowed
                    if a.rsplit(".", 1)[0] in listed_classes and a not in ran]

    # class list, both ways — only in a full plan run (see the docstring)
    if plan_mode == "full":
        listed_not_run = sorted(listed_classes - ran_classes)
        ran_not_listed = sorted(ran_classes - listed_classes)
    else:
        listed_not_run = []
        ran_not_listed = []

    def _mismatch(msg):
        if mode == "enforce":
            reasons.append(msg)
        else:
            notices.append(msg)

    for s in unlisted:
        _mismatch("unlisted skipped Kotlin test: %s" % s)
    for c in listed_not_run:
        _mismatch("listed Kotlin class did not run: %s" % c)
    for c in ran_not_listed:
        _mismatch("Kotlin class ran but is not listed: %s" % c)
    for a in listed_stale:
        notices.append("listed skip no longer skips: %s" % a)

    return (1 if reasons else 0), reasons, notices


def main(argv=None):
    argv = sys.argv[1:] if argv is None else argv
    mode = resolve_mode(argv)
    root = None
    plan_mode = "full"
    for arg in argv:
        if arg.startswith("--root="):
            root = arg.split("=", 1)[1]
        elif arg.startswith("--plan-mode="):
            plan_mode = arg.split("=", 1)[1]
    if root is None:
        root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    code, reasons, notices = check(root, mode, plan_mode=plan_mode)
    for line in notices:
        print("notice: %s" % line)
    for line in reasons:
        print("RED: %s" % line)
    if reasons:
        print("KOTLIN JUNIT: RED — " + "; ".join(reasons))
        return 1
    print("KOTLIN JUNIT: GREEN (%s mode, %d list mismatch(es) not enforced)"
          % (mode, len(notices)))
    return 0


if __name__ == "__main__":
    sys.exit(main())