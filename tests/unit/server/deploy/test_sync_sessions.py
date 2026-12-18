"""Session shapes of one all-right run, read from the fake's request log.

A wrapper around the shared http helper records every call and its answer in order. The
fake logs every request with its session ordinal in the same order, so the two logs line
up index by index. Each test pins one part of the walk each device makes.
"""

import base64
import contextlib
import io
import re
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from test_sync_e2e_script import (PASSWORD, STUB_HELPER_SRC, STUB_VERIFIER, FakeSyncServer,
                                  _write_helper)
import prove_account_lib as lib  # noqa: E402
import prove_sync_e2e as e2e  # noqa: E402
import prove_sync_lib as sl  # noqa: E402

SWITCH = "/v1/admin/registration-open"
SYNC = "/v1/sync"
SINCE_FORM = re.compile(r"[0-9]+-[0-9]+(-[0-9]+)?")
INCREMENTAL_FORM = re.compile(r"[0-9]+-[0-9]+")
PUSHES_PER_RUN = 114


def since_of(path):
    return path.split("?since=", 1)[1] if "?since=" in path else None


def frame_length(text):
    return len(base64.b64decode(text, validate=True))


class OneRunOfTheWalk(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        helper = _write_helper(Path(cls.tmp.name), STUB_HELPER_SRC, "helper.py")
        cls.calls = []
        real_http = lib.http

        def recording(base, method, path, body=None, token=None):
            status, answer = real_http(base, method, path, body, token)
            cls.calls.append({"method": method, "path": path, "body": body, "token": token,
                              "status": status, "answer": answer})
            return status, answer

        cls.fake = FakeSyncServer(key_version=0, probe_verifier=STUB_VERIFIER)
        base = cls.fake.start()
        cls.session = sl.Session(base, helper, "probe", PASSWORD)
        out = io.StringIO()
        try:
            with mock.patch.object(lib, "http", recording), contextlib.redirect_stdout(out):
                cls.code = e2e.execute(cls.session, [])
        finally:
            cls.fake.stop()
        cls.out = out.getvalue()
        cls.log = cls.fake.request_log
        cls.account_id = cls.fake.accounts["probe"]["account_id"]
        cls.tokens = cls.session.tokens

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def paths_of(self, token):
        return [c for c in self.calls if c["token"] == token]

    def test_the_run_passes_and_the_two_logs_line_up(self):
        self.assertEqual(self.code, 0)
        self.assertIn("RESULT PASS", self.out.splitlines())
        self.assertEqual(len(self.calls), len(self.log))
        for call, (method, path, _) in zip(self.calls, self.log):
            self.assertEqual((call["method"], call["path"].partition("?")[0]), (method, path))

    def test_each_token_keeps_one_ordinal_and_the_device_order_holds(self):
        ordinals = {}
        for call, (_, _, ordinal) in zip(self.calls, self.log):
            if call["token"] is not None:
                ordinals.setdefault(call["token"], set()).add(ordinal)
        for token, found in ordinals.items():
            self.assertEqual(len(found), 1, "a token made calls under two ordinals")
        self.assertEqual(ordinals.get(self.tokens["A"]), {1})
        self.assertEqual(ordinals.get(self.tokens["B"]), {2})
        self.assertEqual(ordinals.get(self.tokens["C"]), {3})
        extra = [found for token, found in ordinals.items()
                 if token not in self.tokens.values() and found != {0}]
        self.assertEqual(extra, [{4}])

    def test_device_c_walks_only_at_the_end_with_one_opening_pull(self):
        c_token = self.tokens["C"]
        c_index = [i for i, call in enumerate(self.calls) if call["token"] == c_token]
        self.assertGreaterEqual(len(c_index), 2)
        self.assertEqual(c_index, list(range(c_index[0], c_index[0] + len(c_index))))
        self.assertTrue(all(self.calls[i]["method"] == "GET" for i in c_index))
        self.assertIsNone(since_of(self.calls[c_index[0]]["path"]))
        self.assertTrue(all(since_of(self.calls[i]["path"]) for i in c_index[1:]))
        after = self.calls[c_index[-1] + 1:]
        self.assertTrue(after)
        self.assertTrue(all(call["token"] == self.tokens["A"] for call in after))

    def test_the_walk_after_the_repeat_push_is_incremental_before_any_no_cursor_get(self):
        a_token = self.tokens["A"]
        push_at = next(i for i, c in enumerate(self.calls)
                       if c["method"] == "POST" and c["path"] == SYNC)
        a_gets = [i for i in range(push_at + 1, len(self.calls))
                  if self.calls[i]["token"] == a_token and self.calls[i]["method"] == "GET"]
        self.assertIsNotNone(since_of(self.calls[a_gets[0]]["path"]))
        no_cursor = next(i for i in a_gets if since_of(self.calls[i]["path"]) is None)
        self.assertGreater(no_cursor, a_gets[0])
        between = [i for i in a_gets if a_gets[0] <= i < no_cursor]
        self.assertTrue(all(since_of(self.calls[i]["path"]) for i in between))
        opening = since_of(self.calls[a_gets[0]]["path"])
        self.assertTrue(opening.startswith("%d-" % self.account_id))
        self.assertIsNotNone(INCREMENTAL_FORM.fullmatch(opening))

    def test_cursors_are_passed_back_verbatim_and_never_bare(self):
        refusals = {"garbage", "0", "%d-0" % (self.account_id + 1)}
        seen_next, problems, refused = set(), [], []
        for call in self.calls:
            value = since_of(call["path"])
            if value is not None:
                if value in refusals:
                    refused.append(value)
                elif not SINCE_FORM.fullmatch(value) or value not in seen_next:
                    problems.append(call["path"].partition("?")[0])
            answer = call["answer"]
            if call["method"] == "GET" and isinstance(answer, dict) \
                    and isinstance(answer.get("next"), str):
                seen_next.add(answer["next"])
        self.assertEqual(problems, [])
        self.assertEqual(sorted(refused), sorted(refusals))

    def test_every_push_at_key_version_one_carries_a_long_frame(self):
        lengths = [frame_length(c["body"]["encrypted"]) for c in self.calls
                   if c["method"] == "POST" and c["path"] == SYNC and c["status"] != 400
                   and c["body"]["key_version"] >= 1]
        self.assertGreaterEqual(len(lengths), 100)
        self.assertTrue(all(n >= 28 for n in lengths))

    def test_the_push_count_of_a_run_is_fixed(self):
        pushes = [c for c in self.calls if c["method"] == "POST" and c["path"] == SYNC]
        self.assertEqual(len(pushes), PUSHES_PER_RUN)

    def test_account_two_makes_one_pull_and_one_delete(self):
        extra = [c for c, (_, _, ordinal) in zip(self.calls, self.log) if ordinal == 4]
        self.assertEqual([c["method"] for c in extra], ["GET", "DELETE"])
        self.assertIsNone(since_of(extra[0]["path"]))

    def test_the_switch_is_read_then_written_twice_by_session_one(self):
        switch = [c for c in self.calls if c["path"].partition("?")[0] == SWITCH]
        self.assertEqual([c["method"] for c in switch], ["GET", "PUT", "PUT"])
        self.assertTrue(all(c["token"] == self.tokens["A"] for c in switch))

    def test_session_two_shape_after_its_setup_walk(self):
        seq = self.paths_of(self.tokens["B"])
        self.assertEqual(seq[0]["method"], "GET")
        self.assertIsNone(since_of(seq[0]["path"]))
        rest = seq[1:]
        methods = [c["method"] for c in rest]
        self.assertEqual(methods.count("POST"), 1)
        at = methods.index("POST")
        self.assertEqual(rest[at]["path"], SYNC)
        before, after = rest[:at], rest[at + 1:]
        self.assertEqual(len(before), 1)
        self.assertTrue(all(c["method"] == "GET" and since_of(c["path"]) for c in before + after))
        self.assertGreaterEqual(len(after), 4)


class WrongVerifierAtSetup(unittest.TestCase):
    """A verifier the fake does not hold is refused at login, and setup names that refusal."""

    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.helper = _write_helper(Path(cls.tmp.name), STUB_HELPER_SRC, "helper.py")

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def test_setup_fails_with_the_login_reason_when_the_verifier_is_wrong(self):
        fake = FakeSyncServer()
        base = fake.start()
        self.addCleanup(fake.stop)
        session = sl.Session(base, self.helper, "probe", PASSWORD)
        self.assertEqual(sl.setup(session), "login A answered HTTP 401")


if __name__ == "__main__":
    unittest.main()
