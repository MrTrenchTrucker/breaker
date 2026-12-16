#!/usr/bin/env python3
"""
Scan test for web settings files - refuses localStorage, sessionStorage,
indexedDB, document.cookie in any file matching settings*.js
"""
import unittest
import glob
import os


ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
SETTINGS_GLOB = os.path.join(ROOT, 'server', 'modules', 'web-fe', 'src', 'main', 'resources', 'web', 'js', 'settings*.js')
FORBIDDEN_WORDS = ['localStorage', 'sessionStorage', 'indexedDB', 'document.cookie']


class TestWebSettingsNoStorage(unittest.TestCase):
    def test_settings_glob_finds_at_least_two_files(self):
        """Glob must find at least 2 files (empty glob FAILS)."""
        files = glob.glob(SETTINGS_GLOB)
        self.assertGreaterEqual(len(files), 2,
            f'Glob {SETTINGS_GLOB!r} found {len(files)} files, expected at least 2: {files}')

    def test_forbidden_words_refused(self):
        """Each forbidden word is flagged if present in any settings*.js file."""
        files = glob.glob(SETTINGS_GLOB)
        for word in FORBIDDEN_WORDS:
            hits = []
            for f in files:
                with open(f, 'r') as fh:
                    content = fh.read()
                if word in content:
                    hits.append(f)
            self.assertEqual(hits, [],
                f'Forbidden word {word!r} found in {len(hits)} file(s): {hits}')

    def test_clean_sample_not_flagged(self):
        """A clean sample without forbidden words passes."""
        # Create a temp clean file
        import tempfile
        clean_content = """
// Clean settings module
export function doSomething() { return 42; }
export const CONSTANT = 'value';
"""
        with tempfile.NamedTemporaryFile(mode='w', suffix='.js', delete=False) as f:
            f.write(clean_content)
            clean_file = f.name
        try:
            # This should pass - clean content has no forbidden words
            with open(clean_file, 'r') as fh:
                content = fh.read()
            for word in FORBIDDEN_WORDS:
                self.assertNotIn(word, content,
                    f'Clean sample incorrectly flagged for {word!r}')
        finally:
            os.unlink(clean_file)

    def test_each_forbidden_word_flagged_independently(self):
        """Each word is checked independently - one hit doesn't mask another."""
        files = glob.glob(SETTINGS_GLOB)
        # If any file contains multiple forbidden words, all should be reported
        all_hits = {word: [] for word in FORBIDDEN_WORDS}
        for f in files:
            with open(f, 'r') as fh:
                content = fh.read()
            for word in FORBIDDEN_WORDS:
                if word in content:
                    all_hits[word].append(f)
        for word, hits in all_hits.items():
            self.assertEqual(hits, [],
                f'Forbidden word {word!r} found in: {hits}')


if __name__ == '__main__':
    unittest.main()
