package dev.breaker.server.syncapi.auth

import dev.breaker.server.syncapi.accounts.RateLimitCounterStore
import dev.breaker.server.syncapi.accounts.networkKey
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.server.application.call
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The address key of the signin routes: the socket peer's network without a counter store, the peer seam with one. */
internal class SigninAddressKeyTest : TempDatabaseTest() {

    private lateinit var temp: TempDatabase

    @Before
    fun openStore() {
        temp = openTemp()
    }

    private fun countersReading(peer: String): RateLimitCounterStore =
        RateLimitCounterStore(temp.db, Clock.fixed(Instant.ofEpochMilli(0), ZoneOffset.UTC), peerOf = { _ -> peer })

    /** The key that [signinAddressKey] gives one request to a route, as text; "null" when it gives null. */
    private fun keyThrough(counters: RateLimitCounterStore?): String {
        var answer = ""
        runBlocking {
            testApplication {
                application {
                    routing {
                        get("/key") { call.respondText(signinAddressKey(call, counters) ?: "null") }
                    }
                }
                answer = client.get("/key").bodyAsText()
            }
        }
        return answer
    }

    @Test
    fun `a route without a counter store answers a non blank key that is the network key of the socket peer`() {
        var answer = ""
        runBlocking {
            testApplication {
                application {
                    routing {
                        get("/key") {
                            val key = signinAddressKey(call, null)
                            val socket = networkKey(call.request.local.remoteAddress)
                            call.respondText((key ?: "null") + "|" + socket)
                        }
                    }
                }
                answer = client.get("/key").bodyAsText()
            }
        }
        val parts = answer.split("|")
        assertEquals("sync-api: the answer holds the key and the network key", 2, parts.size)
        assertTrue("sync-api: the key without a counter store is not null", parts[0] != "null")
        assertTrue("sync-api: the key without a counter store is not blank", parts[0].isNotBlank())
        assertEquals("sync-api: the key is the network key of the socket peer", parts[1], parts[0])
    }

    @Test
    fun `a counter store that reads an IPv6 peer answers its 64 bit network with the fixed text`() {
        assertEquals("sync-api: the IPv6 peer key", "2001:db8:1:2::/64", keyThrough(countersReading("2001:db8:1:2:3:4:5:6")))
    }

    @Test
    fun `a counter store that reads an IPv4 peer answers the address as it is`() {
        assertEquals("sync-api: the IPv4 peer key", "198.51.100.7", keyThrough(countersReading("198.51.100.7")))
    }
}
