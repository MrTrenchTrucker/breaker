package dev.breaker.server.syncapi.auth

import dev.breaker.server.syncapi.accounts.AccountStore
import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Base64

internal class AuthRegisterRouteTest : TempDatabaseTest() {

    private lateinit var temp: TempDatabase
    private lateinit var store: AccountStore

    @Before
    fun setup() {
        temp = openTemp()
        store = AccountFixtures.newStore(temp)
        // Existing route tests register more than one account through the route;
        // keep them passing unchanged: open registration in the fixture. New tests
        // for the closed rule close it themselves.
        runBlocking { store.settings.setRegistrationOpenEnabled(true) }
    }

    // -- helpers -----------------------------------------------------------

    private fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private fun validSalt(): String = b64(ByteArray(16) { 1 })

    private fun validVerifier(): String = b64(ByteArray(32) { 2 })

    private fun registerBody(
        username: String = "alice",
        salt: String = validSalt(),
        memoryKib: Int = 65536,
        iterations: Int = 3,
        parallelism: Int = 1,
        kdfVersion: Int = 1,
        verifier: String = validVerifier(),
    ): String = """{"username":"$username","salt":"$salt","kdf_params":{"memory_kib":$memoryKib,"iterations":$iterations,"parallelism":$parallelism},"kdf_version":$kdfVersion,"auth_verifier":"$verifier"}"""

    // -- happy path --------------------------------------------------------

    @Test
    fun `register happy path returns 201 with username and role`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            val response = client.post("/v1/auth/register") {
                setBody(registerBody())
                contentType(ContentType.Application.Json)
            }
            assertEquals("status", HttpStatusCode.Created, response.status)
            assertEquals("body", """{"username":"alice","role":"admin"}""", response.bodyAsText())
        }
    }

    @Test
    fun `first account is admin`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            val response = client.post("/v1/auth/register") {
                setBody(registerBody("alice"))
                contentType(ContentType.Application.Json)
            }
            assertEquals(HttpStatusCode.Created, response.status)
            assertEquals("""{"username":"alice","role":"admin"}""", response.bodyAsText())
        }
    }

    @Test
    fun `second account is user`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            client.post("/v1/auth/register") {
                setBody(registerBody("alice"))
                contentType(ContentType.Application.Json)
            }
            val response = client.post("/v1/auth/register") {
                setBody(registerBody("bob"))
                contentType(ContentType.Application.Json)
            }
            assertEquals(HttpStatusCode.Created, response.status)
            assertEquals("""{"username":"bob","role":"user"}""", response.bodyAsText())
        }
    }

    @Test
    fun `response content type is json`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            val response = client.post("/v1/auth/register") {
                setBody(registerBody())
                contentType(ContentType.Application.Json)
            }
            assertEquals(
                "content type",
                ContentType.Application.Json,
                response.contentType()?.withoutParameters(),
            )
        }
    }

    // -- kdf_params bounds -------------------------------------------------

    @Test
    fun `kdf_params below floor is refused with 400`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            val response = client.post("/v1/auth/register") {
                setBody(registerBody(memoryKib = 65535))
                contentType(ContentType.Application.Json)
            }
            assertEquals(HttpStatusCode.BadRequest, response.status)
        }
    }

    @Test
    fun `kdf_params above ceiling is refused with 400`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            val response = client.post("/v1/auth/register") {
                setBody(registerBody(memoryKib = 262145))
                contentType(ContentType.Application.Json)
            }
            assertEquals(HttpStatusCode.BadRequest, response.status)
        }
    }

    @Test
    fun `kdf_params iterations below floor is refused with 400`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            val response = client.post("/v1/auth/register") {
                setBody(registerBody(iterations = 2))
                contentType(ContentType.Application.Json)
            }
            assertEquals(HttpStatusCode.BadRequest, response.status)
        }
    }

    @Test
    fun `kdf_params iterations above ceiling is refused with 400`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            val response = client.post("/v1/auth/register") {
                setBody(registerBody(iterations = 11))
                contentType(ContentType.Application.Json)
            }
            assertEquals(HttpStatusCode.BadRequest, response.status)
        }
    }

    @Test
    fun `kdf_params parallelism below floor is refused with 400`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            val response = client.post("/v1/auth/register") {
                setBody(registerBody(parallelism = 0))
                contentType(ContentType.Application.Json)
            }
            assertEquals(HttpStatusCode.BadRequest, response.status)
        }
    }

    @Test
    fun `kdf_params parallelism above ceiling is refused with 400`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            val response = client.post("/v1/auth/register") {
                setBody(registerBody(parallelism = 5))
                contentType(ContentType.Application.Json)
            }
            assertEquals(HttpStatusCode.BadRequest, response.status)
        }
    }

    // -- kdf_version -------------------------------------------------------

    @Test
    fun `kdf_version 2 is refused with 400`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            val response = client.post("/v1/auth/register") {
                setBody(registerBody(kdfVersion = 2))
                contentType(ContentType.Application.Json)
            }
            assertEquals(HttpStatusCode.BadRequest, response.status)
        }
    }

    @Test
    fun `kdf_version 0 is refused with 400`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            val response = client.post("/v1/auth/register") {
                setBody(registerBody(kdfVersion = 0))
                contentType(ContentType.Application.Json)
            }
            assertEquals(HttpStatusCode.BadRequest, response.status)
        }
    }

    // -- verifier length ---------------------------------------------------

    @Test
    fun `verifier 31 bytes is refused with 400`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            val verifier31 = b64(ByteArray(31) { 2 })
            val response = client.post("/v1/auth/register") {
                setBody(registerBody(verifier = verifier31))
                contentType(ContentType.Application.Json)
            }
            assertEquals(HttpStatusCode.BadRequest, response.status)
        }
    }

    @Test
    fun `verifier 33 bytes is refused with 400`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            val verifier33 = b64(ByteArray(33) { 2 })
            val response = client.post("/v1/auth/register") {
                setBody(registerBody(verifier = verifier33))
                contentType(ContentType.Application.Json)
            }
            assertEquals(HttpStatusCode.BadRequest, response.status)
        }
    }

    @Test
    fun `salt 15 bytes is refused with 400`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            val salt15 = b64(ByteArray(15) { 1 })
            val response = client.post("/v1/auth/register") {
                setBody(registerBody(salt = salt15))
                contentType(ContentType.Application.Json)
            }
            assertEquals(HttpStatusCode.BadRequest, response.status)
        }
    }

    @Test
    fun `salt 17 bytes is refused with 400`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            val salt17 = b64(ByteArray(17) { 1 })
            val response = client.post("/v1/auth/register") {
                setBody(registerBody(salt = salt17))
                contentType(ContentType.Application.Json)
            }
            assertEquals(HttpStatusCode.BadRequest, response.status)
        }
    }

    // -- username validation ------------------------------------------------

    @Test
    fun `username with invalid charset is refused with 400`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            val response = client.post("/v1/auth/register") {
                setBody(registerBody(username = "bad name"))
                contentType(ContentType.Application.Json)
            }
            assertEquals(HttpStatusCode.BadRequest, response.status)
        }
    }

    @Test
    fun `username too short is refused with 400`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            val response = client.post("/v1/auth/register") {
                setBody(registerBody(username = ""))
                contentType(ContentType.Application.Json)
            }
            assertEquals(HttpStatusCode.BadRequest, response.status)
        }
    }

    @Test
    fun `username too long is refused with 400`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            val response = client.post("/v1/auth/register") {
                setBody(registerBody(username = "a".repeat(65)))
                contentType(ContentType.Application.Json)
            }
            assertEquals(HttpStatusCode.BadRequest, response.status)
        }
    }

    @Test
    fun `username at max length 64 is accepted`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            val response = client.post("/v1/auth/register") {
                setBody(registerBody(username = "a".repeat(64)))
                contentType(ContentType.Application.Json)
            }
            assertEquals(HttpStatusCode.Created, response.status)
        }
    }

    @Test
    fun `username with underscore dot and dash is accepted`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            val response = client.post("/v1/auth/register") {
                setBody(registerBody(username = "a.b_c-d"))
                contentType(ContentType.Application.Json)
            }
            assertEquals(HttpStatusCode.Created, response.status)
        }
    }

    // -- duplicate username -------------------------------------------------

    @Test
    fun `duplicate username is refused with 409`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            client.post("/v1/auth/register") {
                setBody(registerBody("alice"))
                contentType(ContentType.Application.Json)
            }
            val response = client.post("/v1/auth/register") {
                setBody(registerBody("alice"))
                contentType(ContentType.Application.Json)
            }
            assertEquals(HttpStatusCode.Conflict, response.status)
            assertEquals(
                "error body",
                """{"error":"username_taken","message":"Username already registered"}""",
                response.bodyAsText(),
            )
        }
    }

    @Test
    fun `duplicate username case insensitive is refused with 409`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            client.post("/v1/auth/register") {
                setBody(registerBody("Alice"))
                contentType(ContentType.Application.Json)
            }
            val response = client.post("/v1/auth/register") {
                setBody(registerBody("ALICE"))
                contentType(ContentType.Application.Json)
            }
            assertEquals(HttpStatusCode.Conflict, response.status)
        }
    }

    // ---- the install_code member: accepted and ignored

    private val sentCode = "R".repeat(43)

    private fun withMember(body: String, member: String): String = body.dropLast(1) + ",$member}"

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.postRegister(body: String) =
        client.post("/v1/auth/register") {
            setBody(body)
            contentType(ContentType.Application.Json)
        }

    // Every form of the member that the server's JSON reader takes. An array or a fraction is malformed JSON to it.
    private val memberForms = listOf(
        "\"${"R".repeat(43)}\"", "\"short\"", "\"\"", "\"${"R".repeat(200)}\"", "\"not a code!\"",
        "123", "true", "false", "null", """{"a":1}""",
    )

    @Test
    fun `the first sign-up needs no code and any install_code member changes nothing`() = runBlocking<Unit> {
        for (value in listOf<String?>(null) + memberForms) {
            val empty = AccountFixtures.newStore(openTemp())
            empty.settings.setRegistrationOpenEnabled(false)
            val body = if (value == null) registerBody() else withMember(registerBody(), "\"install_code\":$value")
            testApplication {
                application { routing { authRegisterRoute(empty) } }
                val response = postRegister(body)
                assertEquals("sync-api: status with install_code $value", HttpStatusCode.Created, response.status)
                assertEquals("sync-api: body with install_code $value", """{"username":"alice","role":"admin"}""", response.bodyAsText())
            }
        }
    }

    @Test
    fun `a closed server gives the same 403 for every form of the install_code member and stores nothing`() = runBlocking<Unit> {
        store.settings.setRegistrationOpenEnabled(false)
        testApplication {
            application { routing { authRegisterRoute(store) } }
            assertEquals("sync-api: the first account", HttpStatusCode.Created, postRegister(registerBody("alice")).status)
            for (value in memberForms) {
                val response = postRegister(withMember(registerBody("bob"), "\"install_code\":$value"))
                assertEquals("sync-api: status with install_code $value", HttpStatusCode.Forbidden, response.status)
                assertEquals(
                    "sync-api: body with install_code $value",
                    """{"error":"registration_closed","message":"Registration is closed."}""",
                    response.bodyAsText(),
                )
                assertEquals("sync-api: one account after install_code $value", 1L, AccountFixtures.accountCount(temp))
            }
        }
    }

    @Test
    fun `after the first account the install_code member is tolerated and ignored`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            postRegister(withMember(registerBody("alice"), "\"install_code\":\"$sentCode\""))
            val withJunk = postRegister(withMember(registerBody("bob"), "\"install_code\":\"${"J".repeat(43)}\""))
            val without = postRegister(registerBody("carol"))
            assertEquals("sync-api: a junk code after the first account", HttpStatusCode.Created, withJunk.status)
            assertEquals("sync-api: no code after the first account", HttpStatusCode.Created, without.status)
        }
    }

    @Test
    fun `another unknown member is still refused as an unknown field`() = runBlocking {
        testApplication {
            application { routing { authRegisterRoute(store) } }
            val response = postRegister(withMember(withMember(registerBody(), "\"install_code\":\"$sentCode\""), "\"extra\":1"))
            assertEquals("sync-api: status", HttpStatusCode.BadRequest, response.status)
            assertTrue("sync-api: unknown field", response.bodyAsText().contains("unknown field"))
        }
    }
}
