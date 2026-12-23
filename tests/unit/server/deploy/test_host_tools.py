"""install.sh and update.sh look for openssl and Java before anything starts.

The host build runs on Java 25 or newer and a late step of a run needs
openssl; a host without one of them is refused in one plain sentence before
the pull. The real scripts run through the stub PATH of test_install.py and
test_update.py; no Java and no container is started.

Run: python3 -m pytest tests/unit/server/deploy/test_host_tools.py
"""
import os
import subprocess
import unittest

import test_install
import test_update

COMMON = test_install.SCRIPTS / "deploy-common.sh"
JAVA_LINE = ("deploy: Java 25 or newer is missing (JAVA_HOME, else java on PATH); "
             "the host build needs it\n")
OPENSSL_LINE = "deploy: required tool missing: openssl\n"


def java(folder, first_line, code=0):
    """A java in FOLDER that prints FIRST_LINE as `java -version` does, on stderr."""
    folder.mkdir(parents=True, exist_ok=True)
    path = folder / "java"
    path.write_text("#!/bin/sh\ncat >&2 <<'EOF'\n%s\nOpenJDK Runtime Environment\nEOF\nexit %d\n"
                    % (first_line, code), encoding="utf-8")
    os.chmod(str(path), 0o755)


class PreflightBase:

    def setUp(self):
        self.base = self.fixture()
        self.base.setUp()
        self.addCleanup(self.base.tearDown)

    def refused(self, sentence, **extra):
        r = self.go(**extra)
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertEqual(r.stderr, sentence)
        log = self.base.log_text()
        for word in ("clone", "docker", "gradlew"):
            self.assertNotIn(word, log)
        self.assertFalse(self.base.staging.exists())

    def test_a_host_without_openssl_is_refused_before_the_pull(self):
        os.remove(str(self.base.bin / "openssl"))
        self.refused(OPENSSL_LINE)

    def test_a_host_without_java_is_refused_before_the_pull(self):
        os.remove(str(self.base.bin / "java"))
        self.refused(JAVA_LINE)

    def test_an_older_java_is_refused_before_the_pull(self):
        java(self.base.bin, 'openjdk version "21.0.4"')
        self.refused(JAVA_LINE)

    def test_the_java_of_java_home_is_the_one_that_counts(self):
        # The build takes JAVA_HOME before PATH, so the check does too.
        home = self.base.tmp / "jdk"
        java(home / "bin", 'openjdk version "21.0.4"')
        self.refused(JAVA_LINE, JAVA_HOME=str(home))
        self.refused(JAVA_LINE, JAVA_HOME=str(self.base.tmp / "absent"))
        java(home / "bin", 'openjdk version "25.0.1"')
        os.remove(str(self.base.bin / "java"))
        r = self.go(JAVA_HOME=str(home))
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("gradlew", self.base.log_text())


class InstallPreflightTest(PreflightBase, unittest.TestCase):

    def fixture(self):
        return test_install.InstallTest("run_default")

    def go(self, **extra):
        return self.base.run_default(extra=extra)


class UpdatePreflightTest(PreflightBase, unittest.TestCase):

    def fixture(self):
        return test_update.UpdateTest("run_ok")

    def go(self, **extra):
        self.base.log.write_text("", encoding="utf-8")
        return self.base.run_ok(env_extra=extra)


class JavaVersionTest(unittest.TestCase):
    """deploy_java_ok alone, for each form of the version line."""

    def setUp(self):
        self.base = test_install.InstallTest("run_default")
        self.base.setUp()
        self.addCleanup(self.base.tearDown)

    def ok(self):
        r = subprocess.run(["sh", "-euc", '. "$1"; if deploy_java_ok; then echo yes; else echo no; fi',
                            "driver", str(COMMON)],
                           capture_output=True, text=True, env=self.base.env, timeout=30)
        self.assertEqual((r.returncode, r.stderr), (0, ""))
        return r.stdout.strip()

    def test_the_first_number_of_the_version_decides(self):
        for line, want in (('openjdk version "25"', "yes"),
                           ('openjdk version "25-ea"', "yes"),
                           ('java version "25.0.1" LTS', "yes"),
                           ('openjdk version "26.0.1"', "yes"),
                           ('openjdk version "100"', "yes"),
                           ('Picked up JAVA_TOOL_OPTIONS: -Xmx1g\nopenjdk version "25.0.1"', "yes"),
                           ('openjdk version "24.0.2"', "no"),
                           ('openjdk version "1.8.0_402"', "no"),
                           ('openjdk version "9"', "no"),
                           ('openjdk version ""', "no"),
                           ('no version here', "no")):
            with self.subTest(line=line):
                java(self.base.bin, line)
                self.assertEqual(self.ok(), want)

    def test_a_java_that_fails_is_refused(self):
        java(self.base.bin, 'openjdk version "25.0.1"', code=1)
        self.assertEqual(self.ok(), "no")


if __name__ == "__main__":
    unittest.main()
