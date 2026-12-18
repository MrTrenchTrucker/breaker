"""Once-only breaks and the session ordinal log of the fake sync server.

Each break in this file moves one answer, once, at a point the sequence reaches
by a set route. The other answers of the same run stay normal.
"""

import unittest

from sync_fake_core import PROBE_VERIFIER_B64
from sync_fake_client import (ServerCase, acct_of, b64, call, ids_of, keyed, pull, push,
                              register_body, signin, uid, walk)


class OnceBreaks(ServerCase):
    def test_stored_break_moves_only_one_accepted_push(self):
        _, base = self.make(break_check="sync-push-stored")
        token = keyed(base, PROBE_VERIFIER_B64)["token"]
        self.assertEqual(push(base, token, uid()), 200, "the accepted push that starts the run is not moved")
        self.assertEqual(push(base, token, uid()), 204, "a later push is moved too")
        self.assertEqual(push(base, token, uid()), 204, "a later push is moved too")

    def test_page_break_waits_for_a_push_by_session_one(self):
        _, base = self.make(break_check="sync-pull-first-page")
        verifier = PROBE_VERIFIER_B64
        login = keyed(base, verifier)
        token = login["token"]
        self.assertIsInstance(pull(base, token)[1], dict, "a setup walk is moved")
        self.assertEqual(push(base, token, uid()), 204)
        self.assertIsInstance(pull(base, token)[1], list, "the no-cursor GET after the push is not moved")
        self.assertIsInstance(pull(base, token)[1], dict, "a later no-cursor GET is moved")

    def test_second_device_break_hides_only_one_incremental_pull(self):
        _, base = self.make(break_check="sync-second-device-sees-push")
        verifier = PROBE_VERIFIER_B64
        login = keyed(base, verifier)
        cid = uid()
        push(base, login["token"], cid)
        other = signin(base, verifier)["token"]
        acct = acct_of(login)
        self.assertIn(cid, ids_of([pull(base, other)[1]]), "a no-cursor pull is hidden")
        self.assertNotIn(cid, ids_of([pull(base, other, "%d-0" % acct)[1]]),
                         "the one incremental pull is not hidden")
        self.assertIn(cid, ids_of([pull(base, other, "%d-0" % acct)[1]]),
                      "a later incremental pull is hidden")

    def test_cursor_walk_break_repeats_listing_pages_and_no_incremental_page(self):
        _, base = self.make(break_check="sync-pull-cursor-walk")
        verifier = PROBE_VERIFIER_B64
        login = keyed(base, verifier)
        token, acct = login["token"], acct_of(login)
        for _ in range(101):
            push(base, token, uid())
        pages = walk(base, token)
        listed = ids_of(pages)
        self.assertGreater(len(listed), len(set(listed)), "a listing page did not repeat")
        other = signin(base, verifier)["token"]
        incremental = ids_of(walk(base, other, "%d-0" % acct))
        self.assertEqual(len(incremental), len(set(incremental)),
                         "an incremental page repeated a record")


class RequestOrdinals(ServerCase):
    def test_request_log_carries_the_session_ordinal_and_no_token(self):
        server, base = self.make()
        verifier = PROBE_VERIFIER_B64
        login_a = keyed(base, verifier)
        login_b = signin(base, verifier)
        push(base, login_a["token"], uid())
        pull(base, login_b["token"])
        log = server.request_log
        self.assertIn(("GET", "/v1/transcriptions", 2), log)
        self.assertIn(("POST", "/v1/sync", 1), log)
        self.assertIn(("POST", "/v1/auth/login", 0), log)
        self.assertTrue(all(isinstance(entry[2], int) and len(entry) == 3 for entry in log))
        self.assertTrue(all(login_a["token"] not in str(entry) and login_b["token"] not in str(entry)
                            for entry in log), "a token reached the request log")

    def test_ordinals_continue_for_a_second_account(self):
        server, base = self.make()
        verifier = PROBE_VERIFIER_B64
        token_a = keyed(base, verifier)["token"]
        signin(base, verifier)
        signin(base, verifier)
        self.assertEqual(call(base, "PUT", "/v1/admin/registration-open", {"enabled": True},
                              token=token_a)[0], 200)
        body, verifier2 = register_body("sync-ord-" + uid()[:8])
        self.assertEqual(call(base, "POST", "/v1/auth/register", body)[0], 201)
        token_2 = signin(base, verifier2, username=body["username"])["token"]
        pull(base, token_2)
        self.assertIn(("GET", "/v1/transcriptions", 4), server.request_log)
        self.assertNotIn(("GET", "/v1/transcriptions", 3), server.request_log[-1:])


if __name__ == "__main__":
    unittest.main()
