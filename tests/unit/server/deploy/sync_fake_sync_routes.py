"""sync_fake_sync_routes.py - the fake's push, pull and delete routes.

Push checks in this order: the user session (401, 403), the per-account push
count (429), the body shape (400), client_id, key_version, encrypted and, at
key_version 1 and above, the frame (400), and then the store (409 above or lower,
204 otherwise). Pull answers the page object for a no-cursor page, a listing
cursor or an incremental cursor; a bare number and a foreign cursor are 400.
Delete answers 204 for live, unknown and repeat ids and 400 for a
non-canonical id, and a live row becomes a tombstone that is kept.
Under the kept break a refused push still answers 409 and is kept as a tombstone.
Cursor parts are 1 to 19 digits, as the real pattern says; any other rule of the real
cursor parser, such as a leading-zero rule or a value range, is not modelled.
"""

import time

from sync_fake_core import (INCREMENTAL_RE, KEPT_BREAK, LISTING_RE, PAGE_SIZE,
                            RETRY_AFTER_SECONDS, decoded_length, is_canonical_uuid)

BODY_SHAPE = ("request body must be one JSON object with exactly the keys "
              "client_id, key_version and encrypted")
ENCRYPTED_MSG = "encrypted must be non-empty standard base64 with correct padding"
LOWER_MSG = "A lower key_version is refused for this client_id"
ABOVE_MSG = "key_version is above the account's current key_version"
CURSOR_MSG = "The cursor is invalid: check its account tag and pattern"


def _stamp():
    return time.strftime("%Y-%m-%dT%H:%M:%S", time.gmtime()) + ".000Z"


class SyncRoutes:
    """The sync route methods; self is the composed handler."""

    def _push(self, path, query, body):
        account = self._session()
        if account is None:
            return
        with self.state.lock:
            account["pushes"] += 1
            pushes = account["pushes"]
        limit = self.state.rate_limit
        if limit is not None and pushes > limit:
            self._send(429, {"error": "rate_limited", "message": "Too many requests."},
                       {"Retry-After": RETRY_AFTER_SECONDS})
            return
        if not self._exact_keys(body, ["client_id", "key_version", "encrypted"],
                                tolerated=["resave"]):
            self._send(400, {"error": "bad_request", "message": BODY_SHAPE})
            return
        resave = body.get("resave", False)
        if not isinstance(resave, bool):
            self._send(400, {"error": "bad_request", "message": BODY_SHAPE})
            return
        client_id, key_version, encrypted = body["client_id"], body["key_version"], body["encrypted"]
        if not is_canonical_uuid(client_id):
            self._send(400, {"error": "bad_request",
                             "message": "client_id must be a lowercase canonical UUID"})
            return
        if isinstance(key_version, bool) or not isinstance(key_version, int) \
                or not 0 <= key_version <= 2147483647:
            self._send(400, {"error": "bad_request",
                             "message": "key_version must be an integer from 0 to 2147483647"})
            return
        size = decoded_length(encrypted)
        if size is None or (key_version >= 1 and size < 28):
            self._send(400, {"error": "bad_request", "message": ENCRYPTED_MSG})
            return
        ordinal = self._ordinal()
        code, message = self._store(account, client_id, key_version, encrypted, resave)
        if code == 409 and self.state.break_check == KEPT_BREAK:
            with self.state.lock:
                kept = self._fields(client_id, key_version, encrypted)
                kept["deleted"] = True
                account["rows"].append(kept)
        if code == 204:
            with self.state.lock:
                if ordinal == 1:
                    self.state.a_accepted = True
                if self.state.break_check == "sync-push-stored" and not self.state.stored_once:
                    self.state.stored_once = True
                    code = 200
        self._send(code, None if message is None else {"error": "conflict", "message": message})

    def _refusal(self, name, message):
        """A refused push: the break named for this check answers 204, otherwise 409."""
        if self.state.break_check == name:
            return 204, None
        return 409, message

    def _store(self, account, client_id, key_version, encrypted, resave):
        brk = self.state.break_check
        with self.state.lock:
            if key_version > account["key_version"]:
                return self._refusal("sync-push-above-refused", ABOVE_MSG)
            rows = account["rows"]
            row = next((r for r in rows if r["client_id"] == client_id), None)
            if row is None:
                if key_version < account["key_version"]:
                    return self._refusal("sync-push-lower-refused", LOWER_MSG)
                rows.append(self._fields(client_id, key_version, encrypted))
                return 204, None
            if row["deleted"]:
                if not resave:
                    return 204, None
                if key_version < account["key_version"]:
                    return self._refusal("sync-push-lower-refused", LOWER_MSG)
                row.update(self._fields(client_id, key_version, encrypted))
                return 204, None
            if row["key_version"] == key_version:
                if brk == "sync-push-repeat-noop":
                    rows.append(self._fields(client_id, key_version, encrypted))
                return 204, None
            if row["key_version"] > key_version:
                return self._refusal("sync-push-lower-refused", LOWER_MSG)
            row.update(self._fields(client_id, key_version, encrypted))
            return 204, None

    def _fields(self, client_id, key_version, encrypted):
        return {"client_id": client_id, "key_version": key_version,
                "encrypted": encrypted, "stored_at": _stamp(), "deleted": False,
                "change": self.state.next_change()}

    def _parse_cursor(self, account, since):
        """None without a cursor; a tuple for a valid one; False when refused."""
        if since is None:
            return None
        match = LISTING_RE.fullmatch(since)
        if match:
            acct, position, head = (int(part) for part in match.groups())
            if acct != account["account_id"] or not 1 <= position < head:
                return False
            return ("listing", position, head)
        match = INCREMENTAL_RE.fullmatch(since)
        if match:
            acct, change_no = (int(part) for part in match.groups())
            if acct != account["account_id"]:
                return False
            return ("incremental", change_no)
        return False

    def _pull(self, path, query, body):
        account = self._session()
        if account is None:
            return
        token, brk, ordinal = self._bearer(), self.state.break_check, self._ordinal()
        cursor = self._parse_cursor(account, self._query(query).get("since"))
        if cursor is False:
            self._send(400, {"error": "bad_request", "message": CURSOR_MSG})
            return
        with self.state.lock:
            head = self.state.change
            rows = sorted(account["rows"], key=lambda row: row["change"])
        if cursor is None:
            picked = [r for r in rows if not r["deleted"]]
        elif cursor[0] == "listing":
            picked = [r for r in rows if not r["deleted"] and cursor[1] < r["change"] <= cursor[2]]
        else:
            picked = [r for r in rows if r["change"] > cursor[1]]
        if brk == "sync-second-device-sees-push" and ordinal == 2 and cursor is not None \
                and cursor[0] == "incremental" and not self.state.second_fired:
            self.state.second_fired = True
            picked = []
        if brk == "sync-pull-cursor-walk" and cursor is not None and cursor[0] == "listing":
            picked = [r for r in rows if r["change"] == cursor[1]] + picked
        page = picked[:PAGE_SIZE]
        more = len(picked) > PAGE_SIZE
        if brk == "sync-full-resync" and cursor is None and ordinal == 3:
            more = False
        items = [self._item(row) for row in page]
        if brk == "sync-pull-first-page" and cursor is None and ordinal == 1 \
                and self.state.a_accepted and not self.state.first_page_fired:
            self.state.first_page_fired = True
            self._send(200, items)
            return
        self._send(200, {"items": items, "next": self._next(account, page, more, cursor, head),
                         "more": more})

    @staticmethod
    def _next(account, page, more, cursor, head):
        acct = account["account_id"]
        if cursor is None:
            if more:
                return "%d-%d-%d" % (acct, page[-1]["change"], head)
            return "%d-%d" % (acct, head)
        if cursor[0] == "listing":
            if more:
                return "%d-%d-%d" % (acct, page[-1]["change"], cursor[2])
            return "%d-%d" % (acct, cursor[2])
        if more:
            return "%d-%d" % (acct, page[-1]["change"])
        return "%d-%d" % (acct, head)

    @staticmethod
    def _item(row):
        if row["deleted"]:
            return {"client_id": row["client_id"], "change": row["change"],
                    "deleted": True, "stored_at": row["stored_at"]}
        return {"client_id": row["client_id"], "change": row["change"], "deleted": False,
                "key_version": row["key_version"], "encrypted": row["encrypted"],
                "stored_at": row["stored_at"]}

    def _delete(self, path, query, body):
        account = self._session()
        if account is None:
            return
        client_id = path.rsplit("/", 1)[-1]
        brk = self.state.break_check
        if not is_canonical_uuid(client_id):
            if brk == "sync-refusals":
                self._send(204)
                return
            self._send(400, {"error": "bad_request",
                             "message": "client id is not a lowercase canonical UUID"})
            return
        with self.state.lock:
            rows = account["rows"]
            row = next((r for r in rows if r["client_id"] == client_id), None)
            if row is None:
                answer = 204
            elif row["deleted"]:
                answer = 404 if brk == "sync-delete-repeat-noop" else 204
            elif brk == "sync-delete-applied":
                rows.remove(row)
                answer = 204
            else:
                row["deleted"] = True
                row["change"] = self.state.next_change()
                answer = 204
        if answer == 404:
            self._send(404, {"error": "not_found", "message": "No such record"})
        else:
            self._send(204)
