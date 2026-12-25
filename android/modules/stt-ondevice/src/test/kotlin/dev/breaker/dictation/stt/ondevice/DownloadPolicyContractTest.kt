package dev.breaker.dictation.stt.ondevice

import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelRegistry
import java.net.URI
import java.net.URISyntaxException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The download policy against the model registry as it stands.
 *
 * A download goes to one of two kinds of address: a file on the user's own server, or an asset of the
 * GitHub release. The fetcher tests use made-up entries, so they cannot notice that a real registry
 * entry or the default limits drifted apart: an asset address the policy refuses, or a size the default
 * cap would cut off. These tests read the real registry and the default limits, so that drift fails here
 * by name (with the entry named) and not on a user's phone halfway through a download.
 */
class DownloadPolicyContractTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val limits = DownloadLimits()
    private val server = "http://box.example:8445"
    private val models: List<ModelEntry> = ModelRegistry.ALL + ModelRegistry.KEYWORD_MODELS

    private fun parse(text: String, what: String): URI = try {
        URI(text)
    } catch (e: URISyntaxException) {
        throw AssertionError("$what: the address does not parse as a URI: ${e.reason}", e)
    }

    /** The address of the asset of [entry], as a download from GitHub asks for it. */
    private fun assetAddress(entry: ModelEntry, scheme: String = "https"): String =
        "$scheme://api.github.com/repos/k2-fsa/sherpa-onnx/releases/assets/${entry.assetId}"

    /** The address of the archive of [entry] on the server at [origin]. */
    private fun serverAddress(entry: ModelEntry, origin: String = server): String = "$origin/v1/models/files/${entry.sha256}"

    /** True when the fetcher, with [origin] as the user's server, makes a first request to [url]. */
    private fun asks(entry: ModelEntry, url: String, origin: String?): Boolean {
        val opener = FakeOpener(serve(reply(404)))
        attemptModel(fetcherOf(opener, limits, endpoint = { origin }), entry.copy(url = url), tmp.root)
        return opener.requests.map { it.url } == listOf(url)
    }

    @Test
    fun `the fetcher asks the own server and an https GitHub asset, and no other first address`() {
        assertTrue("the registry lists no models, so this check would prove nothing", ModelRegistry.ALL.isNotEmpty())
        for (entry in models) {
            val name = "registry entry '${entry.id}'"
            assertTrue("$name: refused on the own server", asks(entry, serverAddress(entry), server))
            assertTrue("$name: its GitHub asset is refused with no server set", asks(entry, assetAddress(entry), null))
            assertTrue("$name: its GitHub asset is refused with a server set", asks(entry, assetAddress(entry), server))

            assertFalse("$name: a server address is asked with no server set", asks(entry, serverAddress(entry), null))
            assertFalse("$name: GitHub is asked over plain http", asks(entry, assetAddress(entry, scheme = "http"), server))
            for (other in listOf("http://other.example:8445", "https://box.example:8445", "https://github.com", "https://release-assets.githubusercontent.com")) {
                assertFalse("$name: a third origin $other is asked", asks(entry, serverAddress(entry, other), server))
            }
        }
    }

    @Test
    fun `the default cap covers every registry entry`() {
        for (entry in ModelRegistry.ALL) {
            val cap = limits.modelCapBytes(entry)
            // sizeMb is the size to the nearest MiB, so the real size is below
            // sizeMb plus half a MiB; the cap must be at least that.
            val mostItCanBe = entry.sizeMb.toLong() * 1_048_576L + 524_288L
            assertTrue(
                "registry entry '${entry.id}': cap $cap bytes is below the largest size its sizeMb ${entry.sizeMb} allows ($mostItCanBe)",
                cap >= mostItCanBe,
            )
        }
        // The small entry's real archive size was measured on the upstream
        // release; it is written here as a plain number on purpose, so this does
        // not depend on the same formula the cap uses.
        val smallBytes = 365_748_162L
        val smallCap = limits.modelCapBytes(ModelRegistry.SMALL)
        assertTrue(
            "registry entry '${ModelRegistry.SMALL.id}': its real size $smallBytes bytes is above its cap $smallCap bytes",
            smallBytes <= smallCap,
        )
    }

    @Test
    fun `the default cap covers the size of every resolved entry`() {
        for (entry in models) {
            // The largest file GitHub may offer for an entry is five quarters of the registry size.
            for (bytes in listOf(1L, 1_048_576L, 1_048_577L, entry.sizeBytes, entry.sizeBytes * 5L / 4L)) {
                for (source in PinSource.values()) {
                    val cap = limits.modelCapBytes(ResolvedPin(assetAddress(entry), entry.sha256, bytes, source).applyTo(entry))
                    assertTrue("registry entry '${entry.id}': a cap of $cap bytes cuts off a $source file of $bytes", cap >= bytes)
                }
            }
        }
    }

    @Test
    fun `a GitHub asset address is accepted as the first request and refused as a redirect target`() {
        assertEquals("a redirect may lead to the asset host only", setOf("release-assets.githubusercontent.com"), limits.redirectHosts)
        for (entry in models) {
            val uri = parse(assetAddress(entry), "registry entry '${entry.id}'")
            assertTrue("registry entry '${entry.id}': refused as the first request", limits.isAllowed(uri, 0))
            // A first-hop host must not also be a redirect host: a redirect back
            // to it would be accepted as a later hop.
            assertFalse("registry entry '${entry.id}': accepted at hop 1, but the first-hop host is not a redirect host", limits.isAllowed(uri, 1))
        }
    }

    @Test
    fun `a redirect host is accepted after the first request and refused as the first one`() {
        assertTrue("the default limits list no redirect host, so redirects could never be followed", limits.redirectHosts.isNotEmpty())
        for (host in limits.redirectHosts) {
            val uri = parse("https://$host/some/path?token=abc", "redirect host '$host'")
            assertTrue("redirect host '$host': refused at hop 1", limits.isAllowed(uri, 1))
            assertFalse("redirect host '$host': accepted as the first request", limits.isAllowed(uri, 0))
        }
    }
}
