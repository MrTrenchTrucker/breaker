"""Pins for the trainer runner image's accounts and spool ownership.

The supervisor (PID 1) runs as root with group 10003 and three capabilities, so the image sets
no USER line. The trainer is uid 10004 and group 10004. The spool directories are root:spool
with mode 2770. Every test READS the recipe as text; nothing is built or run.

TRAINER_RUNNER_DOCKERFILE_SRC replaces the recipe for a scratch copy, so the real file is never
edited by a test.

Run: TMPDIR=/var/tmp python3 -B -m pytest -p no:cacheprovider tests/unit/server/deploy/test_runner_isolation_image.py
"""
import os
import re
import unittest

ROOT = os.path.normpath(os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    '..', '..', '..', '..',
))
RUNNER_DOCKERFILE_REL = 'server/modules/deploy/images/trainer-runner/Dockerfile'
SPOOL_DIRS = ('/spool/in', '/spool/out')

# The pinned FROM reference for trainer-runner (the digest read from the registry on 2026-12-14).
RUNNER_BASE_REF = 'python:3.14-slim-trixie@sha256:f57c4c23b985d95deea5bc5249e2f9c8a512b4cc9d5d3fd31900cbd2f5f0a604'


def _recipe_text():
    path = os.environ.get('TRAINER_RUNNER_DOCKERFILE_SRC') or os.path.join(ROOT, RUNNER_DOCKERFILE_REL)
    with open(path, encoding='ascii') as handle:
        return handle.read()


def _instructions(text):
    """(KEYWORD, rest) per Dockerfile instruction: continuation lines joined, comments dropped."""
    joined = re.sub(r'\\\n', ' ', '\n'.join(
        line for line in text.splitlines() if not line.lstrip().startswith('#')))
    out = []
    for line in joined.splitlines():
        if line.strip():
            word, _, rest = line.strip().partition(' ')
            out.append((word.upper(), ' '.join(rest.split())))
    return out


def _from_problem(text):
    """G1: FROM must be the pinned base reference (tag@sha256:<64 hex>)."""
    if not re.search(r'(?m)^FROM %s[ \t]*$' % re.escape(RUNNER_BASE_REF), text):
        return "trainer-runner: FROM must be the pinned base '%s'" % RUNNER_BASE_REF
    return None


class RunnerImageAccounts(unittest.TestCase):
    """The trainer's group and user are 10004; the image sets no USER line."""

    def setUp(self):
        self.text = _recipe_text()
        self.steps = _instructions(self.text)
        self.runs = ' '.join(rest for word, rest in self.steps if word == 'RUN')

    def test_the_image_has_no_user_line(self):
        self.assertNotIn('USER', [word for word, _ in self.steps])

    def test_it_creates_group_and_user_10004_for_the_trainer(self):
        self.assertIn('groupadd --gid 10004 trainer', self.runs)
        self.assertIn('useradd --uid 10004 --gid 10004', self.runs)

    def test_no_uid_10002_is_left_anywhere_in_the_recipe(self):
        self.assertNotRegex(self.text, r'\b10002\b')


class RunnerImageSpoolOwnership(unittest.TestCase):
    """Both spool directories are root:spool with mode 2770, made in the image."""

    def setUp(self):
        self.runs = ' '.join(rest for word, rest in _instructions(_recipe_text()) if word == 'RUN')

    def test_each_spool_directory_is_chowned_root_spool(self):
        for path in SPOOL_DIRS:
            self.assertIn('chown root:spool %s' % path, self.runs)

    def test_each_spool_directory_is_mode_2770(self):
        for path in SPOOL_DIRS:
            self.assertIn('chmod 2770 %s' % path, self.runs)


class RunnerImageFromPin(unittest.TestCase):
    """The FROM line is pinned to the exact digest reference."""

    def test_the_real_recipe_has_the_pinned_from(self):
        self.assertIsNone(_from_problem(_recipe_text()))

    def _mutate(self, old, new):
        real = _recipe_text()
        sample = real.replace(old, new, 1)
        self.assertNotEqual(real, sample, 'the one edit must change ' + RUNNER_DOCKERFILE_REL)
        return sample

    def test_a_removed_digest_fails_the_from_guard(self):
        sample = self._mutate(
            'FROM %s' % RUNNER_BASE_REF,
            'FROM python:3.14-slim-trixie')
        self.assertIsNotNone(_from_problem(sample))

    def test_a_changed_digest_fails_the_from_guard(self):
        # Flip the last hex digit of the digest.
        bad_ref = RUNNER_BASE_REF[:-1] + ('0' if RUNNER_BASE_REF[-1] != '0' else '1')
        sample = self._mutate(
            'FROM %s' % RUNNER_BASE_REF,
            'FROM %s' % bad_ref)
        self.assertIsNotNone(_from_problem(sample))


if __name__ == '__main__':
    unittest.main()
