"""Break reachability for the fake sync server.

Each probe runs its own calls against a fresh server, once with the named
break and once without. The break must move exactly the answer the probe
reads for that check, and the probe reads nothing else.
"""

import unittest

from sync_fake_core import PROBE_VERIFIER_B64
from sync_fake_client import (ServerCase, acct_of, b64, call, ids_of, keyed, pull,
                                  push, signin, uid, walk)


def _session(base):
    verifier = PROBE_VERIFIER_B64
    login = keyed(base, verifier)
    return login["token"], login, verifier


def _probe_stored(base):
    token, _, _ = _session(base)
    cid = uid()
    status = push(base, token, cid)
    return {"push": status, "stored": cid in ids_of(walk(base, token))}


def _probe_repeat(base):
    token, _, _ = _session(base)
    cid = uid()
    push(base, token, cid)
    again = push(base, token, cid)
    return {"again": again, "rows": ids_of(walk(base, token)).count(cid)}


def _probe_lower(base):
    token, _, _ = _session(base)
    return {"lower": push(base, token, uid(), key_version=0)}


def _probe_above(base):
    token, _, _ = _session(base)
    return {"above": push(base, token, uid(), key_version=2)}


def _probe_shape(base):
    token, _, _ = _session(base)
    push(base, token, uid())
    body = pull(base, token)[1]
    return {"shape": "list" if isinstance(body, list) else "page"}


def _probe_second(base):
    token, login, verifier = _session(base)
    cid = uid()
    push(base, token, cid)
    other = signin(base, verifier)["token"]
    page = pull(base, other, "%d-0" % acct_of(login))[1]
    return {"second_sees": cid in ids_of([page])}


def _probe_cursor_walk(base):
    token, _, _ = _session(base)
    for _ in range(101):
        push(base, token, uid())
    ids = ids_of(walk(base, token))
    return {"total": len(ids), "unique": len(set(ids))}


def _probe_resync(base):
    token, _, verifier = _session(base)
    for _ in range(101):
        push(base, token, uid())
    signin(base, verifier)
    third = signin(base, verifier)["token"]
    return {"third_total": len(ids_of(walk(base, third)))}


def _probe_applied(base):
    token, login, _ = _session(base)
    acct = acct_of(login)
    cid = uid()
    push(base, token, cid)
    deleted = call(base, "DELETE", "/v1/transcriptions/" + cid, token=token)[0]
    page = pull(base, token, "%d-0" % acct)[1]
    tombs = [i for i in page["items"] if i["client_id"] == cid and i["deleted"]]
    return {"delete": deleted, "tombstone": bool(tombs)}


def _probe_repeat_delete(base):
    token, _, _ = _session(base)
    cid = uid()
    push(base, token, cid)
    call(base, "DELETE", "/v1/transcriptions/" + cid, token=token)
    return {"again": call(base, "DELETE", "/v1/transcriptions/" + cid, token=token)[0]}


def _probe_refusals(base):
    token, _, _ = _session(base)
    short = call(base, "DELETE", "/v1/transcriptions/" + uid()[:-1], token=token)[0]
    return {"short_id": short}


class _Reach(ServerCase):
    def run_probe(self, probe, break_check=None):
        _, base = self.make(break_check=break_check)
        return probe(base)


class BreakReachPush(_Reach):
    def test_sync_push_stored_break_answers_200_and_keeps_the_row(self):
        self.assertEqual(self.run_probe(_probe_stored), {"push": 204, "stored": True})
        self.assertEqual(self.run_probe(_probe_stored, "sync-push-stored"),
                         {"push": 200, "stored": True})

    def test_sync_push_repeat_noop_break_stores_a_second_row(self):
        self.assertEqual(self.run_probe(_probe_repeat), {"again": 204, "rows": 1})
        self.assertEqual(self.run_probe(_probe_repeat, "sync-push-repeat-noop"),
                         {"again": 204, "rows": 2})

    def test_sync_push_lower_refused_break_answers_204(self):
        self.assertEqual(self.run_probe(_probe_lower), {"lower": 409})
        self.assertEqual(self.run_probe(_probe_lower, "sync-push-lower-refused"),
                         {"lower": 204})

    def test_sync_push_above_refused_break_answers_204(self):
        self.assertEqual(self.run_probe(_probe_above), {"above": 409})
        self.assertEqual(self.run_probe(_probe_above, "sync-push-above-refused"),
                         {"above": 204})


class BreakReachPull(_Reach):
    def test_sync_pull_first_page_break_answers_a_bare_list(self):
        self.assertEqual(self.run_probe(_probe_shape), {"shape": "page"})
        self.assertEqual(self.run_probe(_probe_shape, "sync-pull-first-page"),
                         {"shape": "list"})

    def test_sync_second_device_break_hides_the_push(self):
        self.assertEqual(self.run_probe(_probe_second), {"second_sees": True})
        self.assertEqual(self.run_probe(_probe_second, "sync-second-device-sees-push"),
                         {"second_sees": False})

    def test_sync_pull_cursor_walk_break_repeats_a_record(self):
        self.assertEqual(self.run_probe(_probe_cursor_walk), {"total": 101, "unique": 101})
        self.assertEqual(self.run_probe(_probe_cursor_walk, "sync-pull-cursor-walk"),
                         {"total": 102, "unique": 101})

    def test_sync_full_resync_break_omits_records_after_page_one(self):
        self.assertEqual(self.run_probe(_probe_resync), {"third_total": 101})
        self.assertEqual(self.run_probe(_probe_resync, "sync-full-resync"),
                         {"third_total": 100})


class BreakReachDelete(_Reach):
    def test_sync_delete_applied_break_drops_the_tombstone(self):
        self.assertEqual(self.run_probe(_probe_applied),
                         {"delete": 204, "tombstone": True})
        self.assertEqual(self.run_probe(_probe_applied, "sync-delete-applied"),
                         {"delete": 204, "tombstone": False})

    def test_sync_delete_repeat_noop_break_answers_404(self):
        self.assertEqual(self.run_probe(_probe_repeat_delete), {"again": 204})
        self.assertEqual(self.run_probe(_probe_repeat_delete, "sync-delete-repeat-noop"),
                         {"again": 404})

    def test_sync_refusals_break_answers_204_for_a_short_id(self):
        self.assertEqual(self.run_probe(_probe_refusals), {"short_id": 400})
        self.assertEqual(self.run_probe(_probe_refusals, "sync-refusals"),
                         {"short_id": 204})


if __name__ == "__main__":
    unittest.main()
