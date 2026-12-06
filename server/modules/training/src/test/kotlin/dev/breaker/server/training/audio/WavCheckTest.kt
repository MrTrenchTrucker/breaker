package dev.breaker.server.training.audio

import dev.breaker.server.training.Fixtures
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WavCheckTest {
    @Test
    fun a_16k_mono_pcm16_clip_is_usable() {
        assertTrue(WavCheck.isTrainingClip(Fixtures.wav()))
    }

    @Test
    fun any_other_format_is_not() {
        assertFalse("44.1 kHz", WavCheck.isTrainingClip(Fixtures.wav(rate = 44_100)))
        assertFalse("stereo", WavCheck.isTrainingClip(Fixtures.wav(channels = 2)))
        assertFalse("8 bit", WavCheck.isTrainingClip(Fixtures.wav(bits = 8)))
        assertFalse("float", WavCheck.isTrainingClip(Fixtures.wav(format = 3)))
        assertFalse("no frames", WavCheck.isTrainingClip(Fixtures.wav(frames = 0)))
    }

    @Test
    fun bytes_that_are_not_a_wav_are_not_usable_and_never_throw() {
        assertFalse(WavCheck.isTrainingClip(ByteArray(0)))
        assertFalse(WavCheck.isTrainingClip("RIFF....WAVE".toByteArray()))
        assertFalse(WavCheck.isTrainingClip(Fixtures.wav().copyOf(30)))
        val hugeChunk = Fixtures.wav().also { it[16] = 0xFF.toByte(); it[17] = 0xFF.toByte(); it[18] = 0xFF.toByte(); it[19] = 0x7F }
        assertFalse(WavCheck.isTrainingClip(hugeChunk))
    }
}
