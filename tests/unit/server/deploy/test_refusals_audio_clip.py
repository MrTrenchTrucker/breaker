"""The --audio clip of check 7: no clip is a SKIP, a bad clip is a usage error, a good clip runs.

Without --audio, check 7 prints SKIP with its reason and the run ends RESULT INCOMPLETE; no
audio is uploaded and the check never passes. --audio must be a PCM 16-bit mono WAV at 16 or
24 kHz of 3 to 8 seconds; anything else (missing, garbage, 8-bit, stereo, another rate, too
short, too long, truncated) is one usage line, exit code 2, no request, and the path is never
echoed. A good clip runs the check through the fake job.

Run: TMPDIR=<scratch> PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/deploy/test_refusals_audio_clip.py
"""
import io
import os
import shutil
import sys
import tempfile
import unittest
import wave

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from refusals_fake_core import LOGIN_WAIT_TEST_S  # noqa: E402
from refusals_fake_server import FakeStack  # noqa: E402
from test_refusals_script_proof import SCRIPT, run_script  # noqa: E402

AUDIO_PATH = '/v1/audio/transcriptions'
AUDIO_USAGE = 'error: --audio is not a PCM 16-bit mono WAV at 16 or 24 kHz of 3 to 8 seconds'
AUDIO_READ = 'error: --audio is not a readable file'
NO_CLIP = ('SKIP check 7 dictation transcript leaves no trace in the logs: '
           'no --audio file given')


def audio_uploads(stack):
    """The upload requests: POSTs to the audio route that carry a session token."""
    return [row for row in stack.received_requests()
            if row['method'] == 'POST' and row['path'] == AUDIO_PATH and row['authorization']]


def wav_bytes(seconds, rate=16000, channels=1, width=2):
    frames = int(rate * seconds)
    sample = b'\x00\x10' if width == 2 else b'\x80'
    buf = io.BytesIO()
    with wave.open(buf, 'wb') as out:
        out.setnchannels(channels)
        out.setsampwidth(width)
        out.setframerate(rate)
        out.writeframes(sample * (frames * channels))
    return buf.getvalue()


class AudioClip(unittest.TestCase):

    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix='refusals-audio-')
        self.addCleanup(shutil.rmtree, self.tmp, True)
        self.logs_file = os.path.join(self.tmp, 'compose.log')
        self.env_file = os.path.join(self.tmp, 'stack.env')
        with open(self.logs_file, 'w', encoding='ascii'):
            pass
        with open(self.env_file, 'w', encoding='ascii') as handle:
            handle.write('BREAKER_SYNC_API_PORT=%d\n' % 20000)

    def full_run(self, extra):
        stack = FakeStack(env={'LOGS_FILE': self.logs_file, 'ENV_FILE': self.env_file},
                          login_window_s=LOGIN_WAIT_TEST_S).start()
        try:
            child = {'PROVE_USER_TOKEN': stack.mint_user_token(),
                     'PROVE_AGENT_TOKEN': stack.mint_agent_token('transcribe')}
            proc = run_script([SCRIPT, '--base-url', stack.base_url,
                               '--logs-file', self.logs_file, '--env-file', self.env_file,
                               '--login-wait-seconds', str(LOGIN_WAIT_TEST_S)] + list(extra),
                              env=child)
        finally:
            stack.stop()
        return stack, proc

    def write(self, name, data):
        path = os.path.join(self.tmp, name)
        with open(path, 'wb') as handle:
            handle.write(data)
        return path

    def test_no_clip_skips_check_seven_with_the_reason_and_uploads_nothing(self):
        stack, proc = self.full_run([])
        self.assertIn(NO_CLIP, proc.stdout.splitlines(), msg=proc.stdout)
        self.assertNotIn('PASS check 7 ', proc.stdout)
        self.assertIn('RESULT INCOMPLETE, skipped: 7', proc.stdout)
        self.assertEqual(proc.returncode, 2, msg=proc.stderr)
        uploads = audio_uploads(stack)
        self.assertEqual(uploads, [])

    def test_a_bad_clip_is_a_usage_error_with_no_request_and_no_path_echo(self):
        good = wav_bytes(4)
        cases = {
            'garbage': (self.write('garbage.wav', b'this is not a wav file at all'), AUDIO_USAGE),
            'eight bit': (self.write('eight.wav', wav_bytes(4, width=1)), AUDIO_USAGE),
            'stereo': (self.write('stereo.wav', wav_bytes(4, channels=2)), AUDIO_USAGE),
            'forty four kilohertz': (self.write('rate.wav', wav_bytes(4, rate=44100)), AUDIO_USAGE),
            'two seconds': (self.write('short.wav', wav_bytes(2)), AUDIO_USAGE),
            'nine seconds': (self.write('long.wav', wav_bytes(9)), AUDIO_USAGE),
            'truncated header': (self.write('trunc.wav', good[:20]), AUDIO_USAGE),
            'missing': (os.path.join(self.tmp, 'absent-clip.wav'), AUDIO_READ),
        }
        for label, (path, line) in cases.items():
            with self.subTest(clip=label):
                stack, proc = self.full_run(['--audio', path])
                self.assertEqual(proc.returncode, 2, msg=label)
                self.assertEqual(proc.stdout, '', msg=label)
                self.assertEqual(proc.stderr.strip().splitlines(), [line], msg=label)
                self.assertNotIn(os.path.basename(path), proc.stdout + proc.stderr)
                self.assertEqual(stack.connection_count(), 0, msg=label)

    def test_a_good_clip_runs_check_seven_through_the_fake_job(self):
        for seconds, rate in ((3.0, 16000), (8.0, 24000)):
            with self.subTest(seconds=seconds, rate=rate):
                path = self.write('good-%d.wav' % rate, wav_bytes(seconds, rate=rate))
                stack, proc = self.full_run(['--audio', path])
                self.assertIn('PASS check 7 ', proc.stdout, msg=proc.stdout)
                uploads = audio_uploads(stack)
                self.assertEqual(len(uploads), 1, msg=proc.stdout)


if __name__ == '__main__':
    unittest.main()
