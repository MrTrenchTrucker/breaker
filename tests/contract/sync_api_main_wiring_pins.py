"""Source pin for the start-up wiring of `server/modules/sync-api` (SyncApiMain.kt).

Not a `test_*.py` file on purpose, like `app_sync_wiring_pins.py`: the contract-file
bijection counts every `tests/contract/test_*.py` as one module's contract test. The class
below is collected through `test_sync_api_contract.py`, which imports it.

The pin reads CODE only, through the Kotlin comment scanner of `app_sync_wiring_pins.py`:
comments (KDoc included) are removed and string literals are reduced to a marker, so a
comment cannot satisfy it. SyncApiMain.kt has no unit test (it opens the database and the
two listeners), so a start-up that forgets to hand the configured manifest path to the
module would pass every other test and answer 404 for ever.
"""
import os
import re
import unittest

import contract_support
from app_sync_wiring_pins import _close_of, _scan_kotlin

MAIN = os.path.join(
    contract_support.ROOT, "server", "modules", "sync-api", "src", "main", "kotlin",
    "dev", "breaker", "server", "syncapi", "SyncApiMain.kt",
)
SOURCES = os.path.dirname(MAIN)
STORE = os.path.join(SOURCES, "accounts", "AccountStore.kt")


class SyncApiMainWiringPinsTest(unittest.TestCase):
    def test_main_passes_the_configured_manifest_file_to_the_module(self):
        """syncApiModule( ... config.manifestFile ) is called once with the config's path.

        Red on a deliberate break: drop the last argument (the module then takes its
        default, an empty path, and /v1/updates/latest.json answers 404 whatever the
        environment says).
        """
        with open(MAIN, encoding="utf-8") as fh:
            code = _scan_kotlin(fh.read(), keep_strings=False)
        name = "syncApiModule("
        self.assertEqual(code.count(name), 1, "SyncApiMain.kt must call syncApiModule exactly once")
        start = code.index(name) + len(name) - 1
        end = _close_of(code, start)
        self.assertGreater(end, start, "the syncApiModule call is not closed")
        args = [a.strip() for a in code[start + 1:end].split(",") if a.strip()]
        self.assertIn(
            "config.manifestFile", args,
            "SyncApiMain.kt must pass config.manifestFile to syncApiModule; the arguments are %r" % args,
        )

    def test_no_server_source_makes_reads_or_names_an_install_code(self):
        """The first account needs no code: the sources name it once, as the member the register route ignores.

        Red on a deliberate break: print a line about a code at the start. Zero matches is
        red too, so the pin cannot pass by reading nothing.
        """
        found = []
        for folder, _, names in os.walk(SOURCES):
            for name in names:
                if name.endswith(".kt"):
                    path = os.path.join(folder, name)
                    with open(path, encoding="utf-8") as fh:
                        code = _scan_kotlin(fh.read(), keep_strings=True)
                    for match in re.finditer(r"(?i)install[ _-]?code", code):
                        found.append((os.path.relpath(path, SOURCES), match.group()))
        self.assertEqual(
            sorted(found), [(os.path.join("auth", "AuthRegisterRoute.kt"), "install_code")],
            "only the register route may name install_code, once, as an ignored member",
        )

    def test_register_if_open_counts_decides_and_inserts_in_one_transaction(self):
        """registerIfOpen has one transaction, and in it, in this order: count, switch, Closed, insert.

        Red on a deliberate break: count in a transaction of its own after the hash. Two
        sign-ups at the same moment can then both see an empty server, but only when their
        counts meet, so a test that runs them cannot be sure to see it; the source can.
        """
        with open(STORE, encoding="utf-8") as fh:
            code = _scan_kotlin(fh.read(), keep_strings=False)
        name = "fun registerIfOpen("
        self.assertEqual(code.count(name), 1, "AccountStore.kt must declare registerIfOpen exactly once")
        after = _close_of(code, code.index(name) + len(name) - 1)
        brace = code.index("{", after)
        body = code[brace + 1:_close_of(code, brace)]
        calls = [match.end() for match in re.finditer(r"\.transaction\b", body)]
        self.assertEqual(len(calls), 1, "registerIfOpen must open exactly one transaction")
        opening = body.index("{", calls[0])
        inside = body[opening + 1:_close_of(body, opening)]
        steps = ["countAccounts(", "readRegistrationOpen(", "RegisterIfOpenResult.Closed", "insertAccount("]
        self.assertEqual(
            [(body.count(step), inside.count(step)) for step in steps], [(1, 1)] * len(steps),
            "each of %r must stand once in registerIfOpen, inside its transaction" % steps,
        )
        places = [inside.index(step) for step in steps]
        self.assertEqual(places, sorted(places), "the order in the transaction must be %r" % steps)

    def _service_key_parts(self):
        """The whole code, the body of the try that loads the service key, and the body of its catch."""
        with open(MAIN, encoding="utf-8") as fh:
            code = _scan_kotlin(fh.read(), keep_strings=False)
        opening = "val serviceKey: String = try {"
        self.assertEqual(code.count(opening), 1, "SyncApiMain.kt must load the service key in one try")
        brace = code.index(opening) + len(opening) - 1
        end = _close_of(code, brace)
        catch = re.match(r"\}\s*catch \(e: IllegalStateException\)\s*\{", code[end:])
        self.assertIsNotNone(catch, "the try of the service key must be followed by catch (e: IllegalStateException)")
        cbrace = end + catch.end() - 1
        return code, code[brace + 1:end], code[cbrace + 1:_close_of(code, cbrace)]

    def test_service_key_catch_closes_db_before_exit_process_two(self):
        """A refused start closes the database, then exits 2, each exactly once."""
        catch_body = self._service_key_parts()[2]
        self.assertEqual(
            catch_body.count("db.close()"),
            1,
            "the service-key catch must close the database exactly once",
        )
        self.assertEqual(
            catch_body.count("exitProcess(2)"),
            1,
            "the service-key catch must exit with 2 exactly once",
        )
        self.assertLess(
            catch_body.index("db.close()"),
            catch_body.index("exitProcess(2)"),
            "db.close() must run before exitProcess(2)",
        )

    def test_service_key_load_or_create_is_inside_the_try(self):
        """The service key is loaded once, inside the try, so that its refusal is caught."""
        code, try_body, _ = self._service_key_parts()
        load = "ServiceKeyFile.loadOrCreate("
        self.assertEqual(code.count(load), 1, "SyncApiMain.kt must load the service key exactly once")
        self.assertEqual(try_body.count(load), 1, "loadOrCreate must be inside the try")
