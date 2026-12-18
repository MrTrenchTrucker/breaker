"""Pin of the check 4 NOTE line: it states the wait and names the window constant.

The check sleeps before its login tries. The NOTE line printed after that sleep says how long
it waited and names the constant that sets the window. Run in process with a zero wait, so
the test does not sleep.

Run: TMPDIR=<scratch> PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/deploy/test_refusals_check4_note.py
"""
import contextlib, io, os, sys, unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from refusals_fake_server import FakeStack  # noqa: E402
from test_refusals_script_proof import SCRIPT  # noqa: E402

sys.path.insert(0, os.path.dirname(SCRIPT))
import prove_refusals_e2e as e2e  # noqa: E402

EXPECTED_NOTE = ('NOTE waited 0 seconds before the first login try; '
                 'the login window is WINDOW_MS in RateLimitCounterStore.kt')


class Check4Note(unittest.TestCase):

    def test_the_check_four_note_states_the_wait_and_names_the_window_constant(self):
        stack = FakeStack().start()
        try:
            buf = io.StringIO()
            with contextlib.redirect_stdout(buf):
                e2e.check_4(stack.base_url, login_wait=0)
        finally:
            stack.stop()
        notes = [line for line in buf.getvalue().splitlines() if line.startswith('NOTE waited ')]
        self.assertEqual(notes, [EXPECTED_NOTE], msg=buf.getvalue())


if __name__ == '__main__':
    unittest.main()
