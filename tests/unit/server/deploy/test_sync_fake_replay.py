"""Break isolation: the contract sequence replayed once per break name.

Each break must move the verdict of its own check and no other check. The raw
answers may also move outside that check where the break leaves a trace in a
later walk; those are pinned in RAW_LEAK so a change to them is seen.
"""

from sync_fake_client import ServerCase
from sync_fake_core import SYNC_CHECKS
from sync_fake_replay import STEPS, replay

# Raw answers that move outside the break's own check, pinned on purpose:
# - repeat-noop stores a second row, so every later walk shows that id twice;
# - cursor-walk repeats a record on listing pages, and the resync check's two full
#   walks are listing walks; its verdict is a set comparison, so it stays PASS.
RAW_LEAK = {
    "sync-push-repeat-noop": ["sync-push-repeat-noop", "sync-pull-first-page",
                              "sync-second-device-sees-push", "sync-delete-applied",
                              "sync-refusals", "sync-pull-cursor-walk",
                              "sync-full-resync"],
    "sync-pull-cursor-walk": ["sync-pull-cursor-walk", "sync-full-resync"],
}


class BreakIsolation(ServerCase):
    def run_replay(self, break_check=None):
        _, base = self.make(break_check=break_check)
        return replay(base)

    def test_each_break_moves_only_its_own_check_verdict(self):
        control_verdict, control_raw = self.run_replay(None)
        for name in SYNC_CHECKS:
            with self.subTest(break_check=name):
                verdict, raw = self.run_replay(name)
                moved = [step for step in STEPS if verdict[step] != control_verdict[step]]
                self.assertEqual(moved, [name], "the break moved other verdicts")
                raw_moved = [step for step in STEPS if raw[step] != control_raw[step]]
                self.assertIn(name, raw_moved, "the break did not move its own answers")
                self.assertEqual(raw_moved, RAW_LEAK.get(name, [name]),
                                 "raw answers moved outside the pinned set")


if __name__ == "__main__":
    import unittest
    unittest.main()
