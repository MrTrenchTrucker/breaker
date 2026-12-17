"""Unit tests for the whisper-server copy made by scripts/backup-data.py.

The copy holds no audio and no result text: the SCRUB columns of the jobs table are
cleared in the copy only, and queued and processing jobs are removed from the copy.
The live database and the sync-api copy are not changed.

The pin tests read the jobs columns from the server's real migrations (SchemaV1 to
SchemaV3) and require every column to be classed SCRUB or KEEP in the script.

Run: python3 -m pytest tests/unit/server/deploy/test_backup_whisper_scrub.py -q
"""
import importlib.util
import os
import re
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[4]
# The mutant proofs point these at scratch copies with one change; the defaults are the real files.
SCRIPT = Path(os.environ.get(
    "BACKUP_DATA_SRC",
    str(REPO_ROOT / "server" / "modules" / "deploy" / "scripts" / "backup-data.py")))
MIGRATIONS_DIR = Path(os.environ.get(
    "MIGRATIONS_SRC",
    str(REPO_ROOT / "server" / "modules" / "whisper-server" / "src" / "main" / "kotlin"
        / "dev" / "breaker" / "server" / "whisper" / "db")))
MIGRATION_FILES = ("SchemaV1.kt", "SchemaV2.kt", "SchemaV3.kt")

SYNC_TABLES = (
    "accounts", "tokens", "transcriptions", "server_settings",
    "signin_attempts", "signin_handoff", "reset_codes", "pending_sealed",
)
STAMP = "stamp-under-test"
AUDIO_MARK = b"AUDIO-MARKER-7731"
RESULT_MARK = b"RESULT-MARKER-7732"
# Large values fill overflow pages, so a freed page that kept its old bytes would show.
BIG_FILL = b"\x07" * 9000
RESULT_TEXT = RESULT_MARK.decode() + " for the finished job " + "result words " * 1500
SYNC_MARK = "SYNC-MARKER-7733"
# The sync-api database never has its columns scrubbed, even where a table has the same names.
SYNC_AUDIO = b"SYNC-AUDIO-7734"
SYNC_RESULT = "SYNC-RESULT-7735"
BOX_KEY = "A" * 43 + "="

# The whisper-server tables as the server creates them (schema versions 1 to 3).
WHISPER_SCHEMA = (
    """CREATE TABLE jobs (
      id                INTEGER PRIMARY KEY AUTOINCREMENT,
      owner_account_id  INTEGER NOT NULL,
      status            TEXT    NOT NULL CHECK (status IN ('queued','processing','done','failed')),
      attempts          INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
      error             TEXT,
      result            TEXT,
      created_at_ms     INTEGER NOT NULL,
      started_at_ms     INTEGER,
      finished_at_ms    INTEGER,
      audio             BLOB,
      CHECK ((status IN ('queued','processing')) = (audio IS NOT NULL)),
      CHECK (audio IS NULL OR length(audio) > 0),
      CHECK (result IS NULL OR status = 'done'),
      CHECK (error IS NULL OR status = 'failed'),
      CHECK (status <> 'failed' OR error IS NOT NULL),
      CHECK ((status IN ('done','failed')) = (finished_at_ms IS NOT NULL)),
      CHECK (status <> 'queued' OR started_at_ms IS NULL),
      CHECK (status <> 'processing' OR started_at_ms IS NOT NULL)
    )""",
    "CREATE INDEX jobs_status_id ON jobs (status, id)",
    """CREATE TABLE job_languages (
      job_id    INTEGER PRIMARY KEY REFERENCES jobs (id) ON DELETE CASCADE,
      language  TEXT    NOT NULL CHECK (length(language) BETWEEN 2 AND 3 AND language NOT GLOB '*[^a-z]*')
    )""",
    """CREATE TABLE job_seal_targets (
      job_id      INTEGER PRIMARY KEY REFERENCES jobs (id) ON DELETE CASCADE,
      box_pubkey  TEXT    NOT NULL CHECK (length(box_pubkey) = 44)
    )""",
)

# id, owner, status, attempts, error, result, created, started, finished, audio
JOB_ROWS = (
    (1, 1, "queued", 0, None, None, 1000, None, None, AUDIO_MARK + b"-queued" + BIG_FILL),
    (2, 1, "processing", 1, None, None, 2000, 2100, None, AUDIO_MARK + b"-processing" + BIG_FILL),
    (3, 2, "done", 1, None, RESULT_TEXT, 3000, 3100, 3200, None),
    (4, 2, "failed", 3, "the downstream refused the file", None, 4000, 3900, 4100, None),
)

# The jobs table as the migrations create it, parsed by the pin below.
CREATE_JOBS = re.compile(r"CREATE TABLE jobs \(\n(.*?)\n\s*\)", re.S)
ADD_COLUMN = re.compile(r"ALTER TABLE jobs ADD COLUMN\s+([A-Za-z_]\w*)")
COLUMN_LINE = re.compile(r"\s*([A-Za-z_]\w*)\s")
NOT_A_COLUMN = {"CHECK", "PRIMARY", "UNIQUE", "FOREIGN", "CONSTRAINT"}


def real_jobs_columns(schema_text):
    """The column names of the jobs table, from every CREATE TABLE jobs and ADD COLUMN in the text."""
    columns = []
    for body in CREATE_JOBS.findall(schema_text):
        for line in body.split("\n"):
            match = COLUMN_LINE.match(line)
            if match and match.group(1).upper() not in NOT_A_COLUMN:
                columns.append(match.group(1))
    columns.extend(ADD_COLUMN.findall(schema_text))
    return columns


def jobs_pin_problems(schema_text, scrub, keep):
    """Problems with the SCRUB and KEEP classes of the jobs columns. An empty list is clean."""
    scrub, keep = set(scrub), set(keep)
    real = real_jobs_columns(schema_text)
    if not real:
        return ["no CREATE TABLE jobs in the migrations"]
    problems = []
    for name in sorted(set(real)):
        if real.count(name) > 1:
            problems.append("%s is listed twice in the migrations" % name)
    for name in sorted(scrub & keep):
        problems.append("%s is classed both SCRUB and KEEP" % name)
    for name in sorted(set(real) - scrub - keep):
        problems.append("%s is a real jobs column with no class" % name)
    for name in sorted((scrub | keep) - set(real)):
        problems.append("%s is classed but is not a real jobs column" % name)
    for name in ("audio", "result"):
        if name not in scrub:
            problems.append("%s must be SCRUB" % name)
    return problems


def read_migrations(directory):
    return "\n".join((Path(directory) / name).read_text(encoding="utf-8") for name in MIGRATION_FILES)


def load_script():
    spec = importlib.util.spec_from_file_location("backup_data_scrub_pin", str(SCRIPT))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def make_sync_db(path):
    path.parent.mkdir(parents=True, exist_ok=True)
    conn = sqlite3.connect(str(path))
    for table in SYNC_TABLES:
        conn.execute("CREATE TABLE %s (id INTEGER PRIMARY KEY, note TEXT)" % table)
    conn.execute("INSERT INTO transcriptions (note) VALUES (?)", (SYNC_MARK,))
    conn.execute("CREATE TABLE jobs (id INTEGER PRIMARY KEY, audio BLOB, result TEXT)")
    conn.execute("INSERT INTO jobs (id, audio, result) VALUES (1, ?, ?)", (SYNC_AUDIO, SYNC_RESULT))
    conn.commit()
    conn.close()


def make_whisper_db(path, extra_statements=()):
    path.parent.mkdir(parents=True, exist_ok=True)
    conn = sqlite3.connect(str(path))
    for statement in WHISPER_SCHEMA + tuple(extra_statements):
        conn.execute(statement)
    for row in JOB_ROWS:
        conn.execute(
            "INSERT INTO jobs (id, owner_account_id, status, attempts, error, result, "
            "created_at_ms, started_at_ms, finished_at_ms, audio) "
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", row)
    conn.execute("INSERT INTO job_languages (job_id, language) VALUES (1, 'en')")
    conn.execute("INSERT INTO job_seal_targets (job_id, box_pubkey) VALUES (2, ?)", (BOX_KEY,))
    conn.commit()
    conn.close()


def snapshot(path, tables=("jobs", "job_languages", "job_seal_targets")):
    conn = sqlite3.connect(str(path))
    try:
        return {table: conn.execute("SELECT * FROM %s ORDER BY 1" % table).fetchall()
                for table in tables}
    finally:
        conn.close()


class WhisperScrubTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="breaker-whisper-scrub-test-"))
        self.data = self.tmp / "data"
        self.out = self.tmp / "out"
        self.sync_db = self.data / "sync.db"
        self.whisper_db = self.data / "whisper.db"
        make_sync_db(self.sync_db)
        make_whisper_db(self.whisper_db)

    def tearDown(self):
        shutil.rmtree(str(self.tmp), ignore_errors=True)

    def run_script(self, *args):
        env = dict(os.environ)
        env.pop("BREAKER_SYNC_API_DB", None)
        env.pop("BREAKER_WHISPER_DB", None)
        env["BREAKER_BACKUP_NOW"] = STAMP
        return subprocess.run([sys.executable, str(SCRIPT), *args],
                              capture_output=True, text=True, env=env, timeout=120)

    def backup(self):
        return self.run_script("--out", str(self.out), "--sync-db", str(self.sync_db),
                               "--whisper-db", str(self.whisper_db))

    def copy_path(self):
        return self.out / STAMP / "whisper-server.bak"

    def test_the_copy_rows_hold_no_audio_and_no_result_text(self):
        result = self.backup()
        self.assertEqual(result.returncode, 0, result.stderr)
        copy = sqlite3.connect(str(self.copy_path()))
        try:
            cells = [cell for table in ("jobs", "job_languages", "job_seal_targets")
                     for row in copy.execute("SELECT * FROM %s" % table) for cell in row]
        finally:
            copy.close()
        for cell in cells:
            text = cell if isinstance(cell, bytes) else str(cell).encode()
            self.assertNotIn(AUDIO_MARK, text, "audio survived in the copy")
            self.assertNotIn(RESULT_MARK, text, "result text survived in the copy")

    def test_the_copy_file_holds_no_audio_and_no_result_text_in_its_raw_bytes(self):
        result = self.backup()
        self.assertEqual(result.returncode, 0, result.stderr)
        raw = self.copy_path().read_bytes()
        self.assertNotIn(AUDIO_MARK, raw, "audio bytes survived in the copy file")
        self.assertNotIn(RESULT_MARK, raw, "result bytes survived in the copy file")
        listing = os.listdir(str(self.out / STAMP))
        self.assertEqual(sorted(listing), ["sync-api.bak", "whisper-server.bak"])

    def test_queued_and_processing_jobs_are_not_in_the_copy_with_their_child_rows(self):
        result = self.backup()
        self.assertEqual(result.returncode, 0, result.stderr)
        copy = sqlite3.connect(str(self.copy_path()))
        try:
            statuses = sorted(row[0] for row in copy.execute("SELECT status FROM jobs"))
            languages = copy.execute("SELECT COUNT(*) FROM job_languages").fetchone()[0]
            targets = copy.execute("SELECT COUNT(*) FROM job_seal_targets").fetchone()[0]
        finally:
            copy.close()
        self.assertEqual(statuses, ["done", "failed"])
        self.assertEqual(languages, 0)
        self.assertEqual(targets, 0)

    def test_finished_jobs_keep_their_status_and_error_and_lose_their_result(self):
        result = self.backup()
        self.assertEqual(result.returncode, 0, result.stderr)
        copy = sqlite3.connect(str(self.copy_path()))
        try:
            rows = copy.execute(
                "SELECT id, status, error, result, finished_at_ms FROM jobs ORDER BY id").fetchall()
        finally:
            copy.close()
        self.assertEqual(rows, [
            (3, "done", None, None, 3200),
            (4, "failed", "the downstream refused the file", None, 4100),
        ])

    def test_the_live_database_keeps_every_job_and_child_row_untouched(self):
        before = snapshot(self.whisper_db)
        result = self.backup()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(snapshot(self.whisper_db), before)
        self.assertEqual(len(before["jobs"]), 4)
        self.assertIn(AUDIO_MARK, before["jobs"][0][9])
        self.assertIn(AUDIO_MARK, before["jobs"][1][9])
        self.assertIn(RESULT_TEXT, before["jobs"][2][5])

    def test_the_copy_passes_the_scripts_own_verify(self):
        result = self.backup()
        self.assertEqual(result.returncode, 0, result.stderr)
        verify = self.run_script("--verify", str(self.out / STAMP))
        self.assertEqual(verify.returncode, 0, verify.stdout + verify.stderr)
        self.assertEqual(verify.stdout.split(), ["sync-api", "OK", "whisper-server", "OK"])

    def test_the_sync_api_copy_in_the_same_run_is_unchanged(self):
        before = snapshot(self.sync_db, ("transcriptions",))
        result = self.backup()
        self.assertEqual(result.returncode, 0, result.stderr)
        copy = sqlite3.connect(str(self.out / STAMP / "sync-api.bak"))
        try:
            rows = copy.execute("SELECT id, note FROM transcriptions").fetchall()
            jobs = copy.execute("SELECT id, audio, result FROM jobs").fetchall()
        finally:
            copy.close()
        self.assertEqual(rows, [(1, SYNC_MARK)])
        self.assertEqual(jobs, [(1, SYNC_AUDIO, SYNC_RESULT)])
        self.assertEqual(snapshot(self.sync_db, ("transcriptions",)), before)

    def test_a_scrub_that_fails_fails_the_backup_and_keeps_no_plaintext_copy(self):
        # A trigger that refuses every delete on jobs makes the scrub of the copy fail
        # for real; the trigger is copied with the rest of the schema.
        conn = sqlite3.connect(str(self.whisper_db))
        conn.execute("CREATE TRIGGER refuse_job_delete BEFORE DELETE ON jobs "
                     "BEGIN SELECT RAISE(ABORT, 'refused'); END")
        conn.commit()
        conn.close()
        before = snapshot(self.whisper_db)
        result = self.backup()
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("whisper-server", result.stderr)
        self.assertIn("could not be scrubbed", result.stderr)
        self.assertEqual(result.stdout.split(), ["sync-api", "OK"])
        stamp = self.out / STAMP
        names = sorted(os.listdir(str(stamp)))
        self.assertEqual(names, ["sync-api.bak"], "stamp directory holds: %r" % (names,))
        for name in names:
            raw = (stamp / name).read_bytes()
            self.assertNotIn(AUDIO_MARK, raw, name)
            self.assertNotIn(RESULT_MARK, raw, name)
        self.assertEqual(snapshot(self.whisper_db), before)

    def test_the_stamp_directory_holds_only_the_bak_copies_when_the_sources_are_wal(self):
        for db in (self.sync_db, self.whisper_db):
            conn = sqlite3.connect(str(db), isolation_level=None)
            conn.execute("PRAGMA journal_mode=WAL")
            conn.close()
        result = self.backup()
        self.assertEqual(result.returncode, 0, result.stderr)
        listing = sorted(os.listdir(str(self.out / STAMP)))
        self.assertEqual(listing, ["sync-api.bak", "whisper-server.bak"],
                         "stamp directory holds: %r" % (listing,))
        self.assertNotIn(AUDIO_MARK, self.copy_path().read_bytes())

    def test_a_jobs_table_without_a_status_column_has_its_scrub_columns_cleared_and_no_rows_deleted(self):
        # The scrub reads the columns the table really has. Here jobs has no status column,
        # so nothing is deleted, but its audio and result columns are still cleared.
        bare = self.data / "bare.db"
        conn = sqlite3.connect(str(bare))
        conn.execute("CREATE TABLE jobs (id INTEGER PRIMARY KEY, audio BLOB, result TEXT)")
        conn.execute("INSERT INTO jobs (id, audio, result) VALUES (1, ?, NULL)", (AUDIO_MARK + BIG_FILL,))
        conn.execute("INSERT INTO jobs (id, audio, result) VALUES (2, NULL, ?)", (RESULT_TEXT,))
        conn.commit()
        conn.close()
        result = self.run_script("--out", str(self.out), "--sync-db", str(self.sync_db),
                                 "--whisper-db", str(bare))
        self.assertEqual(result.returncode, 0, result.stderr)
        raw = (self.out / STAMP / "whisper-server.bak").read_bytes()
        self.assertNotIn(AUDIO_MARK, raw)
        self.assertNotIn(RESULT_MARK, raw)
        copy = sqlite3.connect(str(self.out / STAMP / "whisper-server.bak"))
        try:
            rows = copy.execute("SELECT id, audio, result FROM jobs ORDER BY id").fetchall()
        finally:
            copy.close()
        self.assertEqual(rows, [(1, None, None), (2, None, None)])


class RealMigrationPinTest(unittest.TestCase):
    """The pin: every real jobs column is classed in the script, and the two named ones are SCRUB."""

    def test_every_real_jobs_column_is_classed_scrub_or_keep(self):
        script = load_script()
        real = real_jobs_columns(read_migrations(MIGRATIONS_DIR))
        self.assertTrue(real, "no jobs columns read from the migrations in %s" % MIGRATIONS_DIR)
        problems = jobs_pin_problems(read_migrations(MIGRATIONS_DIR),
                                     script.SCRUB_COLUMNS, script.KEEP_COLUMNS)
        self.assertEqual(problems, [])

    def test_the_audio_and_the_result_text_columns_are_scrub_by_name(self):
        script = load_script()
        self.assertIn("audio", script.SCRUB_COLUMNS)
        self.assertIn("result", script.SCRUB_COLUMNS)
        self.assertFalse({"audio", "result"} & set(script.KEEP_COLUMNS))


class PinRedProofTest(unittest.TestCase):
    """The pin, run on variants: it must report each one for the right reason."""

    def setUp(self):
        self.script = load_script()
        self.migrations = read_migrations(MIGRATIONS_DIR)
        self.assertEqual(jobs_pin_problems(self.migrations, self.script.SCRUB_COLUMNS,
                                           self.script.KEEP_COLUMNS), [])

    def test_removing_a_column_from_the_scrub_list_makes_the_pin_red(self):
        # Proof (a): audio is taken out of SCRUB, so it has no class and is not SCRUB.
        scrub = set(self.script.SCRUB_COLUMNS) - {"audio"}
        problems = jobs_pin_problems(self.migrations, scrub, self.script.KEEP_COLUMNS)
        self.assertIn("audio is a real jobs column with no class", problems)
        self.assertIn("audio must be SCRUB", problems)

    def test_a_fake_column_added_to_the_migrations_makes_the_pin_red(self):
        # Proof (b): a fake ALTER TABLE line appended to the migration text is a real column
        # of the jobs table, and it has no class in the script.
        grown = self.migrations + "\nALTER TABLE jobs ADD COLUMN fake_column TEXT;\n"
        problems = jobs_pin_problems(grown, self.script.SCRUB_COLUMNS, self.script.KEEP_COLUMNS)
        self.assertEqual(problems, ["fake_column is a real jobs column with no class"])

    def test_a_column_classed_both_scrub_and_keep_makes_the_pin_red(self):
        problems = jobs_pin_problems(self.migrations, self.script.SCRUB_COLUMNS,
                                     set(self.script.KEEP_COLUMNS) | {"audio"})
        self.assertIn("audio is classed both SCRUB and KEEP", problems)

    def test_a_scrub_name_that_is_not_a_real_column_makes_the_pin_red(self):
        problems = jobs_pin_problems(self.migrations, set(self.script.SCRUB_COLUMNS) | {"ghost"},
                                     self.script.KEEP_COLUMNS)
        self.assertEqual(problems, ["ghost is classed but is not a real jobs column"])


if __name__ == "__main__":
    unittest.main()
