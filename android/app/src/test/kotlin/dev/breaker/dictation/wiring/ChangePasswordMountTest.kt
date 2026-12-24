package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AuthFailure
import dev.breaker.dictation.auth.client.AuthFailureReason
import dev.breaker.dictation.auth.client.AuthHttp
import dev.breaker.dictation.auth.client.AuthHttpReply
import dev.breaker.dictation.auth.client.AuthHttpRequest
import dev.breaker.dictation.auth.client.LostResultsNotAccepted
import dev.breaker.dictation.auth.client.WaitingCopiesFailure
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.port.AuthService
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import java.io.IOException
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The change-password changer decision, over a real root built the way the rekey root test builds one, and over a
 * service that is not the server service. The mount itself needs an Activity, so only the decision is tested here,
 * with the question the changer asks the server when the step before the change stops.
 */
class ChangePasswordMountTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")
    private val address = "https://example.test"
    private val crypto = HrFakeCrypto()

    /** The paths the auth service asks for after the sign-in, in order. */
    private val asked = mutableListOf<String>()
    private var devicesReply: () -> AuthHttpReply = { AuthHttpReply(401, ByteArray(0)) }
    private var changeStatus = 200

    /** A service that is not the server service: every call is refused by the fake, so nothing reaches a server. */
    private class PwdOtherAuth : AuthService {
        override fun register(username: String, password: CharArray): AuthSession = throw IllegalStateException("not used")

        override fun login(username: String, password: CharArray): AuthSession = throw IllegalStateException("not used")

        override fun logout() {}

        override fun currentSession(): AuthSession? = null
    }

    private fun root(http: AuthHttp = keysSettlingHttp(hrLoginHttp(), 3)): BreakerCompositionRoot {
        val built = BreakerCompositionRoot(
            filesDir = tmp.root,
            historyStore = RecordingHistoryStore(),
            serviceController = DictationServiceController(FakePermission(), FakeLauncher()),
            committer = FakeCommitter(),
            authHttp = { _ -> http },
            keyDerivation = { HrKeyDerivation() },
            keySupplier = { softwareKey },
            exchangeHttp = { _ -> HrHttp { AuthHttpReply(200, ByteArray(0)) } },
            logoutHttp = { _ -> HrHttp { AuthHttpReply(200, ByteArray(0)) } },
            cryptoService = { crypto },
        )
        .also { it.accountChangeGuard = { NoOpAccountChangeGuard() } }
        built.settingsStore.save(AppSettings().copy(serverUrl = address))
        return built
    }

    @Test
    fun `a service that is not the server service has no changer`() {
        assertNull(changerOf(PwdOtherAuth()))
    }

    @Test
    fun `the real root's server service has a changer`() {
        assertNotNull(changerOf(root().authService))
    }

    /** A signed-in root whose server notes each path; the device list and the change answer as a test says. */
    private fun signedInRoot(): BreakerCompositionRoot {
        val inner = keysSettlingHttp(hrLoginHttp(), 3)
        val built = root(
            AuthHttp { request: AuthHttpRequest ->
                val path = request.url.removePrefix(address)
                asked += path
                when (path) {
                    "/v1/auth/devices" -> devicesReply()
                    "/v1/auth/change-password" -> AuthHttpReply(changeStatus, """{"key_version":4}""".toByteArray())
                    else -> inner.send(request)
                }
            },
        )
        built.authService.login("ada", "pw".toCharArray())
        asked.clear()
        return built
    }

    private fun change(built: BreakerCompositionRoot): Int? =
        changerOf(built.authService)!!.changeAccepting("pw".toCharArray(), "new-password".toCharArray(), 0)

    @Test
    fun `a stop on a refused session answers null after a single question and keeps the session`() {
        val built = signedInRoot()
        built.rekey.waiting = { null }

        assertNull("app: a refused session must answer as no session", change(built))
        assertEquals(listOf("/v1/auth/salt", "/v1/auth/devices"), asked)
        assertNotNull("app: the question must not sign the person out", built.authService.currentSession())
    }

    @Test
    fun `a stop stays a stop when the server does not refuse the session`() {
        val built = signedInRoot()
        built.rekey.waiting = { null }
        val replies = listOf<() -> AuthHttpReply>(
            { AuthHttpReply(200, """{"devices":[]}""".toByteArray()) },
            { AuthHttpReply(200, ByteArray(0)) },
            { AuthHttpReply(403, ByteArray(0)) },
            { AuthHttpReply(500, ByteArray(0)) },
            { throw IOException("no answer") },
            { throw IllegalStateException("broken port") },
        )
        for (reply in replies) {
            asked.clear()
            devicesReply = reply
            assertThrows(WaitingCopiesFailure::class.java) { change(built) }
            assertEquals(listOf("/v1/auth/salt", "/v1/auth/devices"), asked)
        }
    }

    @Test
    fun `a stop with the session gone in the meantime answers null and sends no question`() {
        val built = signedInRoot()
        built.rekey.waiting = {
            built.authService.logout()
            null
        }

        assertNull("app: a session that is gone must answer as no session", change(built))
        assertEquals("app: there is no session to ask about", 0, asked.count { it == "/v1/auth/devices" })
    }

    @Test
    fun `any other end of a change asks nothing about the session`() {
        val built = signedInRoot()
        built.rekey.waiting = { 1 }
        assertThrows(LostResultsNotAccepted::class.java) { change(built) }

        built.rekey.waiting = { 0 }
        changeStatus = 401
        val refused = assertThrows(AuthFailure::class.java) { change(built) }
        assertEquals(AuthFailureReason.BAD_CREDENTIALS, refused.reason)

        changeStatus = 200
        assertEquals(4, change(built))
        assertEquals("app: the session must not be asked about", 0, asked.count { it == "/v1/auth/devices" })
    }
}
