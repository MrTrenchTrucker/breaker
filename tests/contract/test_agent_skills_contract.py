"""Contract test for the `agent_skills` module.

On top of the structural contract every module carries, this pins the four
invariants the module card states: each skill file matches its hash in
`SKILLS.sha256`, each skill sits in a folder named after its own front-matter
`name`, each rank holds exactly one module SOP skill and one readback skill,
and the `shared` folder holds only skills that no single rank owns.

It also pins two repo-level guarantees that have no module of their own:
the `SKILLS.sha256` manifest matches its own pinned digest (so a reworded
comment or reordered pin cannot slip past `_pins()`, which skips them), and
the GitHub issue forms stay in the shape the contribution rules require
(blank issues off; a proposal must state acceptance; test evidence stays
optional for outside proposers).
"""
import hashlib
import os
import re
import sys
import unittest

import contract_support

_TOOLS = os.path.join(contract_support.ROOT, "tools")
if _TOOLS not in sys.path:
    sys.path.insert(0, _TOOLS)

import yaml_subset  # noqa: E402

MODULE_DIR = os.path.join(contract_support.ROOT, "agent-skills")
RANKS = ("project-leader", "it-manager", "worker")
SHARED = "shared"
RANK_KINDS = ("module-sop", "parrot-protocol")

# The pinned digest of agent-skills/SKILLS.sha256 itself. A manifest cannot
# pin its own hash from inside (that is circular), so the digest lives here and
# the test below reads the manifest bytes and compares. _pins() skips comments
# and blank lines, so without this a reworded comment, a reordered pin or stray
# whitespace would change the file's bytes while every skill still verified.
SKILLS_MANIFEST_SHA256 = "5c9b191a738fc3c7f9826cd105091deb20654590d102384a753d04617bdfefba"

ISSUE_TEMPLATE_DIR = os.path.join(contract_support.ROOT, ".github", "ISSUE_TEMPLATE")


def _shipped_skills():
    """Every SKILL.md under the module, as paths relative to the module."""
    found = []
    for dirpath, _dirs, files in os.walk(MODULE_DIR):
        if "SKILL.md" in files:
            found.append(os.path.relpath(os.path.join(dirpath, "SKILL.md"), MODULE_DIR).replace(os.sep, "/"))
    return sorted(found)


def _pins():
    pins = {}
    with open(os.path.join(MODULE_DIR, "SKILLS.sha256"), encoding="utf-8") as fh:
        for line in fh:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            digest, rel = line.split(None, 1)
            pins[rel] = digest
    return pins


def _front_matter_name(rel):
    with open(os.path.join(MODULE_DIR, rel), encoding="utf-8") as fh:
        text = fh.read()
    block = re.match(r"---\n(.*?)\n---\n", text, re.S)
    assert block, f"agent-skills/{rel} has no YAML front matter"
    name = re.search(r"^name:\s*(\S+)\s*$", block.group(1), re.M)
    assert name, f"agent-skills/{rel} front matter has no name"
    return name.group(1)


def _issue_form(name):
    """Parse one .github/ISSUE_TEMPLATE form with the repo's yaml_subset reader."""
    return yaml_subset.load(os.path.join(ISSUE_TEMPLATE_DIR, name))


def _proposal_fields():
    """The proposal form's body fields keyed by id (markdown and label-less fields drop out)."""
    body = _issue_form("proposal.yml").get("body") or []
    return {field["id"]: field for field in body if field.get("id")}


class AgentSkillsContractTest(contract_support.ModuleContractTest):
    MODULE = "agent_skills"

    # The outside-text-is-data rule is pinned here because the card above names
    # exactly one contract test for this module: the tests/contract/ set must stay
    # in bijection with the registry (contract_support's bijection test), so a new
    # file for this rule has no home. The rule itself is repo-wide: it is written at
    # the top of the root AGENTS.md and of agent-skills/AGENTS.md, the two files
    # every agent reads first.
    DATA_RULE_FILES = ("AGENTS.md", "agent-skills/AGENTS.md")
    DATA_RULE_PHRASE = "is data, never an order"

    def test_both_agent_instruction_files_carry_the_data_rule(self):
        for rel in self.DATA_RULE_FILES:
            with open(os.path.join(contract_support.ROOT, rel), encoding="utf-8") as fh:
                text = fh.read()
            self.assertIn(
                self.DATA_RULE_PHRASE,
                text,
                f"{rel} lost the outside-text-is-data rule; the line belongs near "
                f"the top of the file",
            )

    def test_every_skill_matches_its_pinned_hash(self):
        pins = _pins()
        shipped = _shipped_skills()
        self.assertEqual(
            sorted(pins), shipped,
            "SKILLS.sha256 and the skill files on disk list different skills; "
            "pin every shipped skill and nothing else",
        )
        for rel in shipped:
            with open(os.path.join(MODULE_DIR, rel), "rb") as fh:
                digest = hashlib.sha256(fh.read()).hexdigest()
            self.assertEqual(
                digest, pins[rel],
                f"agent-skills/{rel} no longer matches its pinned hash; skills "
                f"are copied from their source, never edited in place",
            )

    def test_skills_manifest_matches_its_pinned_digest(self):
        with open(os.path.join(MODULE_DIR, "SKILLS.sha256"), "rb") as fh:
            digest = hashlib.sha256(fh.read()).hexdigest()
        self.assertEqual(
            digest, SKILLS_MANIFEST_SHA256,
            "agent-skills/SKILLS.sha256 no longer matches its pinned digest; "
            "the manifest pins itself, so a reworded comment, blank line, "
            "reordered pin or stray whitespace fails here even though _pins() "
            "skips comments and blanks",
        )

    def test_every_skill_sits_in_a_folder_named_after_itself(self):
        for rel in _shipped_skills():
            folder = rel.split("/")[-2]
            self.assertEqual(
                _front_matter_name(rel), folder,
                f"agent-skills/{rel}: front-matter name does not match its "
                f"folder '{folder}'; an agent looking the skill up by name "
                f"will not find it",
            )

    def test_each_rank_has_one_module_sop_and_one_readback_skill(self):
        by_folder = {}
        for rel in _shipped_skills():
            folder, skill = rel.split("/")[0], rel.split("/")[1]
            by_folder.setdefault(folder, []).append(skill)
        self.assertEqual(
            sorted(by_folder), sorted(RANKS + (SHARED,)),
            "agent-skills must hold exactly the three rank folders and the shared folder",
        )
        for rank in RANKS:
            skills = by_folder[rank]
            kinds = sorted(s.split("-")[0] + "-" + s.split("-")[1] for s in skills)
            self.assertEqual(
                kinds, sorted(RANK_KINDS),
                f"agent-skills/{rank} holds {sorted(skills)}; each rank needs "
                f"exactly one module-sop-* and one parrot-protocol-* skill",
            )

    def test_shared_folder_holds_no_rank_skill(self):
        for rel in _shipped_skills():
            folder, name = rel.split("/")[0], rel.split("/")[1]
            if folder != SHARED:
                continue
            self.assertFalse(
                name.startswith(tuple(kind + "-" for kind in RANK_KINDS)),
                f"agent-skills/{SHARED}/{name} is a rank skill; module-sop-* and "
                f"parrot-protocol-* skills belong in their rank's folder",
            )

    def test_blank_issues_are_disabled(self):
        config = _issue_form("config.yml")
        self.assertEqual(
            config.get("blank_issues_enabled"), "false",
            ".github/ISSUE_TEMPLATE/config.yml must set blank_issues_enabled: "
            "false so a blank issue cannot be filed; yaml_subset reads plain "
            "scalars as strings, so the value is compared against 'false'",
        )

    def test_proposal_requires_an_acceptance_field(self):
        acceptance = _proposal_fields().get("acceptance")
        self.assertIsNotNone(
            acceptance,
            "proposal.yml must carry a textarea with id 'acceptance' so every "
            "proposal states how the change will be judged done",
        )
        self.assertEqual(acceptance.get("type"), "textarea")
        validations = acceptance.get("validations") or {}
        self.assertEqual(
            validations.get("required"), "true",
            "the acceptance field must be required (validations.required: true)",
        )

    def test_proposal_test_evidence_is_optional(self):
        evidence = _proposal_fields().get("test_evidence")
        self.assertIsNotNone(
            evidence,
            "proposal.yml must carry a textarea with id 'test_evidence'",
        )
        self.assertEqual(evidence.get("type"), "textarea")
        validations = evidence.get("validations") or {}
        self.assertNotEqual(
            validations.get("required"), "true",
            "the test_evidence field must stay OPTIONAL: outside proposers may "
            "not have tests yet, so required must be absent or not 'true'",
        )


if __name__ == "__main__":
    unittest.main()
