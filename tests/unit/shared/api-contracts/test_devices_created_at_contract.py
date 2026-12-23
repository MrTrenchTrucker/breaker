"""Contract pins for the created_at member of DeviceRow on GET /v1/auth/devices.

Run: python3 -B -m pytest -p no:cacheprovider -q tests/unit/shared/api-contracts/test_devices_created_at_contract.py
"""
import os
import sys
import unittest

HERE = os.path.abspath(__file__)
ROOT = HERE
for _ in range(5):
    ROOT = os.path.dirname(ROOT)
TOOLS = os.path.join(ROOT, "tools")
if TOOLS not in sys.path:
    sys.path.insert(0, TOOLS)

import yaml_subset

SPEC_PATH = os.path.join(ROOT, "shared", "modules", "api-contracts", "openapi.yaml")
DEVICES_PATH = "/v1/auth/devices"
_SPEC_CACHE = []


def _spec():
    if not _SPEC_CACHE:
        with open(SPEC_PATH, encoding="utf-8") as fh:
            _SPEC_CACHE.append(yaml_subset.loads(fh.read(), "openapi.yaml"))
    return _SPEC_CACHE[0]


def _operation():
    paths = _spec().get("paths", {})
    if DEVICES_PATH not in paths:
        raise AssertionError(f"{DEVICES_PATH} is missing from the spec paths")
    op = paths[DEVICES_PATH].get("get")
    if not isinstance(op, dict):
        raise AssertionError(f"{DEVICES_PATH} has no get operation")
    return op


def _device_row_props():
    return _spec().get("components", {}).get("schemas", {}).get("DeviceRow", {}).get("properties", {})


class DevicesCreatedAtContractTest(unittest.TestCase):
    def test_device_row_has_created_at_string(self):
        """Catches a row without the created_at member, or one typed as something other than a string."""
        props = _device_row_props()
        self.assertIn("created_at", props, "DeviceRow created_at missing")
        self.assertEqual(props["created_at"].get("type"), "string", "created_at type")

    def test_device_row_requires_created_at(self):
        """Catches created_at left out of the required list, which would let a row drop it."""
        required = _spec()["components"]["schemas"]["DeviceRow"].get("required")
        self.assertEqual(required, ["id", "last_seen", "created_at", "current"], "DeviceRow required")

    def test_device_row_orders_created_at_between_last_seen_and_current(self):
        """Catches created_at placed anywhere but right after last_seen and before current."""
        keys = list(_device_row_props().keys())
        self.assertIn("created_at", keys, "created_at missing from DeviceRow properties")
        at = keys.index("created_at")
        self.assertEqual(keys[at - 1], "last_seen", "member before created_at")
        self.assertEqual(keys[at + 1], "current", "member after created_at")

    def test_device_row_created_at_description_names_the_session_time(self):
        """Catches a created_at with no description, or one that does not say it matches last_seen's form."""
        props = _device_row_props()
        self.assertIn("created_at", props, "DeviceRow created_at missing")
        desc = props["created_at"].get("description", "")
        self.assertIn("session", desc, "created_at description names the session")
        self.assertIn("same form as last_seen", desc, "created_at description form")

    def test_operation_text_says_what_created_at_means(self):
        """Catches an operation description that leaves created_at unexplained."""
        desc = " ".join(_operation().get("description", "").split())
        self.assertIn("created_at is the time the session is made.", desc, "operation description")

    def test_200_example_carries_created_at_before_last_seen(self):
        """Catches a 200 example without created_at, or one that does not sort before last_seen."""
        example = _operation()["responses"]["200"]["content"]["application/json"]["example"]
        row = example["devices"][0]
        self.assertIn("created_at", row, "200 example row created_at")
        self.assertLess(row["created_at"], row["last_seen"], "created_at must sort before last_seen")


if __name__ == "__main__":
    unittest.main()
