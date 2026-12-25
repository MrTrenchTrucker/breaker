package dev.breaker.server.syncapi.accounts

import dev.breaker.server.syncapi.db.TempDatabaseTest
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.server.application.call
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

// How the trusted-proxy list reaches the rate-limit key. The behaviour of the key rule is in XffKeyTest; main() and the
// module need a socket, so their wiring is pinned by source text, the same way SyncApiMainWiringTest pins main.
internal class TrustedProxyWiringTest : TempDatabaseTest() {

    // Gradle runs tests with the module folder as the working directory.
    private val sources = File("src/main/kotlin/dev/breaker/server/syncapi")

    private fun count(file: String, text: String): Int = Regex(Regex.escape(text)).findAll(File(sources, file).readText()).count()

    @Test
    fun `the default key seam hands the peer, every header line and the list to the key rule`() {
        assertEquals(
            "the seam calls xffKey with the configured list",
            1,
            count("accounts/RateLimitCounterStore.kt", "xffKey(call.request.local.remoteAddress, forwardedFor(call), trustedProxies)"),
        )
        assertEquals("every header line is read", 1, count("accounts/RateLimitCounterStore.kt", "getAll(HttpHeaders.XForwardedFor)"))
        assertEquals("no other forwarding header is read", 0, count("accounts/RateLimitCounterStore.kt", "HttpHeaders.Forwarded"))
        assertEquals("no other forwarding header is read", 0, count("accounts/RateLimitCounterStore.kt", "XRealIp"))
    }

    @Test
    fun `the application module builds its counter store with the configured list`() {
        assertEquals(
            "the module passes the list on",
            1,
            count("SyncApiApplication.kt", "RateLimitCounterStore(accountStore.db, accountStore.clock, trustedProxies = trustedProxies)"),
        )
    }

    @Test
    fun `a forged X-Forwarded-For does not move a peer that is not listed, even with a list set`() {
        val temp = openTemp()
        val counters = RateLimitCounterStore(
            temp.db,
            Clock.fixed(Instant.ofEpochMilli(0), ZoneOffset.UTC),
            trustedProxies = parseTrustedProxies("203.0.113.77"),
        )
        val seen = ArrayList<String>()
        runBlocking {
            testApplication {
                application {
                    routing {
                        get("/peer") { call.respondText(counters.peerAddress(call) + "|" + call.request.local.remoteAddress) }
                    }
                }
                seen.add(client.get("/peer") { header("X-Forwarded-For", "1.2.3.4") }.bodyAsText())
            }
        }
        val parts = seen.single().split("|")
        assertEquals("sync-api: the key stays the socket peer", parts[1], parts[0])
    }

    // Register, salt and login must share the ONE counter store the module builds with the trusted list: a store built per
    // route would not carry the list, so a forwarded client would be keyed by the proxy on that route.
    @Test
    fun `the register, salt and login routes are built with the shared counter store`() {
        assertEquals("one counter store is built", 1, count("SyncApiApplication.kt", "RateLimitCounterStore("))
        assertEquals("the register route gets it", 1, count("SyncApiApplication.kt", "authRegisterRoute(accountStore, counterStore)"))
        assertEquals("the salt route gets it", 1, count("SyncApiApplication.kt", "authSaltRoute(accountStore, counterStore)"))
        assertEquals("the login route gets it", 1, count("SyncApiApplication.kt", "authLoginRoute(accountStore, tokenStore, counterStore)"))
    }

    // Only the login route counts an IPv6 address by its /64 network; every other route keeps the address as it is.
    @Test
    fun `only the login route counts an IPv6 address by network`() {
        val needle = Regex(Regex.escape("byNetwork = true"))
        val authDir = File(sources, "auth")
        val inAuth = authDir.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".kt") }
            .sumOf { needle.findAll(it.readText()).count() }
        assertEquals("the login route is the one caller that asks for the network key", 1, inAuth)
        val elsewhere = sources.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".kt") && !it.absolutePath.startsWith(authDir.absolutePath) }
            .sumOf { needle.findAll(it.readText()).count() }
        assertEquals("no file outside auth asks for the network key", 0, elsewhere)
        assertEquals("the enforcement passes the flag on", 1, count("auth/RateLimitEnforcement.kt", "peerAddress(call, byNetwork)"))
    }

    // Only salt, sync, older and the model routes go on when their limiter breaks: each of them passes the open rule, and the other routes do not.
    @Test
    fun `only salt, sync, older and the model routes go on when their limiter breaks`() {
        assertEquals("the salt route passes the open rule", 1, count("auth/AuthSaltRoute.kt", "failClosed = false"))
        assertEquals("the sync route passes the open rule", 1, count("transcriptions/SyncRoutes.kt", ".orGoOn(failClosed = false)"))
        assertEquals("the older route passes the open rule", 1, count("transcriptions/OlderRoute.kt", ".orGoOn(failClosed = false)"))
        assertEquals("the model routes pass the open rule, both through one call", 1, count("models/ModelFilesRoute.kt", "failClosed = false"))
        for (file in listOf("auth/AuthLoginRoute.kt", "auth/AuthRegisterRoute.kt", "auth/AuthCompleteResetRoute.kt")) {
            assertEquals("sync-api: $file does not name failClosed", 0, count(file, "failClosed"))
            assertEquals("sync-api: $file does not name orGoOn", 0, count(file, "orGoOn"))
        }
        assertEquals("the closed rule is applied once, in the check", 1, count("auth/RateLimitEnforcement.kt", ".orGoOn(failClosed)"))
        val openRules = sources.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".kt") }
            .sumOf { Regex(Regex.escape("failClosed = false")).findAll(it.readText()).count() }
        assertEquals("sync-api: the open rule is passed at four call sites only", 4, openRules)
    }
}
