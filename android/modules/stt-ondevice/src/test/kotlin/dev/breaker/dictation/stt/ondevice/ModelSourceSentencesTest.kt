package dev.breaker.dictation.stt.ondevice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sentences about where a model comes from, pinned by their literal text. */
class ModelSourceSentencesTest {

    @Test
    fun `every reason has its own sentence, word for word`() {
        val expected = mapOf(
            SourceReason.NOT_HOSTED to "This model cannot be downloaded.",
            SourceReason.SERVER_FETCHING to "Your server is still getting this model. Try again in a few minutes.",
            SourceReason.SERVER_BUSY to "Your server is busy. Try again in 7 minutes.",
            SourceReason.SERVER_BAD_ANSWER to
                "Your Breaker server gave an answer the app cannot use, so the model was not downloaded.",
            SourceReason.GITHUB_UNREACHABLE to
                "GitHub cannot be reached right now, so the model cannot be downloaded. Try again later.",
            SourceReason.GITHUB_BUSY to "GitHub is busy. Try again in 7 minutes.",
            SourceReason.GITHUB_NOT_FOUND to "GitHub does not have this model file right now, so it cannot be downloaded.",
            SourceReason.GITHUB_NO_CHECKSUM to "GitHub gives no checksum for this file, so Breaker won't install it.",
            SourceReason.GITHUB_TOO_LARGE to
                "The file on GitHub is much bigger than expected, so Breaker won't install it.",
            SourceReason.GITHUB_BAD_ANSWER to "GitHub gave an answer the app cannot use, so the model was not downloaded.",
        )
        assertEquals("every reason is listed", SourceReason.values().toSet(), expected.keys)
        for ((reason, sentence) in expected) assertEquals("$reason", sentence, ModelMessages.sourceRefused(reason, 7))
        assertEquals("no two reasons share a sentence", expected.size, expected.values.toSet().size)
    }

    @Test
    fun `one minute is written in the singular, and so is a wait nobody named`() {
        for (wait in listOf(null, 0, 1)) {
            assertEquals("Your server is busy. Try again in 1 minute.", ModelMessages.sourceRefused(SourceReason.SERVER_BUSY, wait))
            assertEquals("GitHub is busy. Try again in 1 minute.", ModelMessages.sourceRefused(SourceReason.GITHUB_BUSY, wait))
        }
        assertEquals("GitHub is busy. Try again in 2 minutes.", ModelMessages.sourceRefused(SourceReason.GITHUB_BUSY, 2))
    }

    @Test
    fun `only a busy source tells minutes`() {
        val busy = setOf(SourceReason.SERVER_BUSY, SourceReason.GITHUB_BUSY)
        for (reason in SourceReason.values()) {
            assertEquals("$reason", reason in busy, ModelMessages.sourceRefused(reason, 7).contains("7"))
        }
    }

    @Test
    fun `the source line names the server, GitHub, or the fall back`() {
        assertEquals("From your server", ModelMessages.sourceLine(PinSource.SERVER, fellBack = false))
        assertEquals("From GitHub (k2-fsa/sherpa-onnx)", ModelMessages.sourceLine(PinSource.GITHUB, fellBack = false))
        assertEquals(
            "Your server could not give this model, so it came from GitHub (k2-fsa/sherpa-onnx).",
            ModelMessages.sourceLine(PinSource.GITHUB, fellBack = true),
        )
        assertEquals("a server that gave the model answered", "From your server", ModelMessages.sourceLine(PinSource.SERVER, fellBack = true))
    }

    @Test
    fun `no refusal sentence shows an address, a path or a status code`() {
        for (reason in SourceReason.values()) {
            val sentence = ModelMessages.sourceRefused(reason, 7)
            assertTrue("not plain text: $sentence", sentence.all { it.code in 0x20..0x7e } && sentence.endsWith("."))
            for (forbidden in listOf("/", "\\", "http", "403", "429", "Exception", "null")) {
                assertFalse("'$sentence' holds '$forbidden'", sentence.contains(forbidden))
            }
        }
    }
}
