"""The internal account-erase call is spelled the same in the three servers.

sync-api is the caller; whisper-server and training answer. No import links them, so their Kotlin
sources are read as text, comments left out: the path, the service key header, the two body
members and the answer stand as literal texts in each. The route is on no public spec.

Run: python3 -m unittest discover -s tests/unit/shared/api-contracts -p test_account_erase_routes.py
"""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[4]
ROUTE = "/internal/v1/account-erase"
# What every side has to write, after comments, backslashes and blanks are taken out.
LITERALS = {
    "the header": '"X-Service-Key"',
    "the account id member": '"account_id"',
    "the gone member": '"gone"',
}
# The answer, written as the JSON text or as the member and its word handed to a writer.
ANSWER = re.compile(r'\{"status":"erased"\}|"status"(?:,|to)"erased"')
_TOKEN = re.compile(
    r'(?P<raw>""".*?""")|(?P<text>"(?:\\.|[^"\\\n])*")|(?P<char>\'(?:\\.|[^\'\\\n])+\')'
    r"|(?P<line>//[^\n]*)|(?P<block>/\*.*?\*/)",
    re.DOTALL,
)


def _code(source):
    """The source with its comments blanked; a // inside a string stays."""
    return _TOKEN.sub(lambda m: " " if m.group("line") or m.group("block") else m.group(0), source)


def _problems(servers):
    """One line per thing a server does not spell as agreed. `servers` maps name -> {file: source}."""
    found = []
    for server, files in sorted(servers.items()):
        if not files:
            found.append(f"{server}: no source file of the erase call")
            continue
        code = "\n".join(_code(files[name]) for name in sorted(files))
        flat = re.sub(r"[\\ \t\r\n]", "", code)
        if not re.search(re.escape(ROUTE) + r"(?![\w/-])", flat):
            found.append(f"{server}: the path {ROUTE} is not written")
        for other in sorted(set(re.findall(r"internal/v1/account[\w/-]*", flat))):
            if "/" + other != ROUTE:
                found.append(f"{server}: another path is written: /{other}")
        for what, literal in LITERALS.items():
            if literal not in flat:
                found.append(f"{server}: {what} {literal} is not written")
        if not ANSWER.search(flat):
            found.append(f'{server}: the answer {{"status":"erased"}} is not written')
    return found


def _sources(module):
    main = ROOT / "server" / "modules" / module / "src" / "main" / "kotlin"
    return {str(p.relative_to(main)): p.read_text(encoding="utf-8") for p in sorted(main.rglob("*.kt"))}


def _real_servers():
    """sync-api: the files of its accountdelete package. The two others: the files that write the
    path, and the files named after the erase."""
    servers = {"sync-api": {n: t for n, t in _sources("sync-api").items() if "/accountdelete/" in "/" + n}}
    for module in ("whisper-server", "training"):
        servers[module] = {
            n: t for n, t in _sources(module).items()
            if ROUTE in _code(t) or "Erase" in n.rsplit("/", 1)[-1]
        }
    return servers


CALLER = '''
// POST /internal/v1/account-erase
val url = base.trimEnd('/') + "/internal/v1/account-erase"
request.header("X-Service-Key", serviceKey)
val body = """{"account_id":$accountId,"gone":$gone}"""
val done = reply == """{"status":"erased"}"""
'''
SERVER = '''
post("/internal/v1/account-erase") {
    val key = call.request.headers["X-Service-Key"]
    val fields = read(body, "account_id", "gone")
    call.respondText("{\\"status\\": \\"erased\\"}")
}
'''


def _sample(server=SERVER, caller=CALLER):
    return {"sync-api": {"EraseClient.kt": caller}, "whisper-server": {"EraseRoute.kt": SERVER},
            "training": {"EraseRoute.kt": server}}


class AccountEraseRouteTest(unittest.TestCase):
    def test_the_three_servers_spell_the_erase_call_alike(self):
        self.assertEqual(_problems(_real_servers()), [])

    def test_a_sample_that_agrees_has_no_problem(self):
        self.assertEqual(_problems(_sample()), [])
        pair = SERVER.replace('"{\\"status\\": \\"erased\\"}"', 'OK, "status", "erased"')
        self.assertNotEqual(pair, SERVER)
        self.assertEqual(_problems(_sample(server=pair)), [])

    def test_each_part_that_differs_is_reported(self):
        cases = {
            "another path is written": ("account-erase", "account-delete"),
            "the header": ("X-Service-Key", "X-Key"),
            "the account id member": ('"account_id"', '"id"'),
            "the gone member": ('"gone"', '"final"'),
            "the answer": ("erased", "deleted"),
        }
        for reason, (old, new) in cases.items():
            with self.subTest(reason=reason):
                self.assertIn(old, SERVER)
                found = _problems(_sample(server=SERVER.replace(old, new)))
                self.assertTrue(any(reason in line for line in found), found)
                self.assertTrue(all(line.startswith("training:") for line in found), found)

    def test_a_longer_path_is_not_the_path(self):
        found = _problems(_sample(server=SERVER.replace("account-erase", "account-erase/all")))
        self.assertIn(f"training: the path {ROUTE} is not written", found)

    def test_a_text_in_a_comment_does_not_count(self):
        commented = "\n".join("// " + line for line in SERVER.split("\n"))
        found = _problems(_sample(server=commented + "\nval x = 1\n"))
        self.assertEqual(len(found), 2 + len(LITERALS), found)

    def test_a_server_without_a_source_is_reported(self):
        servers = _sample()
        servers["training"] = {}
        self.assertEqual(_problems(servers), ["training: no source file of the erase call"])


if __name__ == "__main__":
    unittest.main()
