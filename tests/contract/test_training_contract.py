"""Contract test for the `server/modules/training` module.

The structural pins (registry entry, card, Gradle wiring, declared dependencies) come from
contract_support. The pins below tie the service to the shared spec: every training operation of
openapi.yaml has a route of the same method and path in the routes source, and every error body
the routes send uses the error code and message of the spec's own example for that answer. A
route or a body that drifts from the spec, or a spec edit that drifts from the routes, is red here.
"""
import os
import re
import sys
import unittest

import contract_support

ROOT = contract_support.ROOT
OPENAPI = os.path.join(ROOT, "shared/modules/api-contracts/openapi.yaml")
ROUTES = os.path.join(
    ROOT, "server/modules/training/src/main/kotlin/dev/breaker/server/training/http/TrainingRoutes.kt"
)
sys.path.insert(0, os.path.join(ROOT, "tools"))
import yaml_subset  # noqa: E402

METHODS = ("get", "put", "post", "delete")


def _training_operations():
    spec = yaml_subset.load(OPENAPI)
    ops = set()
    for path, item in spec["paths"].items():
        if path.startswith("/v1/training"):
            for method in METHODS:
                if method in item:
                    ops.add((method, path))
    return ops, spec


def _route_operations(text):
    return {(m, p) for m, p in re.findall(r'^\s*(get|put|post|delete)\("(/v1/training[^"]*)"\)', text, re.M)}


def _error_bodies(text):
    """The (error, message) pairs of the Errors object's fixed bodies."""
    pairs = re.findall(r'"""\{"error":"([a-z_]+)","message":"([^"]+)"\}"""', text)
    return set(pairs)


def _spec_error_examples(spec):
    pairs = set()
    for path, item in spec["paths"].items():
        if not path.startswith("/v1/training"):
            continue
        for method in METHODS:
            for code, resp in (item.get(method) or {}).get("responses", {}).items():
                example = ((resp.get("content") or {}).get("application/json") or {}).get("example")
                if isinstance(example, dict) and "error" in example:
                    pairs.add((example["error"], example.get("message")))
    return pairs


class ServerModulesTrainingContractTest(contract_support.ModuleContractTest):
    MODULE = "server_training"

    def test_every_spec_operation_has_a_route_and_no_route_is_extra(self):
        ops, _ = _training_operations()
        with open(ROUTES, encoding="utf-8") as f:
            routes = _route_operations(f.read())
        self.assertEqual(len(ops), 6, "the spec should hold the six training operations, found %s" % sorted(ops))
        self.assertEqual(ops - routes, set(), "spec operations with no route")
        self.assertEqual(routes - ops, set(), "routes the spec does not name")

    def test_every_spec_error_example_is_a_body_the_routes_send(self):
        _, spec = _training_operations()
        with open(ROUTES, encoding="utf-8") as f:
            bodies = _error_bodies(f.read())
        examples = _spec_error_examples(spec)
        self.assertTrue(examples, "no error examples found in the spec")
        self.assertEqual(examples - bodies, set(), "spec error examples the routes never send")

    def test_the_route_reader_and_body_reader_can_fail(self):
        planted = 'get("/v1/training/extra") {\nconst val X = """{"error":"bad","message":"m"}"""'
        self.assertEqual(_route_operations(planted), {("get", "/v1/training/extra")})
        self.assertEqual(_error_bodies(planted), {("bad", "m")})


if __name__ == "__main__":
    unittest.main()
