package dev.breaker.server.syncapi.models

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.handoff.HandoffFixtures
import dev.breaker.server.syncapi.internalModule
import dev.breaker.server.syncapi.syncApiModule
import dev.breaker.server.syncapi.tokens.TokenFixtures
import dev.breaker.server.syncapi.tokens.TokenStore
import dev.breaker.server.syncapi.transcriptions.SyncRouteTestSupport
import io.ktor.client.request.post
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The model routes inside the whole server: open to anyone, on the public listener only, with the server's own limits. */
internal class ModelRoutesWiringTest : ModelRouteTestBase() {

    private lateinit var tokens: TokenStore

    @Before
    fun openTokens() {
        tokens = TokenFixtures.tokenStore(temp, AccountFixtures.fixedClock)
    }

    private fun onPublic(block: suspend ApplicationTestBuilder.() -> Unit) {
        runBlocking {
            testApplication {
                application {
                    syncApiModule(
                        accounts,
                        tokens,
                        SyncRouteTestSupport.newStore(temp),
                        HandoffFixtures.handoffStore(temp, tokens, AccountFixtures.fixedClock),
                        modelsDir = models.toString(),
                    )
                }
                block()
            }
        }
    }

    @Test
    fun `no token and a garbage token both get the manifest and the archive`() {
        writeManifest("{}".toByteArray())
        writeArchive()
        onPublic {
            for (sent in listOf(null, "Bearer garbage", "Basic Og==", "nonsense")) {
                val headers: List<Pair<String, String>> = if (sent == null) emptyList() else listOf("Authorization" to sent)
                val manifest = ask(MANIFEST_PATH, headers = headers)
                assertEquals("sync-api: manifest with $sent", HttpStatusCode.OK, manifest.status)
                assertEquals("sync-api: manifest with $sent body", "{}", manifest.text)
                assertWholeArchive("archive with $sent", ask(FILES_PATH + sha, headers = headers))
            }
        }
    }

    @Test
    fun `the server without a models folder answers 404 and its other routes work`() {
        onPublic {
            models.toFile().delete()
            assertNotFound("manifest", ask(MANIFEST_PATH))
            assertNotFound("archive", ask(FILES_PATH + sha))
            assertEquals("sync-api: health", HttpStatusCode.OK, ask("/health").status)
        }
    }

    // The caller here is one address, whatever the test header says: the server takes the address of the connection.
    @Test
    fun `the limit holds inside the whole server`() {
        writeArchive()
        onPublic {
            repeat(6) { assertWholeArchive("request $it", ask(FILES_PATH + sha, "peer-$it")) }
            assertEquals("sync-api: request 7", HttpStatusCode.TooManyRequests, ask(FILES_PATH + sha, "peer-7").status)
        }
    }

    @Test
    fun `a post to a model route is not taken`() {
        writeManifest("{}".toByteArray())
        writeArchive()
        onPublic {
            for (path in listOf(MANIFEST_PATH, FILES_PATH + sha)) {
                val status = client.post(path).status
                assertTrue("sync-api: post $path gave $status", status in listOf(HttpStatusCode.NotFound, HttpStatusCode.MethodNotAllowed))
            }
        }
    }

    @Test
    fun `the internal listener has no model route`() {
        writeManifest("{}".toByteArray())
        writeArchive()
        runBlocking {
            testApplication {
                application { internalModule(tokens, "test-key") }
                for (path in listOf(MANIFEST_PATH, FILES_PATH + sha)) {
                    assertEquals("sync-api: internal $path", HttpStatusCode.NotFound, ask(path).status)
                }
            }
        }
    }
}
