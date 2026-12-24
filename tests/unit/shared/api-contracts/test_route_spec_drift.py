"""Route-to-spec drift guard: every literal Ktor route registration in the three server
modules (sync-api, whisper-server, training) must have a matching openapi.yaml path+method, and every spec path+method must
have code. No Gradle, no .kt.

Run: python3 -m unittest tests.unit.shared.api-contracts.test_route_spec_drift
"""
import os
import re
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve()
ROOT = HERE
for _ in range(5):
    ROOT = os.path.dirname(ROOT)
ROOT = Path(ROOT)
TOOLS = str(ROOT / "tools")
if TOOLS not in sys.path:
    sys.path.insert(0, TOOLS)
TEST_DIR = str(Path(__file__).resolve().parent)
if TEST_DIR not in sys.path:
    sys.path.insert(0, TEST_DIR)

import yaml_subset  # stdlib-compatible reader the tier already uses (test_updates_contract)

SYNC_MAIN = ROOT / "server" / "modules" / "sync-api" / "src" / "main" / "kotlin"
WHISPER_MAIN = ROOT / "server" / "modules" / "whisper-server" / "src" / "main" / "kotlin"
TRAINING_MAIN = ROOT / "server" / "modules" / "training" / "src" / "main" / "kotlin"
SPEC = ROOT / "shared" / "modules" / "api-contracts" / "openapi.yaml"

# Ktor DSL: get/post/put/delete/patch("<literal path>"){ ... }
# A trailing "{" distinguishes Ktor route DSL calls from other .get()/.post()
# method calls (e.g. Map.get). Internal listener-only token-check routes
# (/internal/v1/*) are excluded by the stated rule.
_ROUTE_RE = re.compile(
    r'\b(get|post|put|delete|patch)\s*\(\s*"([^"]*)"\s*\)\s*\{'
)

# Path templates compared with parameter names normalised ({id} == {job_id} == {x}).
_PARAM = re.compile(r"\{[^}]+\}")


def _normalise(path: str) -> str:
    return _PARAM.sub("{x}", path)


def _collect_code_routes() -> set[tuple[str, str]]:
    """Scan src/main of sync-api, whisper-server and training for literal route registrations.

    Returns a set of (METHOD.upper(), normalised_path).
    Excludes the internal /internal/v1 token-check routes: they are mounted only on
    the internal listener (ServiceCheckRoutes.kt:50-52), never on the public listener
    or the VPN interface, and they are not in openapi.yaml.
    The account-erase route of whisper-server and training (/internal/v1/account-erase) is on
    their one listener instead; the proxy answers 404 under /internal/, so it stays out too.
    """
    found: set[tuple[str, str]] = set()
    for root_dir in (SYNC_MAIN, WHISPER_MAIN, TRAINING_MAIN):
        for kt in root_dir.rglob("*.kt"):
            text = kt.read_text(encoding="utf-8")
            for method, raw_path in _ROUTE_RE.findall(text):
                if raw_path.startswith("/internal/v1/"):
                    # internal listener only; excluded by stated rule
                    continue
                found.add((method.upper(), _normalise(raw_path)))
    return found


def _collect_spec_routes() -> set[tuple[str, str]]:
    """Parse openapi.yaml paths block -> set of (METHOD.upper(), normalised_path).

    Only get/post/put/delete/patch/head/options keys count; parameters/summary/etc.
    are ignored.
    """
    spec = yaml_subset.loads(SPEC.read_text(encoding="utf-8"), "openapi.yaml")
    paths = spec.get("paths", {})
    found: set[tuple[str, str]] = set()
    for raw_path, item in paths.items():
        if not isinstance(item, dict):
            continue
        for method in item:
            if method in ("get", "post", "put", "delete", "patch", "head", "options"):
                found.add((method.upper(), _normalise(raw_path)))
    return found


# Allow list: short, explicit, one reason per entry. Every entry carries a kind and a
# cite. A stale entry fails the test both ways:
#  - a code route now exists for it -> stale (nothing left to allow)
#  - the spec path no longer exists -> stale (nothing left to allow)
# UNBUILT = the cited card says the operation is planned, not built.
# The cite is (card file, anchor, marker): the card bullet that starts at `anchor` must
# still contain `marker`. test_allow_list_cites_are_true checks it, so a cite cannot go
# stale the way a line number does.
SYNC_API_CARD = "server/modules/sync-api/AGENTS.md"
_SYNC_UNBUILT = "Planned, not built: no such route is installed."
ALLOW_LIST: dict[tuple[str, str], tuple[str, str, str, str]] = {}


def _stale_entries(allow_list, code, spec):
    """(entries a code route now exists for, entries whose spec path is gone)."""
    return sorted(set(allow_list) & code), sorted(e for e in allow_list if e not in spec)


def _card_bullet(card_text: str, anchor: str) -> str | None:
    """The card bullet that starts at `anchor`, up to the next top-level bullet or heading."""
    start = card_text.find("\n" + anchor)
    if start < 0:
        return None
    start += 1
    ends = [e for e in (card_text.find("\n- ", start + 1), card_text.find("\n#", start + 1)) if e >= 0]
    return card_text[start:min(ends)] if ends else card_text[start:]


def _cite_problems(allow_list, read_card) -> list[str]:
    """One line per allow-list entry whose cite is not true in its card."""
    problems = []
    for (method, path), (kind, card, anchor, marker) in sorted(allow_list.items()):
        if kind != "UNBUILT":
            problems.append(f"{method} {path}: unknown kind {kind!r}")
            continue
        bullet = _card_bullet(read_card(card), anchor)
        if bullet is None:
            problems.append(f"{method} {path}: {card} has no bullet starting {anchor!r}")
        elif marker not in bullet:
            problems.append(f"{method} {path}: {card} bullet {anchor!r} no longer says {marker!r}")
    return problems


def _read_card(rel: str) -> str:
    return (ROOT / rel).read_text(encoding="utf-8")


class RouteSpecDriftTest(unittest.TestCase):
    """Fails when a code route has no spec entry, or a spec entry has no code route."""

    def setUp(self):
        self.code = _collect_code_routes()
        self.spec = _collect_spec_routes()

    def test_vacuity_guard_scanner_finds_known_routes(self):
        """The scanner must not pass by matching nothing.

        On this base it finds 46 distinct method+path registrations (GET /health counted
        once, though both servers serve it) including POST /v1/auth/login,
        GET /health and GET /v1/jobs/{job_id}.
        """
        self.assertGreaterEqual(len(self.code), 27, "scanner found no routes — broken regex")
        self.assertIn(("POST", "/v1/auth/login"), self.code)
        self.assertIn(("GET", "/health"), self.code)
        self.assertIn(("GET", "/v1/jobs/{x}"), self.code)
        # the training service is scanned too: its six operations are real code routes
        self.assertIn(("PUT", "/v1/training/samples/{x}/{x}"), self.code)
        self.assertIn(("DELETE", "/v1/training/model"), self.code)

    def test_code_route_has_spec_entry(self):
        """Every code route names a spec path+method (missing = drift)."""
        missing = sorted(self.code - self.spec - set(ALLOW_LIST))
        self.assertFalse(
            missing,
            "code routes with no spec entry: " + ", ".join(f"{m} {p}" for m, p in missing),
        )

    def test_spec_entry_has_code_route(self):
        """Every spec path+method has code (missing = drift)."""
        missing = sorted(self.spec - self.code - set(ALLOW_LIST))
        self.assertFalse(
            missing,
            "spec entries with no code route: " + ", ".join(f"{m} {p}" for m, p in missing),
        )

    def test_allow_list_is_not_stale(self):
        """An allow-list entry fails when a code route exists for it or its spec path is gone."""
        stale_code, stale_spec = _stale_entries(ALLOW_LIST, self.code, self.spec)
        self.assertFalse(
            stale_code,
            "stale allow-list entries (code route now exists): "
            + ", ".join(f"{m} {p}" for m, p in stale_code),
        )
        self.assertFalse(
            stale_spec,
            "stale allow-list entries (spec path removed): "
            + ", ".join(f"{m} {p}" for m, p in stale_spec),
        )

    def test_allow_list_cites_are_true(self):
        """Each allow-list entry's card bullet still says the operation is not built."""
        problems = _cite_problems(ALLOW_LIST, _read_card)
        self.assertFalse(problems, "allow-list cites that are not true: " + "; ".join(problems))

    def test_cite_check_catches_a_false_cite(self):
        """The cite check is not vacuous: on a made-up card, a bullet that lost its marker,
        a bullet that is gone and an unknown kind are each reported; a true cite is not."""
        # /b ends at the next bullet and /e at the next heading; a bullet that ran on past its
        # end would wrongly find the marker that follows it.
        card = ("# Card\n- `GET /b` read b.\n- `GET /a` read a.\n  Not built.\n"
                "- `GET /e` read e.\n## Next\n  Not built.\n")
        entries = {
            ("GET", "/a"): ("UNBUILT", "card.md", "- `GET /a`", "Not built."),
            ("GET", "/b"): ("UNBUILT", "card.md", "- `GET /b`", "Not built."),
            ("GET", "/c"): ("UNBUILT", "card.md", "- `GET /c`", "Not built."),
            ("GET", "/d"): ("OTHER", "card.md", "- `GET /a`", "Not built."),
            ("GET", "/e"): ("UNBUILT", "card.md", "- `GET /e`", "Not built."),
        }
        problems = _cite_problems(entries, lambda _: card)
        self.assertEqual([p.split(":")[0] for p in problems], ["GET /b", "GET /c", "GET /d", "GET /e"], problems)
        self.assertIn("no longer says", problems[0])
        self.assertIn("has no bullet", problems[1])
        self.assertIn("unknown kind", problems[2])
        self.assertIn("no longer says", problems[3])

    def test_stale_check_is_not_vacuous(self):
        """With a made-up allow list, an entry that has a code route and an entry whose spec path
        is gone are each reported, and a live unbuilt entry is not."""
        entries = {("GET", "/a"): (), ("GET", "/b"): (), ("GET", "/c"): ()}
        code = {("GET", "/a")}
        spec = {("GET", "/a"), ("GET", "/c")}
        stale_code, stale_spec = _stale_entries(entries, code, spec)
        self.assertEqual(stale_code, [("GET", "/a")])
        self.assertEqual(stale_spec, [("GET", "/b")])


if __name__ == "__main__":
    unittest.main()
