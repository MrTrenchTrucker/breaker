"""serve-release.sh gets a signal right after `current` was switched: the served folder stays.

A stand-in for mv does the last rename and then sends one signal to the script that called it.

Run: python3 -B -m pytest tests/unit/server/deploy/test_serve_release_signal.py
"""
import os
import shutil
import unittest

import test_serve_release as served

MV = """#!/bin/sh
"%s" "$@" || exit 1
case "$*" in *"/.current.new."*" "*"/current") kill -%s "$PPID" ;; esac
"""


class SignalTest(served.ServeBase):

    def test_the_folder_that_current_names_is_never_removed(self):
        for signal in ("INT", "HUP", "TERM"):
            with self.subTest(signal=signal):
                folder = os.path.join(self.tmp, signal)
                self.root = os.path.join(folder, "site")
                os.makedirs(self.root)
                path = os.path.join(folder, "mv")
                with open(path, "w", encoding="utf-8") as handle:
                    handle.write(MV % (shutil.which("mv"), signal))
                os.chmod(path, 0o755)
                self.serve(*self.release(), extra_env={"PATH": folder + os.pathsep + os.environ["PATH"]})
                self.assertEqual(os.readlink(os.path.join(self.root, "current")), "releases/0.0.0.2-3")
                self.assertTrue(os.path.isfile(os.path.join(self.root, "current", "breaker.apk")))
                self.assertEqual(sorted(os.listdir(self.root)), ["current", "releases"])


if __name__ == "__main__":
    unittest.main()
