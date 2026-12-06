"""The trainer's run end to end with fake heavy steps, and the exit codes of train.py.

Run: python3 -m unittest discover -s tests/unit/server/training
"""

import importlib.util
import pickle
import tempfile
import unittest
from pathlib import Path

import trainer_support as ts
from breaker_trainer import phrases


def _load_train():
    spec = importlib.util.spec_from_file_location("breaker_train_entry", ts.TRAINER / "train.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


TRAIN = _load_train()


class PipelineTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)
        self.base, self.recipe, self.pins = ts.make_base(self.root)
        self.input = ts.write_input(self.root / "job" / "input")
        self.output = self.root / "job" / "model.tar.bz2"
        self.steps = ts.FakeSteps()
        self.env = {
            "BREAKER_TRAINER_BASE_DIR": str(self.base),
            "BREAKER_TRAINER_RECIPE_DIR": str(self.recipe),
            "BREAKER_TRAINER_PINS": str(self.pins),
            "BREAKER_TRAINER_STEPS": "2",
        }

    def tearDown(self):
        self._tmp.cleanup()

    def run_main(self, env=None, argv=None):
        return TRAIN.main(
            argv or ["train.py", str(self.input), str(self.output)],
            self.env if env is None else env,
            lambda conf, pinned: self.steps,
        )

    def test_a_good_job_writes_a_checked_archive_and_trains_towards_the_phrases(self):
        self.assertEqual(TRAIN.EXIT_OK, self.run_main())
        self.assertEqual(["finetune", "export", "quantize"], self.steps.calls)
        from breaker_trainer import archive

        archive.check(self.output)
        ids = {t: i for i, t in enumerate(["<blk>", "<sos/eos>", "<unk>"] + sorted(phrases.PHRASE_TOKENS))}
        self.assertEqual([ids[t] for t in phrases.WAKE], self.steps.targets.wake)
        self.assertEqual([ids[t] for t in phrases.SEND], self.steps.targets.send)
        self.assertEqual({"wake": 10, "send": 10}, self.steps.clip_count)
        leftovers = [p.name for p in self.output.parent.iterdir() if p.name != "input" and p != self.output]
        self.assertEqual([], leftovers, "the work folder and partial files must be gone")

    def test_a_wrong_input_folder_is_exit_2_and_no_step_runs(self):
        (self.input / "send" / "s00.wav").unlink()
        self.assertEqual(TRAIN.EXIT_INPUT, self.run_main())
        self.assertEqual([], self.steps.calls)
        self.assertFalse(self.output.exists())

    def test_a_base_file_that_does_not_match_its_pin_is_exit_3_and_no_step_runs(self):
        with open(self.base / "tokens.txt", "a") as f:
            f.write("X 99\n")
        self.assertEqual(TRAIN.EXIT_PINS, self.run_main())
        self.assertEqual([], self.steps.calls)

    def test_a_recipe_file_that_does_not_match_its_pin_is_exit_3(self):
        (self.recipe / "zipformer" / "model.py").write_text("# swapped stand-in\n")
        self.assertEqual(TRAIN.EXIT_PINS, self.run_main())
        self.assertEqual([], self.steps.calls)

    def test_a_pinned_checkpoint_that_runs_code_is_exit_3_and_no_step_runs(self):
        # Even a checkpoint whose pin matches is scanned: the pin says which file, not that it is safe.
        ts.checkpoint_zip(self.base / "pretrained.pt", pickle.dumps({"model": {"w": ts.RunsCode()}}, protocol=4))
        self.pins.write_text(ts.pins_toml(self.base, self.recipe))
        self.assertEqual(TRAIN.EXIT_PINS, self.run_main())
        self.assertEqual([], self.steps.calls)

    def test_base_tokens_without_a_phrase_token_is_exit_4_and_no_step_runs(self):
        base, recipe, pins = ts.make_base(self.root / "other", tokens=ts.tokens_text(drop="ER"))
        env = dict(self.env, BREAKER_TRAINER_BASE_DIR=str(base), BREAKER_TRAINER_RECIPE_DIR=str(recipe), BREAKER_TRAINER_PINS=str(pins))
        self.assertEqual(TRAIN.EXIT_STEP, self.run_main(env=env))
        self.assertEqual([], self.steps.calls)

    def test_a_failed_step_is_exit_4_and_leaves_no_output(self):
        self.steps = ts.FakeSteps(fail_at="finetune")
        self.assertEqual(TRAIN.EXIT_STEP, self.run_main())
        self.assertFalse(self.output.exists())

    def test_steps_that_give_the_wrong_files_are_exit_4(self):
        self.steps = ts.FakeSteps(model_names=(phrases.ENCODER, phrases.DECODER))
        self.assertEqual(TRAIN.EXIT_STEP, self.run_main())
        self.assertFalse(self.output.exists())

    def test_bad_settings_are_exit_5(self):
        for change in (
            {"BREAKER_TRAINER_STEPS": "0"},
            {"BREAKER_TRAINER_STEPS": "two"},
            {"BREAKER_TRAINER_THREADS": "65"},
            {"BREAKER_TRAINER_BASE_DIR": str(self.root / "none")},
        ):
            with self.subTest(change=change):
                self.assertEqual(TRAIN.EXIT_SETTINGS, self.run_main(env=dict(self.env, **change)))
        self.assertEqual(TRAIN.EXIT_SETTINGS, self.run_main(argv=["train.py", str(self.input)]))
        self.output.write_bytes(b"already here")
        self.assertEqual(TRAIN.EXIT_SETTINGS, self.run_main())

    def test_unpinned_pins_are_exit_3(self):
        self.pins.write_text(self.pins.read_text().replace(ts.sha(self.base / "pretrained.pt"), ""))
        self.assertEqual(TRAIN.EXIT_PINS, self.run_main())


if __name__ == "__main__":
    unittest.main()
