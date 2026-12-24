"""Contract test for the `shared/modules/info-pages` module.

The structural contract this module has with the rest of the repository (registry entry, card, Gradle wiring,
declared dependencies) is inherited from `contract_support`. The module's own behavioural contract (one source,
both readers equal on the golden files, every named picture present) is added by step 18 of the 1.0 bug list,
when the source and the readers exist (registered 2026-12-24, ADR-065).
"""
import unittest

import contract_support


class InfoPagesContractTest(contract_support.ModuleContractTest):
    MODULE = "shared_info_pages"


if __name__ == "__main__":
    unittest.main()
