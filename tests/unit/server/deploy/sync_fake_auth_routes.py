"""sync_fake_auth_routes.py - the fake's salt, login and keys routes.

Salt answers the stored salt and kdf parameters, and an unknown name is 404.
Login refuses a bad verifier shape, a wrong verifier and an unknown name with
401, and issues a new session token on every call. Keys bootstraps the wrapped
keys once and raises the key_version by one.
"""

from sync_fake_core import decoded_length

KEY_MEMBERS = {"wrapped_dek": (80, 60), "wrapped_box_privkey": (80, 60),
               "box_pubkey": (44, 32)}


class AuthRoutes:
    """The auth route methods; self is the composed handler."""

    def _salt(self, path, query, body):
        if not self._exact_keys(body, ["username"]) or not isinstance(body["username"], str):
            self._send(400, {"error": "bad_request", "message": "username"})
            return
        account = self.state.find_account(body["username"])
        if account is None:
            self._send(404, {"error": "no_such_account", "message": "No such account"})
            return
        self._send(200, {"salt": account["salt"], "kdf_params": account["kdf_params"],
                         "kdf_version": 1})

    def _login(self, path, query, body):
        if not self._exact_keys(body, ["username", "auth_verifier"]):
            self._send(400, {"error": "bad_request", "message": "login body"})
            return
        verifier = body["auth_verifier"]
        account = None
        if isinstance(body["username"], str) and decoded_length(verifier) == 32:
            account = self.state.find_account(body["username"])
        if account is None:
            self._send(401, {"error": "unauthorized", "message": "Invalid credentials"})
            return
        with self.state.lock:
            matches = account["verifier"] == verifier
        if not matches:
            self._send(401, {"error": "unauthorized", "message": "Invalid credentials"})
            return
        token = self.state.issue_session(account)
        keys = account["keys"] or {}
        self._send(200, {
            "token": token, "role": account["role"],
            "wrapped_dek": keys.get("wrapped_dek"),
            "wrapped_box_privkey": keys.get("wrapped_box_privkey"),
            "box_pubkey": keys.get("box_pubkey"),
            "key_version": account["key_version"], "prev_wrapped_dek": None,
            "reset_at": None, "rekeyed_at": None, "account_id": account["account_id"]})

    def _keys(self, path, query, body):
        account = self._session()
        if account is None:
            return
        if not self._exact_keys(body, list(KEY_MEMBERS)):
            self._send(400, {"error": "bad_request", "message": "keys body"})
            return
        for member, (text_len, raw_len) in KEY_MEMBERS.items():
            value = body[member]
            if not isinstance(value, str) or len(value) != text_len \
                    or decoded_length(value) != raw_len:
                self._send(400, {"error": "bad_request", "message": member})
                return
        with self.state.lock:
            already = account["keys"] is not None
            if not already:
                account["keys"] = {member: body[member] for member in KEY_MEMBERS}
                account["key_version"] += 1
            answer = account["key_version"]
        if already:
            self._send(409, {"error": "conflict", "message": "The account already has keys"})
            return
        self._send(200, {"key_version": answer})
