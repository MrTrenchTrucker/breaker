"""Input checks of the refusals proof script, and the inputs of its offline selftest.

Standard library only. The checks run before any request: --base-url, --login-wait-seconds,
--audio and the env tokens. A refused input prints one literal line that never carries the
value it refused: no URL text, no path, no token, no length and no slice of any of them.
The selftest inputs are free loopback ports, a tone clip written with the wave module, and
an env file that names those ports.
"""

import math
import os
import socket
import struct
import sys
import urllib.parse
import wave

import prove_refusals_lib as lib

TOKEN_VARIABLES = ('PROVE_USER_TOKEN', 'PROVE_AGENT_TOKEN')
BAD_TOKEN_CHARACTERS = ('\r', '\n', '\x00', '\t', ' ')
AUDIO_RATES = (16000, 24000)
AUDIO_MIN_SECONDS = 3
AUDIO_MAX_SECONDS = 8
BASE_URL_REQUIRED_LINE = 'error: --base-url is required for a proof run'
BASE_URL_LINE = 'error: --base-url is not a valid http or https URL'
LOGIN_WAIT_LINE = 'error: --login-wait-seconds is not a finite number of 0 or more'
AUDIO_LINE = 'error: --audio is not a PCM 16-bit mono WAV at 16 or 24 kHz of 3 to 8 seconds'
AUDIO_READ_LINE = 'error: --audio is not a readable file'


def base_url_ok(text):
    """True for an absolute http or https URL with a host and a port that parses."""
    try:
        parts = urllib.parse.urlsplit(text)
        _ = parts.port
    except ValueError:
        return False
    return parts.scheme in ('http', 'https') and bool(parts.hostname)


def login_wait_ok(value):
    """True for a finite number of zero or more seconds."""
    return math.isfinite(value) and value >= 0


def audio_problem(path):
    """None for a PCM 16-bit mono WAV at 16 or 24 kHz of 3 to 8 seconds; else one line."""
    try:
        wav = wave.open(path, 'rb')
    except OSError:
        return AUDIO_READ_LINE
    except Exception:
        return AUDIO_LINE
    try:
        with wav:
            channels, width = wav.getnchannels(), wav.getsampwidth()
            rate, frames = wav.getframerate(), wav.getnframes()
    except Exception:
        return AUDIO_LINE
    good = (channels == 1 and width == 2 and rate in AUDIO_RATES
            and AUDIO_MIN_SECONDS * rate <= frames <= AUDIO_MAX_SECONDS * rate)
    return None if good else AUDIO_LINE


def usage_error(args):
    """Print the first usage problem of the parsed arguments as one line; True when there is
    one. Nothing is requested before this check passes."""
    problem = _usage_problem(args)
    if problem:
        print(problem, file=sys.stderr)
    return bool(problem)


def _usage_problem(args):
    """The first usage problem of the parsed arguments as one line, or None."""
    if args.login_wait_seconds is not None and not login_wait_ok(args.login_wait_seconds):
        return LOGIN_WAIT_LINE
    if args.selftest:
        return None
    if not args.base_url:
        return BASE_URL_REQUIRED_LINE
    if not base_url_ok(args.base_url):
        return BASE_URL_LINE
    if args.audio is not None:
        return audio_problem(args.audio)
    return None


def bad_token_names(environ):
    """The token variables that are set but empty after stripping, or hold whitespace or a
    control character inside. A variable that is not set is not listed here."""
    bad = []
    for name in TOKEN_VARIABLES:
        raw = environ.get(name)
        if raw is None:
            continue
        value = raw.strip()
        if not value or any(char in value for char in BAD_TOKEN_CHARACTERS):
            bad.append(name)
    return bad


def refuse_tokens(environ):
    """Print one FAIL line per token variable that bad_token_names lists; True when any."""
    names = bad_token_names(environ)
    for name in names:
        lib.fail('token: %s is empty, or holds whitespace or a control character inside it'
                 % name)
    return bool(names)


def free_ports(count):
    """Distinct loopback ports the system hands out: bound at port 0, read, then released."""
    socks = []
    try:
        for _ in range(count):
            sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            socks.append(sock)
            sock.bind(('127.0.0.1', 0))
        return [sock.getsockname()[1] for sock in socks]
    finally:
        for sock in socks:
            sock.close()


def write_tone_wav(path, seconds=3.5, rate=16000):
    """A 440 Hz tone, mono PCM 16-bit, written with the wave module."""
    frames = int(rate * seconds)
    samples = b''.join(struct.pack('<h', int(8000 * math.sin(2 * math.pi * 440 * i / rate)))
                       for i in range(frames))
    with wave.open(path, 'wb') as out:
        out.setnchannels(1)
        out.setsampwidth(2)
        out.setframerate(rate)
        out.writeframes(samples)


def selftest_files(workdir, port_names):
    """The log file, the env file (free ports under the given names) and a tone clip."""
    logs_file = os.path.join(workdir, 'logs.txt')
    env_file = os.path.join(workdir, 'stack.env')
    audio_file = os.path.join(workdir, 'tone.wav')
    with open(env_file, 'w', encoding='ascii') as handle:
        for name, port in zip(port_names, free_ports(len(port_names))):
            handle.write('%s=%d\n' % (name, port))
    write_tone_wav(audio_file)
    return logs_file, env_file, audio_file
