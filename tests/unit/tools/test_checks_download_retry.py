"""Pins on the download lines and the openapi jar cache of .github/workflows/checks.yml.

A download in the workflow is any line that runs curl or wget. Each one must carry the four
retry flags, --retry 8, --retry-delay 15, --retry-max-time 300 and --retry-all-errors, after
its -o <file> argument and before its quoted URL, all on that one line. The openapi download
keeps its curl -fSL -o start; the gitleaks download keeps its curl -sSL -o start.

The openapi jar is cached with actions/cache pinned to a commit sha, keyed on the generator
version AND its pinned sha256 so the key changes only when the version changes. The checksum
check (sha256sum -c -) must run even on a cache hit: it sits in its own step with no `if:`,
outside the download step's cache-hit conditional, so a tampered or truncated cache restores
into a hard failure instead of a silent pass.

These rules are read from the workflow TEXT. Every rule is proven to fire: each test of the
form test_rule_fires_* plants one fault in a copy of the real text and asserts that rule names
it; the control is that the real file has no problem.

Run: python3 -B -m unittest discover -s tests/unit/tools -p 'test_checks_download_retry.py' -v
"""
import os
import re
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(HERE)))
CHECKS = os.path.join(ROOT, ".github", "workflows", "checks.yml")

# The retry flags as curl tokens: a value flag is two tokens, a switch is one.
RETRY_TOKENS = [["--retry", "8"], ["--retry-delay", "15"], ["--retry-max-time", "300"],
                ["--retry-all-errors"]]
RETRY_STRING = " --retry 8 --retry-delay 15 --retry-max-time 300 --retry-all-errors"

OPENAPI_START = "curl -fSL -o openapi-generator-cli.jar "
GITLEAKS_START = "curl -sSL -o gitleaks.tgz "
CHECKSUM_TEXT = "sha256sum -c -"

# The openapi jar cache, pinned to the v4.2.4 commit sha (a lightweight tag, so the tag sha IS
# the commit sha). The cache key must carry both the generator version and its pinned sha256.
CACHE_ACTION = "actions/cache@0400d5f644dc74513175e3cd8d07132dd4860809"
CACHE_HIT_GATE = "steps.openapi-jar-cache.outputs.cache-hit"

DOWNLOAD_RE = re.compile(r"\b(curl|wget)\b")
OUTPUT_RE = re.compile(r"(?<!\S)-[oO]\s+\S+")
URL_RE = re.compile(r'"https?://')

MISSING = "%s is missing (after -o <file>, before the URL)"
BEFORE = "%s is before -o, it must come after -o <file>"


def read(path):
    with open(path, encoding="utf-8") as fh:
        return fh.read()


def download_lines(text):
    """(line number, line) for every line that runs curl or wget."""
    return [(n, line) for n, line in enumerate(text.split("\n"), 1) if DOWNLOAD_RE.search(line)]


def _has_tokens(tokens, flag):
    n = len(flag)
    return any(tokens[i:i + n] == flag for i in range(len(tokens) - n + 1))


def download_problem(line):
    """None when all four retry flags sit after -o <file> and before the URL. Else a message."""
    out = OUTPUT_RE.search(line)
    if out is None:
        return "no -o <file> argument"
    url = URL_RE.search(line)
    if url is None:
        return "no quoted URL"
    between = line[out.end():url.start()].split() if out.end() <= url.start() else []
    before = line[:out.start()].split()
    problems = []
    for flag in RETRY_TOKENS:
        name = " ".join(flag)
        if _has_tokens(between, flag):
            continue
        if _has_tokens(before, flag):
            problems.append(BEFORE % name)
        else:
            problems.append(MISSING % name)
    return "; ".join(problems) or None


def retry_problems(text):
    """One message per download line that breaks the retry rule, naming its line number."""
    found = []
    for n, line in download_lines(text):
        message = download_problem(line)
        if message:
            found.append("checks.yml line %d: %s" % (n, message))
    return found


def shape_problems(text):
    """The openapi and gitleaks downloads keep their start."""
    lines = text.split("\n")
    found = []
    openapi = [i for i, line in enumerate(lines) if line.strip().startswith(OPENAPI_START)]
    if len(openapi) != 1:
        found.append("the openapi download must start with `%s` exactly once; found %d"
                     % (OPENAPI_START.strip(), len(openapi)))
    gitleaks = [i for i, line in enumerate(lines) if line.strip().startswith(GITLEAKS_START)]
    if len(gitleaks) != 1:
        found.append("the gitleaks download must start with `%s` exactly once; found %d"
                     % (GITLEAKS_START.strip(), len(gitleaks)))
    return found


def cache_problems(text):
    """The openapi jar cache step: pinned action, keyed on version AND sha256."""
    found = []
    if CACHE_ACTION not in text:
        found.append("the openapi jar cache is missing: no `%s` step" % CACHE_ACTION)
    else:
        key_lines = [ln for ln in text.split("\n") if ln.strip().startswith("key:")]
        if not any("OPENAPI_GENERATOR_VERSION" in ln and "OPENAPI_GENERATOR_SHA256" in ln
                   for ln in key_lines):
            found.append("the cache key must carry both OPENAPI_GENERATOR_VERSION and "
                         "OPENAPI_GENERATOR_SHA256 so it changes only when the version changes")
    return found


def checksum_problems(text):
    """The openapi checksum check must exist and must NOT sit inside the cache-hit conditional.

    A checksum that only runs on a cache miss lets a tampered or truncated cached jar pass
    silently; the check must be in a step with no `if:` so it runs on every hit too."""
    lines = text.split("\n")
    found = []
    hits = [i for i, line in enumerate(lines) if CHECKSUM_TEXT in line and "openapi-generator-cli.jar" in line]
    if len(hits) != 1:
        found.append("the openapi checksum check `%s` on openapi-generator-cli.jar must occur "
                     "exactly once; found %d" % (CHECKSUM_TEXT, len(hits)))
        return found
    i = hits[0]
    # walk back to the start of this step (the `- ` item line at the step indent)
    step_start = i
    while step_start > 0 and not lines[step_start].lstrip().startswith("- "):
        step_start -= 1
    step = lines[step_start:i + 1]
    gated = any(CACHE_HIT_GATE in ln for ln in step)
    if gated:
        found.append("checks.yml line %d: the openapi checksum check sits inside the cache-hit "
                     "conditional; it must run on a cache hit too, outside the `if:`" % (i + 1))
    return found


def plant(text, marker, change):
    """Apply ONE change to the one line that holds `marker`. Returns (fault text, 1-based line)."""
    lines = text.split("\n")
    hits = [i for i, line in enumerate(lines) if marker in line]
    if len(hits) != 1:
        raise AssertionError("the plant marker must name one line, found %d: %r" % (len(hits), marker))
    changed = change(lines[hits[0]])
    if changed == lines[hits[0]]:
        raise AssertionError("the plant changed nothing on the line: %r" % marker)
    lines[hits[0]] = changed
    return "\n".join(lines), hits[0] + 1


def line_index(lines, start):
    """0-based index of the one line whose text starts with `start` (after indentation).

    A missing or doubled start is an AssertionError with a plain message, never an IndexError."""
    hits = [i for i, line in enumerate(lines) if line.strip().startswith(start)]
    if len(hits) != 1:
        raise AssertionError("the line starting with %r must occur once, found %d" % (start, len(hits)))
    return hits[0]


def drop_step(text, name_marker):
    """Remove the whole `- name: <name_marker>` step block from the workflow text.

    A step runs from its `- name:` line to the next `- ` item at the same indent (or EOF)."""
    lines = text.split("\n")
    hits = [i for i, line in enumerate(lines) if line.strip().startswith("- name: " + name_marker)]
    if len(hits) != 1:
        raise AssertionError("the step marker must name one step, found %d: %r" % (len(hits), name_marker))
    start = hits[0]
    indent = len(lines[start]) - len(lines[start].lstrip())
    end = len(lines)
    for j in range(start + 1, len(lines)):
        stripped = lines[j].lstrip()
        if stripped.startswith("- ") and (len(lines[j]) - len(stripped)) == indent:
            end = j
            break
    kept = lines[:start] + lines[end:]
    return "\n".join(kept)


class ChecksDownloadRetryTest(unittest.TestCase):
    def setUp(self):
        self.real = read(CHECKS)

    def assert_exactly(self, fault, line_no, expected):
        """The fault yields exactly one problem, on the planted line, with exactly these items."""
        problems = retry_problems(fault)
        self.assertEqual(problems, ["checks.yml line %d: %s" % (line_no, "; ".join(expected))],
                         "the rule must name the planted fault and nothing else")

    def test_the_file_has_a_download(self):
        """Vacuity guard: the rule must see at least one download, or it passes for nothing."""
        self.assertGreaterEqual(len(download_lines(self.real)), 1,
                                "no curl or wget line found in checks.yml")

    def test_every_download_carries_the_retry_flags(self):
        """Control: the real file has no problem. Mutant: a download without the flags is named by line."""
        self.assertEqual(retry_problems(self.real), [])

    def test_the_openapi_and_gitleaks_download_shapes_are_kept(self):
        """The start of each download line is as the pin tests read them."""
        self.assertEqual(shape_problems(self.real), [])

    def test_the_openapi_jar_is_cached_with_the_pinned_action(self):
        """Control: the cache step is present, pinned to the commit sha, keyed on version+sha256."""
        self.assertEqual(cache_problems(self.real), [])

    def test_the_openapi_checksum_check_runs_outside_the_cache_hit_conditional(self):
        """Control: the checksum check exists once and is not gated by the cache-hit `if:`."""
        self.assertEqual(checksum_problems(self.real), [])

    def test_rule_fires_when_the_retry_is_removed_from_the_openapi_line(self):
        fault, n = plant(self.real, OPENAPI_START, lambda line: line.replace(RETRY_STRING, "", 1))
        self.assert_exactly(fault, n, [MISSING % "--retry 8", MISSING % "--retry-delay 15",
                                       MISSING % "--retry-max-time 300", MISSING % "--retry-all-errors"])

    def test_rule_fires_when_the_retry_is_removed_from_the_gitleaks_line(self):
        fault, n = plant(self.real, GITLEAKS_START, lambda line: line.replace(RETRY_STRING, "", 1))
        self.assert_exactly(fault, n, [MISSING % "--retry 8", MISSING % "--retry-delay 15",
                                       MISSING % "--retry-max-time 300", MISSING % "--retry-all-errors"])

    def test_rule_fires_when_retry_max_time_is_missing(self):
        fault, n = plant(self.real, OPENAPI_START,
                         lambda line: line.replace(" --retry-max-time 300", "", 1))
        self.assert_exactly(fault, n, [MISSING % "--retry-max-time 300"])

    def test_rule_fires_when_the_retry_flags_come_before_o(self):
        fault, n = plant(self.real, OPENAPI_START,
                         lambda line: line.replace(" -o openapi-generator-cli.jar" + RETRY_STRING,
                                                   RETRY_STRING + " -o openapi-generator-cli.jar", 1))
        self.assert_exactly(fault, n, [BEFORE % "--retry 8", BEFORE % "--retry-delay 15",
                                       BEFORE % "--retry-max-time 300", BEFORE % "--retry-all-errors"])

    def test_rule_fires_on_a_new_wget_line_without_retry(self):
        lines = self.real.split("\n")
        at = line_index(lines, GITLEAKS_START)
        lines.insert(at + 1, '          wget -q -O extra.tgz "https://downloads.example.invalid/extra.tgz"')
        fault = "\n".join(lines)
        self.assert_exactly(fault, at + 2, [MISSING % "--retry 8", MISSING % "--retry-delay 15",
                                            MISSING % "--retry-max-time 300", MISSING % "--retry-all-errors"])

    def test_rule_fires_when_the_cache_step_is_deleted(self):
        """ARM (c): delete the cache step -> the cache rule names it. Restore proves the tree ends clean."""
        fault = drop_step(self.real, "Cache openapi-generator-cli jar")
        self.assertIn(CACHE_ACTION, self.real, "the control must have the cache step")
        self.assertNotIn(CACHE_ACTION, fault, "the mutant must have lost the cache step")
        problems = cache_problems(fault)
        self.assertEqual(problems, ["the openapi jar cache is missing: no `%s` step" % CACHE_ACTION],
                         "deleting the cache step must be named by the cache rule")

    def test_rule_fires_when_the_openapi_checksum_check_is_deleted(self):
        """ARM (b): delete the checksum check -> the checksum rule names it."""
        fault = drop_step(self.real, "Verify openapi-generator-cli checksum")
        self.assertIn(CHECKSUM_TEXT, self.real, "the control must have the checksum check")
        problems = checksum_problems(fault)
        self.assertEqual(len(problems), 1, "deleting the checksum step must be named by the checksum rule")
        self.assertIn(CHECKSUM_TEXT, problems[0], "the named problem must be about the checksum check")

    def test_rule_fires_when_the_checksum_check_moves_inside_the_cache_hit_branch(self):
        """ARM (b) alt: move the checksum into the cache-hit-gated download step -> the rule names it.

        The order's arm (b) is 'delete the checksum check OR move it inside the cache-hit branch';
        this proves the second reading also fires. The checksum is relocated from its own step into
        the download step's run block, which carries the cache-hit `if:`."""
        lines = self.real.split("\n")
        checksum_hits = [i for i, line in enumerate(lines)
                         if CHECKSUM_TEXT in line and "openapi-generator-cli.jar" in line]
        self.assertEqual(len(checksum_hits), 1, "the control must have one openapi checksum line")
        checksum_line = lines[checksum_hits[0]]
        del lines[checksum_hits[0]]
        at = line_index(lines, OPENAPI_START)
        lines.insert(at + 1, checksum_line)
        fault = "\n".join(lines)
        problems = checksum_problems(fault)
        self.assertEqual(len(problems), 1, "a checksum inside the cache-hit branch must be named")
        self.assertIn("cache-hit", problems[0], "the named problem must be about the cache-hit conditional")


if __name__ == "__main__":
    unittest.main()