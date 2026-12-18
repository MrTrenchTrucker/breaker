"""Admin tests for the fake sync server: the registration switch, register, and knobs.

The switch and register answers, then the constructor knobs (key_version,
admin, fail_restore, rate_limit, registration_open) and the request log.
"""

import unittest

from sync_fake import FakeSyncServer
from sync_fake_core import PROBE_VERIFIER_B64
from sync_fake_client import (CHECK_NAMES, ServerCase, b64, call, frame, keyed, pull,
                              push, register_body, signin, uid)


def _switch(base, token, enabled):
    return call(base, "PUT", "/v1/admin/registration-open", {"enabled": enabled}, token=token)


class RegistrationRules(ServerCase):
    def setUp(self):
        self.server, self.base = self.make()
        self.verifier = PROBE_VERIFIER_B64
        self.admin = signin(self.base, self.verifier)["token"]

    def test_switch_is_closed_by_default_and_round_trips(self):
        status, body, _ = call(self.base, "GET", "/v1/admin/registration-open",
                               token=self.admin)
        self.assertEqual((status, body), (200, {"enabled": False}))
        self.assertEqual(_switch(self.base, self.admin, True)[:2], (200, {"enabled": True}))
        status, body, _ = call(self.base, "GET", "/v1/admin/registration-open",
                               token=self.admin)
        self.assertEqual((status, body), (200, {"enabled": True}))
        status, body, _ = call(self.base, "PUT", "/v1/admin/registration-open",
                               {"enabled": "yes"}, token=self.admin)
        self.assertEqual((status, body["error"]), (400, "bad_request"))
        self.assertEqual(_switch(self.base, self.admin, False)[:2], (200, {"enabled": False}))

    def test_switch_refuses_no_token_and_accepts_an_admin_agent(self):
        self.assertEqual(call(self.base, "GET", "/v1/admin/registration-open")[0], 401)
        status, body, _ = call(self.base, "GET", "/v1/admin/registration-open",
                               token=self.agent())
        self.assertEqual((status, body), (200, {"enabled": False}))

    def test_register_is_refused_while_closed(self):
        body, _ = register_body("sync-closed-" + uid()[:8])
        status, answer, _ = call(self.base, "POST", "/v1/auth/register", body)
        self.assertEqual(status, 403)
        self.assertEqual(answer["error"], "registration_closed")

    def test_open_registration_creates_a_user_without_a_token(self):
        _switch(self.base, self.admin, True)
        name = "sync-iso-" + uid()[:8]
        body, verifier = register_body(name)
        status, answer, _ = call(self.base, "POST", "/v1/auth/register", body)
        self.assertEqual(status, 201)
        self.assertEqual(answer, {"username": name, "role": "user"})
        taken, _ = register_body(name.upper())
        status, answer, _ = call(self.base, "POST", "/v1/auth/register", taken)
        self.assertEqual((status, answer["error"]), (409, "username_taken"))
        self.assertEqual(signin(self.base, verifier, username=name)["role"], "user")

    def test_register_field_checks_answer_400_and_ignore_a_stray_install_code(self):
        _switch(self.base, self.admin, True)
        name = "sync-field-" + uid()[:8]
        body, _ = register_body(name)
        body["salt"] = b64(15)
        self.assertEqual(call(self.base, "POST", "/v1/auth/register", body)[0], 400)
        body, _ = register_body(name)
        body["kdf_version"] = 2
        self.assertEqual(call(self.base, "POST", "/v1/auth/register", body)[0], 400)
        body, _ = register_body("bad name")
        self.assertEqual(call(self.base, "POST", "/v1/auth/register", body)[0], 400)
        body, _ = register_body(name)
        body["bogus"] = 1
        self.assertEqual(call(self.base, "POST", "/v1/auth/register", body)[0], 400)
        body, _ = register_body(name)
        body["install_code"] = "wrong"
        self.assertEqual(call(self.base, "POST", "/v1/auth/register", body)[0], 201)


class KnobRules(ServerCase):
    def test_key_version_two_account_is_already_keyed(self):
        _, base = self.make(key_version=2)
        body = signin(base, PROBE_VERIFIER_B64)
        self.assertEqual(body["key_version"], 2)
        self.assertIsNotNone(body["wrapped_dek"])
        token = body["token"]
        keys = {"wrapped_dek": b64(60), "wrapped_box_privkey": b64(60), "box_pubkey": b64(32)}
        self.assertEqual(call(base, "POST", "/v1/auth/keys", keys, token=token)[0], 409)
        cid = uid()
        self.assertEqual(push(base, token, cid, key_version=1), 409)
        self.assertEqual(push(base, token, cid, key_version=2), 204)

    def test_admin_false_gives_user_role_and_refuses_the_switch(self):
        _, base = self.make(admin=False)
        body = signin(base, PROBE_VERIFIER_B64)
        self.assertEqual(body["role"], "user")
        status, answer, _ = call(base, "GET", "/v1/admin/registration-open",
                                 token=body["token"])
        self.assertEqual((status, answer["error"]), (403, "forbidden"))

    def test_fail_restore_answers_500_on_the_second_put(self):
        server, base = self.make(fail_restore=True)
        token = signin(base, PROBE_VERIFIER_B64)["token"]
        self.assertEqual(_switch(base, token, True)[0], 200)
        self.assertEqual(_switch(base, token, False)[0], 500)
        self.assertTrue(server.registration_open, "the failed restore changed the switch")

    def test_rate_limit_answers_429_with_retry_after_and_deletes_pass(self):
        _, base = self.make(rate_limit=2)
        token = keyed(base, PROBE_VERIFIER_B64)["token"]
        self.assertEqual(push(base, token, uid()), 204)
        self.assertEqual(push(base, token, uid()), 204)
        cid = uid()
        body = {"client_id": cid, "key_version": 1, "encrypted": frame()}
        status, answer, headers = call(base, "POST", "/v1/sync", body, token=token)
        self.assertEqual(status, 429)
        self.assertTrue(headers.get("Retry-After"), "no Retry-After header")
        self.assertEqual(answer["error"], "rate_limited")
        self.assertEqual(call(base, "DELETE", "/v1/transcriptions/" + cid, token=token)[0], 204)

    def test_registration_open_knob_sets_the_switch(self):
        server, base = self.make(registration_open=True)
        token = signin(base, PROBE_VERIFIER_B64)["token"]
        status, answer, _ = call(base, "GET", "/v1/admin/registration-open", token=token)
        self.assertEqual((status, answer), (200, {"enabled": True}))
        self.assertTrue(server.registration_open)

    def test_requests_log_keeps_method_and_path_only(self):
        server, base = self.make()
        token = keyed(base, PROBE_VERIFIER_B64)["token"]
        pull(base, token, "0")
        self.assertIn(("GET", "/v1/transcriptions"), server.requests)
        self.assertTrue(all(token not in str(entry) for entry in server.requests),
                        "a token reached the request log")

    def test_probe_account_exists_before_any_request(self):
        server, _ = self.make()
        self.assertIn("probe", server.accounts)

    def test_unknown_break_name_raises_value_error(self):
        with self.assertRaises(ValueError):
            FakeSyncServer(break_check="not-a-check")

    def test_sync_checks_tuple_matches_the_contract_order(self):
        from sync_fake import SYNC_CHECKS
        self.assertEqual(SYNC_CHECKS, CHECK_NAMES)


if __name__ == "__main__":
    unittest.main()
