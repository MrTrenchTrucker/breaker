"""A PCM 16-bit mono WAV of a tone, generated at test time for the refusals proof tests.

Standard library only. No clip is committed as a binary: each test writes its clip into its own
temporary directory. The default clip is 16 kHz and 4 seconds, inside the range the script
accepts for --audio. A trailer, one or more whole RIFF chunks, may follow the data chunk.
"""

import io
import math
import os
import struct
import wave

DEFAULT_RATE = 16000
DEFAULT_SECONDS = 4.0
TONE_HZ = 440
TONE_AMPLITUDE = 8000


def riff_chunk(chunk_id, payload):
    """One RIFF chunk: the id, the little-endian size, the payload, and a pad byte if odd."""
    pad = b'\x00' if len(payload) % 2 else b''
    return chunk_id + struct.pack('<I', len(payload)) + payload + pad


def tone_wav_bytes(seconds=DEFAULT_SECONDS, rate=DEFAULT_RATE, trailer=b''):
    """The bytes of a mono 16-bit PCM WAV of a tone, with the trailer after its data chunk."""
    frames = int(rate * seconds)
    samples = b''.join(
        struct.pack('<h', int(TONE_AMPLITUDE * math.sin(2 * math.pi * TONE_HZ * i / rate)))
        for i in range(frames))
    buf = io.BytesIO()
    with wave.open(buf, 'wb') as out:
        out.setnchannels(1)
        out.setsampwidth(2)
        out.setframerate(rate)
        out.writeframes(samples)
    data = buf.getvalue()
    if not trailer:
        return data
    body = data + trailer
    return body[:4] + struct.pack('<I', len(body) - 8) + body[8:]


def write_tone_wav(directory, name='proof-clip.wav', seconds=DEFAULT_SECONDS,
                   rate=DEFAULT_RATE, trailer=b''):
    """Write the tone clip into the directory and return its path."""
    path = os.path.join(directory, name)
    with open(path, 'wb') as handle:
        handle.write(tone_wav_bytes(seconds, rate, trailer))
    return path
