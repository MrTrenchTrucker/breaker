package dev.breaker.server.syncapi

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// main() has no unit test (it needs a socket), so this pins the one call that decides which git tag the
// admin health route answers: the tag comes from the configuration and from nowhere else.
class SyncApiMainWiringTest {

    // Gradle runs tests with the module folder as the working directory.
    private val mainFile = File("src/main/kotlin/dev/breaker/server/syncapi/SyncApiMain.kt")

    @Test
    fun `main hands the configured git tag and trusted proxies to the application module`() {
        assertTrue("the source file must exist: ${mainFile.absolutePath}", mainFile.isFile)
        val text = mainFile.readText()
        val call = "syncApiModule(accountStore, tokenStore, transcriptionStore, handoffStore, config.manifestFile, config.gitTag, config.whisperHealthUrl, config.trustedProxies, config.modelsDir)"
        assertEquals("calls that pass the configured git tag", 1, Regex(Regex.escape(call)).findAll(text).count())
        assertEquals("calls of the application module", 1, Regex("syncApiModule\\(").findAll(text).count())
    }

    // A source pin, not a behaviour test: the sweep itself is tested on its own; this only keeps main from dropping the launch.
    @Test
    fun `main launches the rate limit counter sweep`() {
        assertTrue("the source file must exist: ${mainFile.absolutePath}", mainFile.isFile)
        val text = mainFile.readText()
        assertEquals(
            "the sweep is launched once with the counter store",
            1,
            Regex("launch \\{ runRateLimitCounterSweep\\(counterStore\\) \\}").findAll(text).count(),
        )
    }

    // A source pin, not a behaviour test: the sweep itself is tested on its own; this only keeps main from dropping the launch.
    @Test
    fun `main launches the sign-in attempt sweep`() {
        assertTrue("the source file must exist: ${mainFile.absolutePath}", mainFile.isFile)
        val text = mainFile.readText()
        assertEquals(
            "the sweep is launched once with the account store's attempt store",
            1,
            Regex("launch \\{ runSigninAttemptSweep\\(accountStore\\.attempts\\) \\}").findAll(text).count(),
        )
    }

    // A source pin, not a behaviour test: the lookup the internal listener answers with is the box PUBLIC key of the
    // stored keys, asked from the account store, and the wrapped private key is never named in this file. The lookup
    // itself is tested against a real store in SyncApiMainKeyLookupTest.
    @Test
    fun `main hands the internal listener the box public key lookup and never names the wrapped private key`() {
        assertTrue("the source file must exist: ${mainFile.absolutePath}", mainFile.isFile)
        val text = mainFile.readText()
        val call = "internalModule(tokenStore, serviceKey, pendingSealedStore = pendingSealedStore) { accountStore.keysFor(it)?.boxPubkey }"
        assertEquals("calls that pass the box public key lookup", 1, Regex(Regex.escape(call)).findAll(text).count())
        assertEquals("calls of the internal module", 1, Regex("internalModule\\(").findAll(text).count())
        assertEquals("reads of the stored keys", 1, Regex("keysFor\\(").findAll(text).count())
        assertTrue("the wrapped private key must never appear in the main file", !text.contains("wrappedBoxPrivkey"))
    }

    // A source pin: main asks for the proxy-list start notice once, and reads the admin switch once for it.
    @Test
    fun `main asks for the proxy list notice once and reads the admin switch`() {
        assertTrue("the source file must exist: ${mainFile.absolutePath}", mainFile.isFile)
        val text = mainFile.readText()
        assertEquals(
            "the notice is asked once with the list and the switch",
            1,
            Regex(Regex.escape("proxyListNotice(config.trustedProxies, limitsOn)")).findAll(text).count(),
        )
        assertEquals("the admin switch is read once", 1, Regex(Regex.escape("rateLimitsEnabled()")).findAll(text).count())
    }

    // A source pin: the store the intake route writes to is built from the real database, once, and passed in
    // the internal module call pinned above. The behaviour is tested in PendingSealedIntakeRouteTest.
    @Test
    fun `main builds the pending-sealed store once from the database`() {
        assertTrue("the source file must exist: ${mainFile.absolutePath}", mainFile.isFile)
        val text = mainFile.readText()
        assertEquals("stores built", 1, Regex("PendingSealedStore\\(db\\)").findAll(text).count())
        assertEquals("names of the store: its declaration, the argument name and the argument", 3, Regex("pendingSealedStore\\b").findAll(text).count())
    }

    // A source pin: main launches the session purge sweep once.
    @Test
    fun `main launches the session purge sweep`() {
        assertTrue("the source file must exist: ${mainFile.absolutePath}", mainFile.isFile)
        val text = mainFile.readText()
        assertEquals(
            "the sweep is launched once with the token store",
            1,
            Regex("launch \\{ runSessionPurgeSweep\\(tokenStore\\) \\}").findAll(text).count(),
        )
    }
}
