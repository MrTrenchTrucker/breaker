"""Rule tests for the fake sync server: sign-in, keys, push, pull and delete.

Each test pins one answer the sync server gives. Shared helpers come from
sync_fake_client; the registration switch and the knobs are in test_sync_fake_admin.
"""

import base64
import unittest

from sync_fake_client import (LIVE_KEYS, LOGIN_KEYS, TOMB_KEYS, ServerCase, acct_of,
                              b64, call, frame, ids_of, items_by_id, keyed, pull,
                              push, signin, uid, walk)
from sync_fake_core import PROBE_VERIFIER_B64


class SaltAndLoginRules(ServerCase):
    def setUp(self):
        self.server, self.base = self.make()
        self.verifier = PROBE_VERIFIER_B64

    def test_salt_for_unknown_name_answers_404(self):
        status, _, _ = call(self.base, "POST", "/v1/auth/salt",
                            {"username": "nobody-" + uid()[:8]})
        self.assertEqual(status, 404)

    def test_salt_answer_members_and_size(self):
        status, body, _ = call(self.base, "POST", "/v1/auth/salt", {"username": "probe"})
        self.assertEqual(status, 200)
        self.assertEqual(set(body), {"salt", "kdf_params", "kdf_version"})
        self.assertEqual(len(base64.b64decode(body["salt"], validate=True)), 16)

    def test_login_refuses_bad_verifier_shapes_with_401(self):
        call(self.base, "POST", "/v1/auth/salt", {"username": "probe"})
        for verifier in ("!!! not base64 !!!", b64(31)):
            status, _, _ = call(self.base, "POST", "/v1/auth/login",
                                {"username": "probe", "auth_verifier": verifier})
            self.assertEqual(status, 401)

    def test_login_refuses_any_verifier_but_the_probe_verifier(self):
        status, _, _ = call(self.base, "POST", "/v1/auth/login",
                            {"username": "probe", "auth_verifier": b64(32)})
        self.assertEqual(status, 401)
        signin(self.base, self.verifier)

    def test_login_answer_members_and_keyless_values(self):
        body = signin(self.base, self.verifier)
        self.assertEqual(set(body), LOGIN_KEYS)
        self.assertEqual(body["role"], "admin")
        self.assertEqual(body["key_version"], 0)
        self.assertIsNone(body["wrapped_dek"])
        self.assertIs(type(body["account_id"]), int)

    def test_each_login_issues_its_own_token(self):
        one = signin(self.base, self.verifier)["token"]
        two = signin(self.base, self.verifier)["token"]
        self.assertTrue(one and two and one != two, "a login did not issue a new token")

    def test_unknown_name_login_answers_401(self):
        status, _, _ = call(self.base, "POST", "/v1/auth/login",
                            {"username": "nobody", "auth_verifier": self.verifier})
        self.assertEqual(status, 401)


class SyncRules(ServerCase):
    def setUp(self):
        self.server, self.base = self.make()
        self.verifier = PROBE_VERIFIER_B64

    def test_keys_bootstrap_answers_once(self):
        token = signin(self.base, self.verifier)["token"]
        keys = {"wrapped_dek": b64(60), "wrapped_box_privkey": b64(60), "box_pubkey": b64(32)}
        status, body, _ = call(self.base, "POST", "/v1/auth/keys", keys, token=token)
        self.assertEqual((status, body), (200, {"key_version": 1}))
        status, _, _ = call(self.base, "POST", "/v1/auth/keys", keys, token=token)
        self.assertEqual(status, 409)

    def test_keys_text_lengths_are_exact(self):
        token = signin(self.base, self.verifier)["token"]
        short = {"wrapped_dek": b64(10), "wrapped_box_privkey": b64(60), "box_pubkey": b64(32)}
        status, _, _ = call(self.base, "POST", "/v1/auth/keys", short, token=token)
        self.assertEqual(status, 400)

    def test_session_routes_refuse_agent_with_403_and_unknown_with_401(self):
        token = signin(self.base, self.verifier)["token"]
        agent, cid = self.agent(), uid()
        keys = {"wrapped_dek": b64(60), "wrapped_box_privkey": b64(60), "box_pubkey": b64(32)}
        self.assertEqual(call(self.base, "POST", "/v1/auth/keys", keys, token=agent)[0], 403)
        self.assertEqual(push(self.base, agent, cid), 403)
        self.assertEqual(call(self.base, "DELETE", "/v1/transcriptions/" + cid,
                              token=agent)[0], 403)
        self.assertEqual(push(self.base, None, cid), 401)
        self.assertEqual(push(self.base, token + "x", cid), 401)

    def test_frame_check_at_key_version_one(self):
        token = keyed(self.base, self.verifier)["token"]
        self.assertEqual(push(self.base, token, uid(), encrypted="AA=="), 400)
        self.assertEqual(push(self.base, token, uid(), encrypted=b64(27)), 400)
        self.assertEqual(push(self.base, token, uid(), encrypted=b64(28)), 204)

    def test_key_version_zero_body_is_not_decoded(self):
        token = signin(self.base, self.verifier)["token"]
        self.assertEqual(push(self.base, token, uid(), key_version=0, encrypted="AA=="), 204)

    def test_malformed_push_bodies_answer_400(self):
        token = keyed(self.base, self.verifier)["token"]
        self.assertEqual(push(self.base, token, uid(), encrypted="A*=="), 400)
        self.assertEqual(push(self.base, token, uid(), encrypted=""), 400)
        self.assertEqual(push(self.base, token, uid(), key_version="1"), 400)
        body = {"client_id": uid(), "key_version": 1, "encrypted": frame(), "extra": 1}
        self.assertEqual(call(self.base, "POST", "/v1/sync", body, token=token)[0], 400)
        body = {"client_id": uid(), "key_version": 1, "encrypted": frame(), "resave": "yes"}
        self.assertEqual(call(self.base, "POST", "/v1/sync", body, token=token)[0], 400)

    def test_repeat_push_at_the_same_version_is_a_noop(self):
        token = keyed(self.base, self.verifier)["token"]
        cid = uid()
        self.assertEqual(push(self.base, token, cid), 204)
        self.assertEqual(push(self.base, token, cid), 204)
        self.assertEqual(ids_of(walk(self.base, token)).count(cid), 1,
                         "the repeat push stored a second row")

    def test_lower_and_above_versions_answer_409(self):
        token = keyed(self.base, self.verifier)["token"]
        self.assertEqual(push(self.base, token, uid(), key_version=0), 409)
        self.assertEqual(push(self.base, token, uid(), key_version=2), 409)

    def test_above_version_judges_the_frame_before_the_store(self):
        token = keyed(self.base, self.verifier)["token"]
        self.assertEqual(push(self.base, token, uid(), key_version=2, encrypted="AA=="), 400)

    def test_delete_refuses_bad_ids_and_answers_repeats_204(self):
        token = keyed(self.base, self.verifier)["token"]
        cid = uid()
        self.assertEqual(call(self.base, "DELETE", "/v1/transcriptions/" + cid[:-1],
                              token=token)[0], 400)
        self.assertEqual(call(self.base, "DELETE", "/v1/transcriptions/" + cid + "0",
                              token=token)[0], 400)
        self.assertEqual(call(self.base, "DELETE", "/v1/transcriptions/" + uid(),
                              token=token)[0], 204)
        push(self.base, token, cid)
        for _ in range(2):
            self.assertEqual(call(self.base, "DELETE", "/v1/transcriptions/" + cid,
                                  token=token)[0], 204)

    def test_pull_refuses_bare_numbers_and_garbage_with_400(self):
        token = keyed(self.base, self.verifier)["token"]
        self.assertEqual(pull(self.base, token, "0")[0], 400)
        self.assertEqual(pull(self.base, token, "garbage")[0], 400)

    def test_pull_refuses_a_cursor_of_another_account_with_400(self):
        body = keyed(self.base, self.verifier)
        self.assertEqual(pull(self.base, body["token"], "%d-0" % (acct_of(body) + 1))[0], 400)

    def test_pull_accepts_an_incremental_cursor(self):
        body = keyed(self.base, self.verifier)
        status, page, _ = pull(self.base, body["token"], "%d-0" % acct_of(body))
        self.assertEqual(status, 200)
        self.assertEqual(set(page), {"items", "next", "more"})

    def test_page_members_on_a_short_page(self):
        token = keyed(self.base, self.verifier)["token"]
        push(self.base, token, uid())
        status, page, _ = pull(self.base, token)
        self.assertEqual(status, 200)
        self.assertEqual(set(page), {"items", "next", "more"})
        self.assertFalse(page["more"])

    def test_next_form_on_a_short_page_is_the_incremental_head(self):
        body = keyed(self.base, self.verifier)
        acct = acct_of(body)
        push(self.base, body["token"], uid())
        page = pull(self.base, body["token"])[1]
        self.assertRegex(page["next"], r"^%d-[0-9]+$" % acct)

    def test_live_item_members_on_the_no_cursor_page(self):
        token = keyed(self.base, self.verifier)["token"]
        cid = uid()
        push(self.base, token, cid)
        live = items_by_id(pull(self.base, token)[1])[cid]
        self.assertEqual(set(live), LIVE_KEYS)
        self.assertIs(live["deleted"], False)
        self.assertEqual(live["key_version"], 1)

    def test_tombstone_members_on_an_incremental_page(self):
        body = keyed(self.base, self.verifier)
        token, acct, cid = body["token"], acct_of(body), uid()
        push(self.base, token, cid)
        self.assertEqual(call(self.base, "DELETE", "/v1/transcriptions/" + cid,
                              token=token)[0], 204)
        tomb = items_by_id(pull(self.base, token, "%d-0" % acct)[1])[cid]
        self.assertEqual(set(tomb), TOMB_KEYS)
        self.assertIs(tomb["deleted"], True)

    def test_no_cursor_pull_keeps_tombstones_out(self):
        token = keyed(self.base, self.verifier)["token"]
        cid = uid()
        push(self.base, token, cid)
        call(self.base, "DELETE", "/v1/transcriptions/" + cid, token=token)
        self.assertNotIn(cid, ids_of([pull(self.base, token)[1]]))

    def test_second_session_sees_the_push(self):
        body = keyed(self.base, self.verifier)
        other = signin(self.base, self.verifier)["token"]
        cid = uid()
        push(self.base, body["token"], cid)
        page = pull(self.base, other, "%d-0" % acct_of(body))[1]
        self.assertIn(cid, ids_of([page]))

    def test_walk_of_101_records_holds_each_record_once(self):
        token = keyed(self.base, self.verifier)["token"]
        cids = [uid() for _ in range(101)]
        for cid in cids:
            self.assertEqual(push(self.base, token, cid), 204, "a push is refused")
        pages = walk(self.base, token)
        self.assertGreaterEqual(len(pages), 2)
        self.assertEqual(len(pages[0]["items"]), 100, "a full page is not 100 records")
        self.assertTrue(all(len(page["items"]) <= 100 for page in pages))
        ids = ids_of(pages)
        self.assertEqual(len(ids), len(set(ids)))
        self.assertTrue(set(ids) == set(cids), "the walk did not hold the pushed records")

    def test_walk_cursor_forms_for_listing_and_incremental_pages(self):
        body = keyed(self.base, self.verifier)
        token, acct = body["token"], acct_of(body)
        cids = [uid() for _ in range(101)]
        for cid in cids:
            self.assertEqual(push(self.base, token, cid), 204, "a push is refused")
        pages = walk(self.base, token)
        for page in pages[:-1]:
            self.assertTrue(page["more"])
            self.assertRegex(page["next"], r"^%d-[0-9]+-[0-9]+$" % acct)
        self.assertFalse(pages[-1]["more"])
        self.assertRegex(pages[-1]["next"], r"^%d-[0-9]+$" % acct)
        other = signin(self.base, self.verifier)["token"]
        inc = ids_of(walk(self.base, other, "%d-0" % acct))
        self.assertTrue(set(inc) == set(cids), "the incremental walk missed records")


if __name__ == "__main__":
    unittest.main()
