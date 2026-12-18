"""Replay of the contract sequence against the fake, for the break isolation table.

replay(base) runs the setup walks and the checks in contract order. Check
two is an incremental walk, so the no-cursor GET by session one that follows its
push is the one check five makes. It returns two maps keyed by step name:

verdict: the facts each check asserts (statuses and the booleans the check
    compares). A break must move the verdict of its own check only.
raw: every answer of the step, normalised so equal answers compare equal across
    runs: client ids and the account id become labels, change numbers, cursor
    values, stored_at, salts, wrapped blobs and frames are dropped.
"""

import re
import secrets

from sync_fake_client import TOMB_KEYS, b64, call, frame, register_body, uid
from sync_fake_core import PROBE_VERIFIER_B64, SYNC_CHECKS

STEPS = ("setup",) + tuple(SYNC_CHECKS)
DROPPED = {"token", "change", "stored_at", "encrypted", "salt", "wrapped_dek",
           "wrapped_box_privkey", "box_pubkey"}
PASSWORD_VERIFIER = PROBE_VERIFIER_B64


def _items(pages):
    return [item for page in pages if isinstance(page[1], dict) for item in page[1]["items"]]


def _ids(pages):
    return [item["client_id"] for item in _items(pages)]


class _Run:
    def __init__(self, base):
        self.base = base
        self.step = "setup"
        self.raw = {step: [] for step in STEPS}
        self.verdict = {}
        self.labels = {}
        self.acct = None

    def label(self, cid, name):
        self.labels[cid] = name
        return cid

    def norm(self, obj):
        if isinstance(obj, list):
            return [self.norm(part) for part in obj]
        if not isinstance(obj, dict):
            return obj
        out = {}
        for key, value in obj.items():
            if key in DROPPED:
                continue
            if key == "client_id":
                out[key] = self.labels.get(value, "other")
            elif key == "account_id":
                out[key] = "ACCT"
            elif key == "username":
                out[key] = "USER"
            elif key == "next":
                text = str(value).replace(str(self.acct), "ACCT")
                out[key] = re.sub(r"[0-9]+", "N", text)
            else:
                out[key] = self.norm(value)
        return out

    def do(self, method, path, body=None, token=None):
        status, answer, _ = call(self.base, method, path, body, token)
        self.raw[self.step].append((status, self.norm(answer)))
        return status, answer

    def pull(self, token, since=None):
        path = "/v1/transcriptions" + ("" if since is None else "?since=" + since)
        return self.do("GET", path, token=token)

    def walk(self, token, since=None):
        pages, cursor = [], since
        for _ in range(400):
            status, answer = self.pull(token, cursor)
            pages.append((status, answer))
            if status != 200 or not isinstance(answer, dict) or not answer["more"]:
                break
            cursor = answer["next"]
        return pages

    def push(self, token, cid, key_version=1, encrypted=None):
        body = {"client_id": cid, "key_version": key_version,
                "encrypted": frame() if encrypted is None else encrypted}
        return self.do("POST", "/v1/sync", body, token)[0]

    def play(self):
        self.do("POST", "/v1/auth/salt", {"username": "probe"})
        _, login_a = self.do("POST", "/v1/auth/login",
                             {"username": "probe", "auth_verifier": PASSWORD_VERIFIER})
        tok_a, self.acct = login_a["token"], login_a["account_id"]
        keys = {"wrapped_dek": b64(60), "wrapped_box_privkey": b64(60), "box_pubkey": b64(32)}
        key_status, key_answer = self.do("POST", "/v1/auth/keys", keys, tok_a)
        tok_b = self._sign_in()
        tok_c = self._sign_in()
        a_pages = self.walk(tok_a)
        b_pages = self.walk(tok_b)
        a_cursor = a_pages[-1][1]["next"]
        b_cursor = b_pages[-1][1]["next"]
        self.verdict["setup"] = (login_a and login_a.get("key_version") == 0,
                                 key_status, key_answer == {"key_version": 1},
                                 len(a_pages) >= 1, len(b_pages) >= 1)
        self.step = SYNC_CHECKS[0]
        cid1 = self.label(uid(), "id1")
        self.verdict[self.step] = (self.push(tok_a, cid1),)
        self.step = SYNC_CHECKS[1]
        again = self.push(tok_a, cid1)
        inc = self.walk(tok_a, a_cursor)
        self.verdict[self.step] = (again, _ids(inc).count(cid1))
        self.step = SYNC_CHECKS[2]
        self.verdict[self.step] = (self.push(tok_a, self.label(uid(), "lower"), 0),)
        self.step = SYNC_CHECKS[3]
        self.verdict[self.step] = (self.push(tok_a, self.label(uid(), "above"), 2),)
        self.step = SYNC_CHECKS[4]
        st5, body5 = self.pull(tok_a)
        is_page = isinstance(body5, dict)
        next_ok = is_page and re.fullmatch(r"%d-[0-9]+(-[0-9]+)?" % self.acct, body5["next"]) is not None
        full5 = self.walk(tok_a)
        self.verdict[self.step] = (st5, is_page, is_page and set(body5) == {"items", "next", "more"},
                                   next_ok, cid1 in _ids(full5))
        self.step = SYNC_CHECKS[5]
        bw = self.walk(tok_b, b_cursor)
        id1_live = any(i["client_id"] == cid1 and i["deleted"] is False and i["key_version"] == 1
                       for i in _items(bw))
        cid2 = self.label(uid(), "id2")
        b_cursor2 = bw[-1][1]["next"] if isinstance(bw[-1][1], dict) else None
        st_b = self.push(tok_b, cid2)
        a_inc = self.walk(tok_a, a_cursor)
        self.verdict[self.step] = (id1_live, st_b, cid2 in _ids(a_inc))
        self.step = SYNC_CHECKS[6]
        cid_del = self.label(uid(), "del")
        st_p = self.push(tok_a, cid_del)
        st_d = self.do("DELETE", "/v1/transcriptions/" + cid_del, None, tok_a)[0]
        bw7 = self.walk(tok_b, b_cursor2)
        tombs = [i for i in _items(bw7) if i["client_id"] == cid_del]
        tomb_ok = len(tombs) == 1 and tombs[0]["deleted"] is True and set(tombs[0]) == TOMB_KEYS
        a_live = self.walk(tok_a)
        b_cursor3 = bw7[-1][1]["next"] if isinstance(bw7[-1][1], dict) else None
        self.verdict[self.step] = (st_p, st_d, tomb_ok, cid_del not in _ids(a_live))
        self.step = SYNC_CHECKS[7]
        st_r = self.do("DELETE", "/v1/transcriptions/" + cid_del, None, tok_a)[0]
        unknown = self.label(uid(), "unknown")
        st_u = self.do("DELETE", "/v1/transcriptions/" + unknown, None, tok_a)[0]
        bw8 = self.walk(tok_b, b_cursor3)
        self.verdict[self.step] = (st_r, st_u, not any(c in _ids(bw8) for c in (cid_del, unknown)))
        self.step = SYNC_CHECKS[8]
        self.verdict[self.step] = self._refusals(tok_a, tok_b, cid1)
        self.step = SYNC_CHECKS[9]
        bulk = [self.label(uid(), "bulk-%d" % i) for i in range(101)]
        all204 = all(self.push(tok_a, cid) == 204 for cid in bulk)
        self.verdict[self.step] = self._cursor_walk(all204, tok_a, tok_b, b_cursor3, bulk)
        self.step = SYNC_CHECKS[10]
        c_pages = self.walk(tok_c)
        a_pages = self.walk(tok_a)
        set_c, set_a = set(_ids(c_pages)), set(_ids(a_pages))
        expected = {cid1, cid2} | set(bulk)
        never = {self.labels_id("lower"), self.labels_id("above"), cid_del, unknown}
        self.verdict[self.step] = (set_c == set_a, expected <= set_c, not (never & set_c),
                                   not any(i["deleted"] for i in _items(c_pages)))
        return self.verdict, self.raw

    def labels_id(self, name):
        return next(cid for cid, label in self.labels.items() if label == name)

    def _sign_in(self):
        self.do("POST", "/v1/auth/salt", {"username": "probe"})
        _, login = self.do("POST", "/v1/auth/login",
                           {"username": "probe", "auth_verifier": PASSWORD_VERIFIER})
        return login["token"]

    def _refusals(self, tok_a, tok_b, cid1):
        bad = uid()
        statuses = [
            self.do("DELETE", "/v1/transcriptions/" + bad[:-1], None, tok_a)[0],
            self.do("DELETE", "/v1/transcriptions/" + bad + "0", None, tok_a)[0],
            self.do("POST", "/v1/sync", {"client_id": uid(), "key_version": 1,
                                         "encrypted": frame()}, None)[0],
            self.do("POST", "/v1/sync", {"client_id": uid(), "key_version": 1,
                                         "encrypted": frame()}, b64(33)[:43])[0],
            self.do("GET", "/v1/transcriptions", None, None)[0],
            self.pull(tok_a, "garbage")[0],
            self.pull(tok_a, "0")[0],
            self.pull(tok_a, "%d-0" % (self.acct + 1))[0],
            self.do("POST", "/v1/sync", {"client_id": uid(), "key_version": 1,
                                         "encrypted": ""}, tok_a)[0],
            self.do("POST", "/v1/sync", {"client_id": uid(), "key_version": 1,
                                         "encrypted": "A*=="}, tok_a)[0],
            self.do("POST", "/v1/sync", {"client_id": uid(), "key_version": 1,
                                         "encrypted": "AA=="}, tok_a)[0],
            self.do("POST", "/v1/sync", {"client_id": uid(), "key_version": 1,
                                         "encrypted": frame(), "extra": 1}, tok_a)[0],
            self.do("POST", "/v1/sync", {"client_id": uid(), "key_version": "1",
                                         "encrypted": frame()}, tok_a)[0],
        ]
        iso = self._isolation(tok_a, cid1)
        return (tuple(statuses), iso)

    def _isolation(self, tok_a, cid1):
        sw0 = self.do("GET", "/v1/admin/registration-open", None, tok_a)
        put_on = self.do("PUT", "/v1/admin/registration-open", {"enabled": True}, tok_a)[0]
        body, ver2 = register_body("sync-iso-" + secrets.token_hex(4))
        reg = self.do("POST", "/v1/auth/register", body)[0]
        st_l, login2 = self.do("POST", "/v1/auth/login",
                               {"username": body["username"], "auth_verifier": ver2})
        p2 = self.pull(login2["token"])[1] if st_l == 200 else None
        token2 = login2.get("token") if isinstance(login2, dict) else None
        d2 = self.do("DELETE", "/v1/transcriptions/" + cid1, None, token2)[0]
        a_hold = cid1 in _ids(self.walk(tok_a))
        self.do("PUT", "/v1/admin/registration-open", {"enabled": False}, tok_a)
        return (sw0[0], put_on, reg, st_l, isinstance(p2, dict) and p2["items"] == [], d2, a_hold)

    def _cursor_walk(self, all204, tok_a, tok_b, b_cursor3, bulk):
        pages = self.walk(tok_a)
        ids = _ids(pages)
        bulk_set = set(bulk)
        once = all(ids.count(cid) == 1 for cid in bulk)
        pages_ok = len(pages) >= 2 and all(len(p[1]["items"]) <= 100
                                           for p in pages if isinstance(p[1], dict))
        forms = True
        for index, page in enumerate(pages):
            final = index == len(pages) - 1
            if final:
                forms = forms and page[1]["more"] is False and \
                    re.fullmatch(r"%d-[0-9]+" % self.acct, page[1]["next"]) is not None
            else:
                forms = forms and page[1]["more"] is True and \
                    re.fullmatch(r"%d-[0-9]+-[0-9]+" % self.acct, page[1]["next"]) is not None
        bpages = self.walk(tok_b, b_cursor3)
        bids = _ids(bpages)
        b_once = all(bids.count(cid) == 1 for cid in bulk_set)
        b_ok = len(bpages) >= 2 and all(len(p[1]["items"]) <= 100 for p in bpages)
        return (all204, once, pages_ok, forms, b_once, b_ok)


def replay(base):
    return _Run(base).play()
