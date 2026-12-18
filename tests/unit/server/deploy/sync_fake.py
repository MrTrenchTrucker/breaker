"""sync_fake.py - the public face of the fake sync server.

FakeSyncServer(break_check=None, key_version=0, admin=True, registration_open=False,
rate_limit=None, fail_restore=False): start() returns the base URL on 127.0.0.1
and stop() ends the server. SYNC_CHECKS is the closed tuple of check names; a
break name must be one of them. The state lives in sync_fake_core, the routes in
the route modules, and the HTTP plumbing in sync_fake_handler.
"""

from sync_fake_core import (KDF_PARAMS, PAGE_SIZE, SYNC_CHECKS, FakeSyncServer,
                            is_canonical_uuid, is_standard_base64)
from sync_fake_handler import FakeSyncHandler

__all__ = ["FakeSyncServer", "FakeSyncHandler", "SYNC_CHECKS", "PAGE_SIZE",
           "KDF_PARAMS", "is_canonical_uuid", "is_standard_base64"]
