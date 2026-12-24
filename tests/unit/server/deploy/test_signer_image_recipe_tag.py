"""The signer image is named after its recipe, so a changed recipe is built.

deploy_publish_own with the real server-keys.sh, fetch-release-apk.sh, sign-apk.sh,
write-manifest.sh and serve-release.sh, through the fixture of test_signing_chain.py:
its docker stub keeps the images that a build makes.

Run: python3 -m pytest tests/unit/server/deploy/test_signer_image_recipe_tag.py
"""
import hashlib
import os
import subprocess
import unittest

import signer_stub
import test_signing_chain as chain

NAME = "breaker-apk-signer:"
RECIPE = os.path.join("server", "modules", "deploy", "images", "apk-signer", "Dockerfile")
UNREAD = "deploy: the recipe of the signer image cannot be read\n"


def name_of(data):
    return NAME + hashlib.sha256(data).hexdigest()[:12]


class SignerImageRecipeTagTest(unittest.TestCase):

    def setUp(self):
        self.c = chain.SigningChainTest("publish")
        self.addCleanup(self.c.doCleanups)
        self.c.setUp()
        self.recipe = self.c.stage / RECIPE
        self.rec = str(self.c.tmp / "rec")
        self.seen = 0

    def new_calls(self):
        """The docker calls since the last question, those for the volume left out."""
        found = [call for call in signer_stub.records(self.rec) if call["step"]]
        fresh, self.seen = found[self.seen:], len(found)
        return fresh

    def published(self):
        self.c.ok(self.c.publish())
        return self.new_calls()

    def builds(self, calls):
        return [call["argv"] for call in calls if call["step"] == "build"]

    def test_every_call_names_the_image_after_the_recipe(self):
        want = name_of(self.recipe.read_bytes())
        calls = self.published()
        self.assertEqual({call["image"] for call in calls}, {want})
        self.assertLessEqual({"inspect", "build", "keytool-genkeypair", "zipalign", "apksigner-sign", "apksigner-verify"},
                             {call["step"] for call in calls})

    def test_the_image_is_built_once_without_cache_and_without_a_pull(self):
        built = self.builds(self.published())
        self.assertEqual(built, [["build", "--no-cache", "--pull=false", "-f", str(self.recipe),
                                  "-t", name_of(self.recipe.read_bytes()), str(self.c.stage)]])
        self.c.release("1.0.0.1", "101")
        self.assertEqual(self.builds(self.published()), [])

    def test_one_changed_byte_gives_another_image_and_one_build(self):
        first = self.recipe.read_bytes()
        self.published()
        changed = first.replace(b"signing", b"signinG", 1) if b"signing" in first else first + b"#"
        self.assertEqual(sum(a != b for a, b in zip(first, changed)) + abs(len(first) - len(changed)), 1)
        self.recipe.write_bytes(changed)
        self.c.release("1.0.0.1", "101")
        calls = self.published()
        self.assertEqual(len(self.builds(calls)), 1)
        self.assertEqual({call["image"] for call in calls}, {name_of(changed)})
        self.assertNotEqual(name_of(first), name_of(changed))
        # the image of the first recipe is there, so that recipe needs no build
        self.recipe.write_bytes(first)
        self.c.release("1.0.0.2", "102")
        calls = self.published()
        self.assertEqual(self.builds(calls), [])
        self.assertEqual({call["image"] for call in calls}, {name_of(first)})

    def test_an_image_with_the_plain_tag_is_not_used(self):
        subprocess.run([str(self.c.tmp / "bin" / "docker"), "build", "-f", str(self.recipe), "-t", NAME + "1",
                        str(self.c.stage)], check=True, capture_output=True, timeout=30,
                       env=dict(os.environ, SIGNER_STUB_REC=self.rec))
        self.assertEqual([call["built"] for call in self.new_calls()], [NAME + "1"])
        calls = self.published()
        self.assertEqual(len(self.builds(calls)), 1)
        self.assertNotIn(NAME + "1", {call["image"] for call in calls})

    def refused(self):
        r = self.c.publish()
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn(UNREAD, r.stderr)
        self.assertEqual(self.new_calls(), [])
        self.assertFalse(os.path.lexists(str(self.c.keys)))
        self.assertFalse(os.path.lexists(str(self.c.site / "current")))
        self.assertEqual([path.name for path in self.c.stage.parent.iterdir()], ["stage"])

    def test_a_missing_recipe_is_refused_before_the_keys(self):
        self.recipe.rename(self.recipe.with_name("aside"))
        self.refused()

    def test_a_link_in_the_place_of_the_recipe_is_refused_before_the_keys(self):
        self.recipe.rename(self.recipe.with_name("aside"))
        os.symlink("aside", str(self.recipe))
        self.refused()

    def test_a_folder_in_the_place_of_the_recipe_is_refused_before_the_keys(self):
        self.recipe.rename(self.recipe.with_name("aside"))
        self.recipe.mkdir()
        self.refused()

    @unittest.skipIf(os.geteuid() == 0, "root reads every file")
    def test_an_unreadable_recipe_is_refused_before_the_keys(self):
        self.recipe.chmod(0)
        self.refused()

    def ask(self, folder):
        return subprocess.run(["sh", "-euc", 'SCRIPT_DIR=$1; . "$1/deploy-common.sh"; deploy_signer_image "$2"', "sh",
                               str(chain.SCRIPTS), str(folder)], capture_output=True, text=True, timeout=30)

    def test_the_function_prints_one_name_or_nothing(self):
        r = self.ask(self.c.stage)
        self.assertEqual((r.returncode, r.stdout, r.stderr), (0, name_of(self.recipe.read_bytes()) + "\n", ""))
        # a checkout path that sha256sum would quote in its output
        odd = self.c.tmp / "odd\\name with space"
        (odd / RECIPE).parent.mkdir(parents=True)
        (odd / RECIPE).write_bytes(b"FROM other\n")
        self.assertEqual(self.ask(odd).stdout, name_of(b"FROM other\n") + "\n")
        r = self.ask(self.c.tmp / "absent")
        self.assertEqual((r.returncode, r.stdout, r.stderr), (1, "", ""))


if __name__ == "__main__":
    unittest.main()
