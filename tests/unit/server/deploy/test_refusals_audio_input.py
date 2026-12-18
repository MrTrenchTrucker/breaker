"""The --audio input of the refusals proof script: an empty file and the generated clip.

An empty (zero-byte) --audio file is one usage line, exit code 2, and no request. The
generated test clip is a real PCM 16-bit mono WAV that the script's own clip reader accepts;
a clip of 2 seconds and a clip of 9 seconds are refused by that reader. The reader is called
directly, so the bounds are pinned without a run.

Run: TMPDIR=<scratch> PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/deploy/test_refusals_audio_input.py
"""
import os, socket, struct, sys, tempfile, unittest, wave

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
REPO_ROOT = os.path.normpath(os.path.join(HERE, '..', '..', '..', '..'))
SCRIPTS_DIR = os.path.join(REPO_ROOT, 'server', 'modules', 'deploy', 'scripts')
sys.path.insert(0, SCRIPTS_DIR)
from refusals_fake_core import INTERNAL_PORT_KEYS, LOGIN_WAIT_TEST_S  # noqa: E402
from refusals_fake_server import FakeStack  # noqa: E402
from refusals_audio_helper import write_tone_wav  # noqa: E402
from test_refusals_script_proof import SCRIPT, run_script  # noqa: E402
import prove_refusals_inputs as inputs  # noqa: E402

AUDIO_USAGE = 'error: --audio is not a PCM 16-bit mono WAV at 16 or 24 kHz of 3 to 8 seconds'
AUDIO_PATH = '/v1/audio/transcriptions'


def free_port():
    probe = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    probe.bind(('127.0.0.1', 0))
    port = probe.getsockname()[1]
    probe.close()
    return port


class EmptyAudioFile(unittest.TestCase):

    def test_c_a_zero_byte_audio_file_is_a_usage_error_with_no_request(self):
        with tempfile.TemporaryDirectory() as tmp:
            logs_file = os.path.join(tmp, 'compose.log')
            env_file = os.path.join(tmp, 'stack.env')
            empty = os.path.join(tmp, 'empty-clip.wav')
            with open(logs_file, 'w', encoding='ascii'):
                pass
            with open(env_file, 'w', encoding='ascii') as handle:
                for name in INTERNAL_PORT_KEYS:
                    handle.write('%s=%d\n' % (name, free_port()))
            open(empty, 'wb').close()
            stack = FakeStack(env={'LOGS_FILE': logs_file, 'ENV_FILE': env_file},
                              login_window_s=LOGIN_WAIT_TEST_S).start()
            try:
                child = {'PROVE_USER_TOKEN': stack.mint_user_token(),
                         'PROVE_AGENT_TOKEN': stack.mint_agent_token('transcribe')}
                proc = run_script([SCRIPT, '--base-url', stack.base_url,
                                   '--logs-file', logs_file, '--env-file', env_file,
                                   '--login-wait-seconds', str(LOGIN_WAIT_TEST_S),
                                   '--audio', empty], env=child)
            finally:
                stack.stop()
            self.assertEqual(proc.returncode, 2, msg=proc.stdout + proc.stderr)
            self.assertEqual(proc.stdout, '', msg=proc.stdout)
            self.assertEqual(proc.stderr.strip().splitlines(), [AUDIO_USAGE],
                             msg=proc.stderr)
            self.assertNotIn('empty-clip.wav', proc.stdout + proc.stderr)
            self.assertEqual(stack.connection_count(), 0, msg='no request may be sent')


class GeneratedClip(unittest.TestCase):

    def test_d_the_generated_clip_is_pcm_and_the_scripts_reader_accepts_it(self):
        with tempfile.TemporaryDirectory() as tmp:
            clip = write_tone_wav(tmp)
            with wave.open(clip, 'rb') as wav:
                self.assertEqual((wav.getnchannels(), wav.getsampwidth(), wav.getframerate()),
                                 (1, 2, 16000))
                frames = wav.readframes(wav.getnframes())
            samples = struct.unpack('<%dh' % (len(frames) // 2), frames)
            self.assertGreater(max(abs(s) for s in samples), 0, msg='the generated clip is silent')
            self.assertIsNone(inputs.audio_problem(clip),
                              msg='the script reader must accept the generated clip')

    def test_d_a_clip_of_two_seconds_and_a_clip_of_nine_seconds_are_refused(self):
        with tempfile.TemporaryDirectory() as tmp:
            for seconds in (2.0, 9.0):
                with self.subTest(seconds=seconds):
                    clip = write_tone_wav(tmp, name='tone-%d.wav' % int(seconds),
                                          seconds=seconds)
                    self.assertEqual(inputs.audio_problem(clip), AUDIO_USAGE,
                                     msg='a %s second clip is outside 3 to 8 seconds' % seconds)


if __name__ == '__main__':
    unittest.main()
