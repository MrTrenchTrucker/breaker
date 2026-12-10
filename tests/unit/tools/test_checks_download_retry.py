"""Pins on the download lines of .github/workflows/checks.yml (retry on flaky downloads).

A download in the workflow is any line that runs curl or wget. Each one must carry the three
retry flags, --retry 5, --retry-delay 5 and --retry-all-errors, after its -o <file> argument
and before its quoted URL, all on that one line. The openapi download keeps its curl -fSL -o
start and its checksum line on the next line; the gitleaks download keeps its curl -sSL -o
start. These rules are read from the workflow TEXT.

Every rule is proven to fire: each test of the form test_rule_fires_* plants one fault in a
copy of the real text and asserts that rule names it; the control is that the real file has
no problem.

Run: python3 -B -m unittest discover -s tests/unit/tools -p 'test_checks_download_retry.py' -v
"""
import os
import re
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(HERE)))
CHECKS = os.path.join(ROOT, ".github", "workflows", "checks.yml")

# The retry flags as curl tokens: a value flag is two tokens, a switch is one.
RETRY_TOKENS = [["--retry", "5"], ["--retry-delay", "5"], ["--retry-all-errors"]]
RETRY_STRING = " --retry 5 --retry-delay 5 --retry-all-errors"

OPENAPI_START = "curl -fSL -o openapi-generator-cli.jar "
GITLEAKS_START = "curl -sSL -o gitleaks.tgz "
CHECKSUM_TEXT = "sha256sum -c -"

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
    """None when all three retry flags sit after -o <file> and before the URL. Else a message."""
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
    """The openapi and gitleaks downloads keep their start, and the openapi one its checksum line."""
    lines = text.split("\n")
    found = []
    openapi = [i for i, line in enumerate(lines) if line.strip().startswith(OPENAPI_START)]
    if len(openapi) != 1:
        found.append("the openapi download must start with `%s` exactly once; found %d"
                     % (OPENAPI_START.strip(), len(openapi)))
    else:
        i = openapi[0]
        following = lines[i + 1] if i + 1 < len(lines) else ""
        if CHECKSUM_TEXT not in following:
            found.append("checks.yml line %d: the openapi download is not followed by the `%s` check"
                         % (i + 1, CHECKSUM_TEXT))
    gitleaks = [i for i, line in enumerate(lines) if line.strip().startswith(GITLEAKS_START)]
    if len(gitleaks) != 1:
        found.append("the gitleaks download must start with `%s` exactly once; found %d"
                     % (GITLEAKS_START.strip(), len(gitleaks)))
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
        """The start of each download line and the openapi checksum line are as the pin tests read them."""
        self.assertEqual(shape_problems(self.real), [])

    def test_rule_fires_when_the_retry_is_removed_from_the_openapi_line(self):
        fault, n = plant(self.real, OPENAPI_START, lambda line: line.replace(RETRY_STRING, "", 1))
        self.assert_exactly(fault, n, [MISSING % "--retry 5", MISSING % "--retry-delay 5",
                                       MISSING % "--retry-all-errors"])

    def test_rule_fires_when_the_retry_is_removed_from_the_gitleaks_line(self):
        fault, n = plant(self.real, GITLEAKS_START, lambda line: line.replace(RETRY_STRING, "", 1))
        self.assert_exactly(fault, n, [MISSING % "--retry 5", MISSING % "--retry-delay 5",
                                       MISSING % "--retry-all-errors"])

    def test_rule_fires_when_retry_all_errors_is_missing(self):
        fault, n = plant(self.real, OPENAPI_START,
                         lambda line: line.replace(" --retry-all-errors", "", 1))
        self.assert_exactly(fault, n, [MISSING % "--retry-all-errors"])

    def test_rule_fires_when_the_retry_flags_come_before_o(self):
        fault, n = plant(self.real, OPENAPI_START,
                         lambda line: line.replace(" -o openapi-generator-cli.jar" + RETRY_STRING,
                                                   RETRY_STRING + " -o openapi-generator-cli.jar", 1))
        self.assert_exactly(fault, n, [BEFORE % "--retry 5", BEFORE % "--retry-delay 5",
                                       BEFORE % "--retry-all-errors"])

    def test_rule_fires_on_a_new_wget_line_without_retry(self):
        lines = self.real.split("\n")
        at = line_index(lines, GITLEAKS_START)
        lines.insert(at + 1, '          wget -q -O extra.tgz "https://downloads.example.invalid/extra.tgz"')
        fault = "\n".join(lines)
        self.assert_exactly(fault, at + 2, [MISSING % "--retry 5", MISSING % "--retry-delay 5",
                                            MISSING % "--retry-all-errors"])

    def test_rule_fires_when_the_checksum_line_is_not_next_to_the_openapi_download(self):
        lines = self.real.split("\n")
        at = line_index(lines, OPENAPI_START)
        lines.insert(at + 1, "          echo between")
        self.assertEqual(shape_problems("\n".join(lines)),
                         ["checks.yml line %d: the openapi download is not followed by the `%s` check"
                          % (at + 1, CHECKSUM_TEXT)])


if __name__ == "__main__":
    unittest.main()
