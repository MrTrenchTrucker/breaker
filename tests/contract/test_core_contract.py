"""Contract test for the `android/modules/core` module.

Generated as a stub: it pins the structural contract this module has with the
rest of the repository (registry entry, card, Gradle wiring, declared
dependencies) and leaves the behavioural contract to the tests added with the
module's own code.
"""
import os
import re
import unittest

import contract_support

# Platform namespaces the pure core module must not reach for. A fully qualified
# name is caught as well as an import, and code comments are stripped first, so a
# mention in prose is not an offender.
#
# kotlinx is deliberately NOT in this set: the registry allows coroutines here,
# and core uses them (DictateUseCase.kt imports kotlinx.coroutines.channels), so
# forbidding kotlinx would fail on main itself. The ui-tokens module forbids more
# (android, androidx, com.google.android and kotlinx) because it must stay free of
# Compose too.
CORE_FORBIDDEN_REFERENCE = re.compile(r"\b(android|androidx|com\.google\.android)\.")

# Only src/main is scanned. The module's own src/test names the forbidden packages
# on purpose: ForbiddenFrameworksTest plants "import android.os.Bundle" and
# "import androidx.core.app.NotificationCompat" as probes, and those probes are
# data, not offenders. The JVM gates over the same policy (FrameworkFreeTest over
# sources, NoFrameworkBytecodeTest over classes, both reading their list from
# ForbiddenFrameworks.packages) also run under Gradle; this check brings the rule
# into the Python contract tier, which needs no Android SDK.
CORE_SOURCE_ROOT = "src/main"


def _strip_code_comments(text):
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return re.sub(r"//[^\n]*", "", text)


class AndroidModulesCoreContractTest(contract_support.ModuleContractTest):
    MODULE = "android_core"

    def test_module_sources_reach_for_no_android_platform_name(self):
        offenders = []
        src = os.path.join(self.folder, CORE_SOURCE_ROOT)
        for dirpath, _dirnames, filenames in os.walk(src):
            for name in filenames:
                if not name.endswith((".kt", ".java", ".kts")):
                    continue
                path = os.path.join(dirpath, name)
                with open(path, encoding="utf-8") as fh:
                    code = _strip_code_comments(fh.read())
                for number, line in enumerate(code.splitlines(), 1):
                    if CORE_FORBIDDEN_REFERENCE.search(line):
                        offenders.append(
                            "%s:%d" % (os.path.relpath(path, self.folder), number)
                        )
        self.assertFalse(
            offenders,
            "%s is the pure logic module (modules.toml: owns 'No Android imports.'); "
            "these lines reach for an Android platform name: %s"
            % (self.path, offenders),
        )


if __name__ == "__main__":
    unittest.main()
