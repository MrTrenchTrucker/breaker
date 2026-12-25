package dev.breaker.dictation.wiring

import dev.breaker.dictation.stt.ondevice.PinSource
import dev.breaker.dictation.stt.ondevice.ResolvedPin
import dev.breaker.dictation.stt.ondevice.ServerModelEndpoint
import dev.breaker.dictation.stt.ondevice.SourceResult
import dev.breaker.shared.models.ModelEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** The server address of one download: read once when its source is asked, cut to the server's origin, and the same for the fetch. */
internal class ModelSourcesTest {

    private var saved: String = "https://one.example:8443"
    private var reads: Int = 0
    private var broken: Boolean = false
    private val askedAt: MutableList<String?> = ArrayList()
    private val answer = SourceResult.Resolved(ResolvedPin("https://one.example/file", "a".repeat(64), 1L, PinSource.SERVER), fellBack = false)
    private val entry: ModelEntry = modelEntryFor("small")

    private val sources = ModelSources(
        address = {
            reads += 1
            if (broken) throw IllegalStateException("settings unreadable")
            saved
        },
        sourceOver = { endpoint: ServerModelEndpoint -> { _: ModelEntry -> askedAt.add(endpoint.origin()); answer } },
    )

    @Test
    fun `the source is asked at the saved server and its answer is handed on`() {
        assertSame("app: the answer of the source", answer, sources.resolve(entry))
        assertEquals("app: the server the source was asked at", listOf("https://one.example:8443"), askedAt)
    }

    @Test
    fun `the fetch uses the server the source was asked at, also when the saved address changes in between`() {
        sources.resolve(entry)
        saved = "https://two.example"
        assertEquals("app: the address is held for the fetch", "https://one.example:8443", sources.endpoint.origin())
        assertEquals("app: the endpoint did not read the address again", 1, reads)
        sources.resolve(entry)
        assertEquals("app: the next download reads it anew", "https://two.example", sources.endpoint.origin())
        assertEquals("app: one read for each download", 2, reads)
    }

    @Test
    fun `there is no server before the first download, without an address and with settings that cannot be read`() {
        assertNull("app: nothing is held before a download", sources.endpoint.origin())
        saved = ""
        sources.resolve(entry)
        saved = "https://one.example"
        sources.resolve(entry)
        broken = true
        sources.resolve(entry)
        assertEquals("app: the servers the source was asked at", listOf(null, "https://one.example", null), askedAt)
        assertNull("app: the server of an earlier download is not kept", sources.endpoint.origin())
    }

    @Test
    fun `an address is cut to its scheme, host and port`() {
        val cases = mapOf(
            "https://box.example" to "https://box.example",
            "https://box.example/" to "https://box.example",
            "https://box.example/breaker/" to "https://box.example",
            "http://192.0.2.7:8445/v1" to "http://192.0.2.7:8445",
            " https://my_box:8443 " to "https://my_box:8443",
            "https://box.example?x=1" to "https://box.example",
            "https://box.example#top" to "https://box.example",
            "" to null,
            "   " to null,
            "box.example" to null,
            "https://" to null,
            "https:///v1" to null,
            "://box.example" to null,
        )
        for ((address, origin) in cases) assertEquals("app: the origin of '$address'", origin, originOf(address))
    }
}
