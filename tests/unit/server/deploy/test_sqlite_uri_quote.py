"""The read-only SQLite URI quotes the database path.

A database path holding a question mark, a hash or a percent sign must open as
that exact file, read-only. The tests drive the real backup-data.py CLI and the
real python text of update.sh's read heredoc (the lines between its PY markers).

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_sqlite_uri_quote.py'
"""
import importlib.util
import os
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[4]
SCRIPTS = REPO_ROOT / "server" / "modules" / "deploy" / "scripts"
# The mutant proofs point these at scratch copies with one line removed.
BACKUP = Path(os.environ.get("BACKUP_DATA_SRC", str(SCRIPTS / "backup-data.py")))
UPDATE = Path(os.environ.get("UPDATE_SRC", str(SCRIPTS / "update.sh")))

QUOTED = 'urllib.parse.quote(os.path.abspath(sys.argv[1]), safe="/")'
CONNECT_NEW = 'sqlite3.connect("file:" + %s + "?mode=ro", uri=True)' % QUOTED
CONNECT_OLD = 'sqlite3.connect("file:%s?mode=ro" % sys.argv[1], uri=True)'
OLD_FORM = 'file:%s?mode=ro" % sys.argv[1]'


def pin_accepts(text):
    """The source pin: the quoting call is present and the raw concatenation is absent."""
    return QUOTED in text and OLD_FORM not in text


def update_heredoc():
    """The python text update.sh feeds to `python3 -` (between its <<'PY' and PY lines)."""
    lines = UPDATE.read_text(encoding="utf-8").splitlines()
    starts = [i for i, line in enumerate(lines) if "<<'PY'" in line]
    if len(starts) != 1:
        raise AssertionError("expected one python heredoc in update.sh, found %d" % len(starts))
    ends = [i for i in range(starts[0] + 1, len(lines)) if lines[i] == "PY"]
    return "\n".join(lines[starts[0] + 1:ends[0]]) + "\n"


class ReadOnlyUriQuoteTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="breaker-uri-quote-"))
        folder = self.tmp / "vol?x#y%z"
        folder.mkdir()
        self.db = folder / "sync.db"
        conn = sqlite3.connect(str(self.db))
        conn.execute("CREATE TABLE records (id INTEGER PRIMARY KEY)")
        conn.execute("PRAGMA user_version = 7")
        conn.commit()
        conn.close()

    def tearDown(self):
        shutil.rmtree(str(self.tmp), ignore_errors=True)

    @staticmethod
    def backup_module():
        spec = importlib.util.spec_from_file_location("backup_data_uri", str(BACKUP))
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        return module

    def test_read_only_uri_escapes_the_path_and_opens_it_read_only(self):
        uri = self.backup_module().read_only_uri(self.db)
        self.assertTrue(uri.startswith("file:"), uri)
        self.assertTrue(uri.endswith("?mode=ro"), uri)
        body = uri[len("file:"):-len("?mode=ro")]
        for raw in ("?", "#"):
            self.assertNotIn(raw, body, uri)
        for escaped in ("%3F", "%23", "%25"):
            self.assertIn(escaped, body, uri)
        conn = sqlite3.connect(uri, uri=True)
        try:
            self.assertEqual(conn.execute("PRAGMA user_version").fetchone()[0], 7)
        finally:
            conn.close()

    def test_record_schema_reads_the_awkward_path_and_records_seven(self):
        out = self.tmp / "schema.txt"
        env = dict(os.environ)
        for key in ("BREAKER_SYNC_API_DB", "BREAKER_WHISPER_DB", "BREAKER_BACKUP_NOW"):
            env.pop(key, None)
        result = subprocess.run([sys.executable, str(BACKUP), "--record-schema", str(out),
                                 "--db", str(self.db)],
                                capture_output=True, text=True, env=env, timeout=60)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(out.read_text(encoding="utf-8"), "%s\t7\n" % self.db)

    def test_update_sh_read_quotes_the_path_in_its_connect_line(self):
        # Source pin: the real text must carry the quoting call and must not carry
        # the raw concatenation. The two broken samples must each be rejected.
        real = UPDATE.read_text(encoding="utf-8")
        self.assertIn(CONNECT_NEW, real)
        self.assertTrue(pin_accepts(real))
        samples = (("raw concatenation put back", real.replace(CONNECT_NEW, CONNECT_OLD)),
                   ("quoting call dropped", real.replace(QUOTED, "sys.argv[1]")))
        for label, broken in samples:
            with self.subTest(sample=label):
                self.assertNotEqual(broken, real)
                self.assertFalse(pin_accepts(broken))

    def test_update_sh_read_opens_the_awkward_path_read_only(self):
        # The real heredoc, run as update.sh runs it, reads user_version 7.
        result = subprocess.run([sys.executable, "-", str(self.db)],
                                input=update_heredoc(), capture_output=True, text=True,
                                timeout=60)
        self.assertEqual((result.returncode, result.stdout), (0, "7\n"), result.stderr)


if __name__ == "__main__":
    unittest.main()
