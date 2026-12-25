package dev.breaker.server.modelmirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The closed lists of the module card, section 6, and the two digest words of its section 5. */
internal class MirrorTypesTest {

    @Test
    fun `the reasons are the thirteen of the card in its order`() {
        val card = listOf(
            "UPSTREAM_UNREACHABLE", "UPSTREAM_RATE_LIMITED", "UPSTREAM_BAD_ANSWER", "UPSTREAM_NAME_MISSING",
            "UPSTREAM_NAME_AMBIGUOUS", "UPSTREAM_DIGEST_UNUSABLE", "UPSTREAM_TOO_LARGE", "NO_SPACE",
            "DOWNLOAD_FAILED", "SIZE_MISMATCH", "DIGEST_MISMATCH", "UNPACK_REFUSED", "STORE_FAILED",
        )
        assertEquals(card, MirrorReason.entries.map { it.name })
    }

    @Test
    fun `the outcomes are the five of the card in its order`() {
        assertEquals(
            listOf("UNCHANGED", "ADDED", "UPDATED", "KEPT_OLD", "NONE_YET"),
            MirrorOutcome.entries.map { it.name },
        )
    }

    @Test
    fun `the manifest words of the digest source`() {
        assertEquals(listOf("github", "registry_pin"), DigestSource.entries.map { it.text })
    }

    @Test
    fun `a failure says its reason and nothing else`() {
        for (reason in MirrorReason.entries) {
            val failure = MirrorFailure(reason)
            assertEquals(reason, failure.reason)
            assertEquals(reason.name, failure.message)
            assertNull(failure.cause)
        }
    }
}
