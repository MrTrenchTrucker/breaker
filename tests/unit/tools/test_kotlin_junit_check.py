#!/usr/bin/env python3
"""Tests for tools/kotlin_junit_check.py -- fakes only.

Pins each rule of the named-list Kotlin JUnit check with fake XML and fake list
content. REPORT mode never fails on a skip or a list mismatch (it prints them as
notices); ENFORCE mode does. A real test failure or error fails in BOTH modes, as
the workflow step does today. The unit tier has no registry bijection, so this is
a UNIT test file, not a contract test (a new contract file would be orphaned).
"""

import importlib.util
import os
import shutil
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(HERE)))
CHECK_PATH = os.path.join(ROOT, "tools", "kotlin_junit_check.py")

spec = importlib.util.spec_from_file_location("kotlin_junit_check_under_test", CHECK_PATH)
kjc = importlib.util.module_from_spec(spec)
spec.loader.exec_module(kjc)


def _suite(name, tests, cases="", failures="0", errors="0", skipped="0"):
    return ('<?xml version="1.0" encoding="UTF-8"?>\n'
            '<testsuite name="%s" tests="%d" failures="%s" errors="%s" skipped="%s">'
            "%s</testsuite>\n" % (name, tests, failures, errors, skipped, cases))


def _case(cls, name, skipped=False):
    if skipped:
        return '<testcase classname="%s" name="%s"><skipped/></testcase>' % (cls, name)
    return '<testcase classname="%s" name="%s"/>' % (cls, name)


def _fake_xml(tmp, name, body):
    path = os.path.join(tmp, name)
    with open(path, "w") as fh:
        fh.write(body)
    return path


class ResolveModeTest(unittest.TestCase):
    def test_env_var_wins(self):
        self.assertEqual(kjc.resolve_mode(argv=[], env={"KOTLIN_JUNIT_MODE": "enforce"}),
                         "enforce")

    def test_argument_when_env_absent(self):
        self.assertEqual(kjc.resolve_mode(argv=["--mode=report"], env={}), "report")

    def test_falls_back_to_the_constant(self):
        self.assertEqual(kjc.resolve_mode(argv=[], env={}), kjc._DEFAULT_MODE)


class CleanTest(unittest.TestCase):
    def test_clean_list_is_green_in_both_modes(self):
        tmp = tempfile.mkdtemp()
        try:
            xml = [_fake_xml(tmp, "TEST-a.xml",
                             _suite("p.A", 1, cases=_case("p.A", "t1")))]
            for mode in ("report", "enforce"):
                code, reasons, notices = kjc.check(
                    None, mode, xml_files=xml,
                    expected_skips=[], kotlin_classes=["p.A"])
                self.assertEqual(code, 0, mode)
                self.assertEqual(reasons, [], mode)
                self.assertEqual(notices, [], mode)
        finally:
            shutil.rmtree(tmp)


class UnlistedSkipTest(unittest.TestCase):
    def test_unlisted_skip_is_a_notice_in_report_not_a_failure(self):
        tmp = tempfile.mkdtemp()
        try:
            xml = [_fake_xml(tmp, "TEST-a.xml", _suite(
                "p.A", 1, skipped="1", cases=_case("p.A", "t1", skipped=True)))]
            code, reasons, notices = kjc.check(
                None, "report", xml_files=xml,
                expected_skips=[], kotlin_classes=["p.A"])
            self.assertEqual(code, 0)
            self.assertEqual(reasons, [])
            self.assertTrue(any("unlisted skipped Kotlin test: p.A.t1" in n
                                for n in notices), notices)
        finally:
            shutil.rmtree(tmp)

    def test_unlisted_skip_fails_in_enforce(self):
        tmp = tempfile.mkdtemp()
        try:
            xml = [_fake_xml(tmp, "TEST-a.xml", _suite(
                "p.A", 1, skipped="1", cases=_case("p.A", "t1", skipped=True)))]
            code, reasons, _ = kjc.check(
                None, "enforce", xml_files=xml,
                expected_skips=[], kotlin_classes=["p.A"])
            self.assertEqual(code, 1)
            self.assertTrue(any("unlisted skipped Kotlin test: p.A.t1" in r
                                for r in reasons), reasons)
        finally:
            shutil.rmtree(tmp)

    def test_listed_skip_is_silent_in_both_modes(self):
        tmp = tempfile.mkdtemp()
        try:
            xml = [_fake_xml(tmp, "TEST-a.xml", _suite(
                "p.A", 1, skipped="1", cases=_case("p.A", "t1", skipped=True)))]
            for mode in ("report", "enforce"):
                code, reasons, notices = kjc.check(
                    None, mode, xml_files=xml,
                    expected_skips=["p.A.t1"], kotlin_classes=["p.A"])
                self.assertEqual(code, 0, mode)
                self.assertEqual(reasons, [], mode)
                self.assertEqual(notices, [], mode)
        finally:
            shutil.rmtree(tmp)


class ClassListTest(unittest.TestCase):
    def test_listed_class_that_did_not_run_fails_in_enforce(self):
        tmp = tempfile.mkdtemp()
        try:
            xml = [_fake_xml(tmp, "TEST-a.xml",
                             _suite("p.A", 1, cases=_case("p.A", "t1")))]
            code, reasons, _ = kjc.check(
                None, "enforce", xml_files=xml,
                expected_skips=[], kotlin_classes=["p.A", "p.Ghost"])
            self.assertEqual(code, 1)
            self.assertTrue(any("listed Kotlin class did not run: p.Ghost" in r
                                for r in reasons), reasons)
        finally:
            shutil.rmtree(tmp)

    def test_listed_class_that_did_not_run_is_a_notice_in_report(self):
        tmp = tempfile.mkdtemp()
        try:
            xml = [_fake_xml(tmp, "TEST-a.xml",
                             _suite("p.A", 1, cases=_case("p.A", "t1")))]
            code, reasons, notices = kjc.check(
                None, "report", xml_files=xml,
                expected_skips=[], kotlin_classes=["p.A", "p.Ghost"])
            self.assertEqual(code, 0)
            self.assertTrue(any("listed Kotlin class did not run: p.Ghost" in n
                                for n in notices), notices)
        finally:
            shutil.rmtree(tmp)

    def test_class_that_ran_but_is_not_listed_fails_in_enforce(self):
        tmp = tempfile.mkdtemp()
        try:
            xml = [_fake_xml(tmp, "TEST-a.xml",
                             _suite("p.A", 1, cases=_case("p.A", "t1")))]
            code, reasons, _ = kjc.check(
                None, "enforce", xml_files=xml,
                expected_skips=[], kotlin_classes=[])
            self.assertEqual(code, 1)
            self.assertTrue(any("Kotlin class ran but is not listed: p.A" in r
                                for r in reasons), reasons)
        finally:
            shutil.rmtree(tmp)

    def test_class_that_ran_but_is_not_listed_is_a_notice_in_report(self):
        tmp = tempfile.mkdtemp()
        try:
            xml = [_fake_xml(tmp, "TEST-a.xml",
                             _suite("p.A", 1, cases=_case("p.A", "t1")))]
            code, reasons, notices = kjc.check(
                None, "report", xml_files=xml,
                expected_skips=[], kotlin_classes=[])
            self.assertEqual(code, 0)
            self.assertTrue(any("Kotlin class ran but is not listed: p.A" in n
                                for n in notices), notices)
        finally:
            shutil.rmtree(tmp)


class PlanModeTest(unittest.TestCase):
    """The class list is compared both ways only in a full plan run. A targeted
    or none plan runs only the planned modules, so most listed classes
    legitimately did not run; the list is not compared, and the unlisted-skip
    check still applies in every plan mode."""

    def _xml_ran_pA(self, tmp):
        return [_fake_xml(tmp, "TEST-a.xml",
                          _suite("p.A", 1, cases=_case("p.A", "t1")))]

    def test_targeted_plan_does_not_compare_the_class_list(self):
        # p.Ghost is listed but did not run, and p.A ran but is not listed.
        # A targeted plan does not compare the class list, so this is green.
        tmp = tempfile.mkdtemp()
        try:
            code, reasons, _ = kjc.check(
                None, "enforce", xml_files=self._xml_ran_pA(tmp),
                expected_skips=[], kotlin_classes=["p.Ghost"],
                plan_mode="targeted")
            self.assertEqual(code, 0, reasons)
            self.assertEqual(reasons, [])
        finally:
            shutil.rmtree(tmp)

    def test_control_full_plan_flags_both_directions(self):
        # The same input in a full plan run is RED both ways: p.Ghost did not
        # run and p.A ran but is not listed. The control proves the targeted
        # green above comes from the plan mode, not from a loose check.
        tmp = tempfile.mkdtemp()
        try:
            code, reasons, _ = kjc.check(
                None, "enforce", xml_files=self._xml_ran_pA(tmp),
                expected_skips=[], kotlin_classes=["p.Ghost"],
                plan_mode="full")
            self.assertEqual(code, 1)
            self.assertTrue(any("listed Kotlin class did not run: p.Ghost" in r
                                for r in reasons), reasons)
            self.assertTrue(any("Kotlin class ran but is not listed: p.A" in r
                                for r in reasons), reasons)
        finally:
            shutil.rmtree(tmp)

    def test_none_plan_does_not_compare_the_class_list(self):
        tmp = tempfile.mkdtemp()
        try:
            code, reasons, _ = kjc.check(
                None, "enforce", xml_files=self._xml_ran_pA(tmp),
                expected_skips=[], kotlin_classes=["p.Ghost"],
                plan_mode="none")
            self.assertEqual(code, 0, reasons)
        finally:
            shutil.rmtree(tmp)

    def test_unlisted_skip_is_checked_in_every_plan_mode(self):
        # The skip allowlist applies in every plan mode: an unlisted skip is a
        # RED reason even when the class list is not compared.
        tmp = tempfile.mkdtemp()
        try:
            xml = [_fake_xml(tmp, "TEST-a.xml", _suite(
                "p.A", 1, skipped="1", cases=_case("p.A", "t1", skipped=True)))]
            for plan_mode in ("targeted", "none", "full"):
                code, reasons, _ = kjc.check(
                    None, "enforce", xml_files=xml, expected_skips=[],
                    kotlin_classes=["p.A"], plan_mode=plan_mode)
                self.assertEqual(code, 1, plan_mode)
                self.assertTrue(any("unlisted skipped Kotlin test: p.A.t1" in r
                                    for r in reasons), (plan_mode, reasons))
        finally:
            shutil.rmtree(tmp)


class RealFailureTest(unittest.TestCase):
    def test_failure_fails_in_both_modes(self):
        tmp = tempfile.mkdtemp()
        try:
            xml = [_fake_xml(tmp, "TEST-a.xml", _suite(
                "p.A", 1, failures="1",
                cases='<testcase classname="p.A" name="t1"><failure/></testcase>'))]
            for mode in ("report", "enforce"):
                code, reasons, _ = kjc.check(
                    None, mode, xml_files=xml,
                    expected_skips=[], kotlin_classes=["p.A"])
                self.assertEqual(code, 1, mode)
                self.assertTrue(any("failure" in r for r in reasons), (mode, reasons))
        finally:
            shutil.rmtree(tmp)

    def test_error_fails_in_both_modes(self):
        tmp = tempfile.mkdtemp()
        try:
            xml = [_fake_xml(tmp, "TEST-a.xml", _suite(
                "p.A", 1, errors="1",
                cases='<testcase classname="p.A" name="t1"><error/></testcase>'))]
            for mode in ("report", "enforce"):
                code, reasons, _ = kjc.check(
                    None, mode, xml_files=xml,
                    expected_skips=[], kotlin_classes=["p.A"])
                self.assertEqual(code, 1, mode)
                self.assertTrue(any("error" in r for r in reasons), (mode, reasons))
        finally:
            shutil.rmtree(tmp)

    def test_zero_tests_fails_in_both_modes(self):
        tmp = tempfile.mkdtemp()
        try:
            xml = [_fake_xml(tmp, "TEST-a.xml", _suite("p.A", 0))]
            for mode in ("report", "enforce"):
                code, reasons, _ = kjc.check(
                    None, mode, xml_files=xml,
                    expected_skips=[], kotlin_classes=[])
                self.assertEqual(code, 1, mode)
                self.assertTrue(any("0 tests ran" in r for r in reasons), reasons)
        finally:
            shutil.rmtree(tmp)


class StaleListedSkipTest(unittest.TestCase):
    def test_listed_skip_that_no_longer_skips_is_a_notice_only(self):
        # p.A runs and passes (no skip); the allowlist still names p.A.t1 as a
        # skip and p.A is in the class list, so the entry is a stale Kotlin skip.
        tmp = tempfile.mkdtemp()
        try:
            xml = [_fake_xml(tmp, "TEST-a.xml",
                             _suite("p.A", 1, cases=_case("p.A", "t1")))]
            for mode in ("report", "enforce"):
                code, reasons, notices = kjc.check(
                    None, mode, xml_files=xml,
                    expected_skips=["p.A.t1"], kotlin_classes=["p.A"])
                self.assertEqual(code, 0, mode)
                self.assertEqual(reasons, [], mode)
                self.assertTrue(any("listed skip no longer skips: p.A.t1" in n
                                    for n in notices), (mode, notices))
        finally:
            shutil.rmtree(tmp)


class ReadListTest(unittest.TestCase):
    def test_comments_and_blanks_are_stripped(self):
        tmp = tempfile.mkdtemp()
        try:
            path = os.path.join(tmp, "list.txt")
            with open(path, "w") as fh:
                fh.write("# header\n\nreal.id  # trailing reason\nsecond.id\n")
            self.assertEqual(kjc.read_list(path), ["real.id", "second.id"])
        finally:
            shutil.rmtree(tmp)

    def test_missing_file_is_empty(self):
        self.assertEqual(kjc.read_list("/nonexistent/expected_skips.txt"), [])


if __name__ == "__main__":
    unittest.main()