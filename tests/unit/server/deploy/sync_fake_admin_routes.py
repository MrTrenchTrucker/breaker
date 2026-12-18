"""sync_fake_admin_routes.py - the registration switch and the register route.

The switch is read and written by an admin session or the admin-scoped agent
token: a user session gets 403, and no token gets 401. It starts as the
registration_open knob says. Register is closed while the switch is off and
refuses before it looks at the fields. It creates a user with the posted salt,
kdf parameters and verifier, and answers without a session token. The install
code is accepted and ignored, because the probe account already exists.
"""

from sync_fake_core import USERNAME_RE, decoded_length

KDF_MEMBERS = {"memory_kib", "iterations", "parallelism"}


def _kdf_ok(params):
    if not isinstance(params, dict) or set(params) != KDF_MEMBERS:
        return False
    return all(isinstance(value, int) and not isinstance(value, bool)
               for value in params.values())


class AdminRoutes:
    """The switch and register route methods; self is the composed handler."""

    def _get_switch(self, path, query, body):
        if self._admin():
            self._send(200, {"enabled": self.state.registration_open})

    def _put_switch(self, path, query, body):
        if not self._admin():
            return
        if not self._exact_keys(body, ["enabled"]) or not isinstance(body["enabled"], bool):
            self._send(400, {"error": "bad_request", "message": "enabled must be true or false"})
            return
        with self.state.lock:
            self.state.switch_writes += 1
            failing = self.state.fail_restore and self.state.switch_writes == 2
            if not failing:
                self.state.registration_open = body["enabled"]
            readback = self.state.registration_open
        if failing:
            self._send(500, {"error": "unavailable", "message": "The switch could not be written."})
            return
        self._send(200, {"enabled": readback})

    def _register(self, path, query, body):
        members = ["username", "salt", "kdf_params", "kdf_version", "auth_verifier"]
        if not self._exact_keys(body, members, tolerated=["install_code"]):
            self._send(400, {"error": "bad_request", "message": "register body"})
            return
        if not self.state.registration_open:
            self._send(403, {"error": "registration_closed", "message": "Registration is closed."})
            return
        username = body["username"]
        version = body["kdf_version"]
        valid = (isinstance(username, str) and USERNAME_RE.fullmatch(username) is not None
                 and decoded_length(body["salt"]) == 16
                 and decoded_length(body["auth_verifier"]) == 32
                 and isinstance(version, int) and not isinstance(version, bool)
                 and version == 1 and _kdf_ok(body["kdf_params"]))
        if not valid:
            self._send(400, {"error": "invalid_field", "message": "a field is not valid"})
            return
        with self.state.lock:
            taken = self.state.find_account(username) is not None
            if not taken:
                self.state.new_account(username, "user", body["salt"],
                                       dict(body["kdf_params"]), body["auth_verifier"])
        if taken:
            self._send(409, {"error": "username_taken", "message": "Username already registered"})
            return
        self._send(201, {"username": username, "role": "user"})
