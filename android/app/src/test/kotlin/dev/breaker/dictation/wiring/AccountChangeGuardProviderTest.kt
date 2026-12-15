package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AccountChangeGuard
import dev.breaker.dictation.auth.client.AuthFailure
import dev.breaker.dictation.auth.client.AuthFailureReason
import dev.breaker.dictation.auth.client.AuthHttpReply
import dev.breaker.dictation.auth.client.PreviousIdentity
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import java.io.File
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The account-change guard provider on the real root, over the same fakes the hand-off-through-root
 * test uses: the unset provider refuses the sign-in through the existing key-store failure and
 * writes nothing at all, the provider is set once and a second set throws, and a set provider runs
 * exactly once before the keys land. Plain JVM; no Android class is built.
 */
class AccountChangeGuardProviderTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")
    private val address = "https://example.test"
    private val history = RecordingHistoryStore()
    private val loginHttp = hrLoginHttp()
    private val crypto = HrFakeCrypto()
    private val exchangeHttp = HrHttp {
        AuthHttpReply(200, hrExchangeJson(HR_SESSION_TEXT, 3, ByteArray(40) { 9 }).toByteArray())
    }
    private val logoutHttp = HrHttp { AuthHttpReply(200, ByteArray(0)) }

    private fun root(login: HrHttp = loginHttp): BreakerCompositionRoot {
        val built = BreakerCompositionRoot(
            filesDir = tmp.root,
            historyStore = history,
            serviceController = DictationServiceController(FakePermission(), FakeLauncher()),
            committer = FakeCommitter(),
            authHttp = { _ -> keysSettlingHttp(login, 3) },
            keyDerivation = { HrKeyDerivation() },
            keySupplier = { softwareKey },
            exchangeHttp = { _ -> exchangeHttp },
            logoutHttp = { _ -> logoutHttp },
            cryptoService = { crypto },
        )
        built.settingsStore.save(AppSettings().copy(serverUrl = address))
        return built
    }

    /** A guard that records every call and whether the keys file existed when it ran. */
    private inner class RecordingGuard : AccountChangeGuard {
        var beforeStoreCalls = 0
        var lastAccountId: Long? = null
        var keysPresentWhenCalled: Boolean? = null
        override val beforeStoreEntered: Boolean get() = beforeStoreCalls > 0
        override fun beforeStore(newAccountId: Long, previous: PreviousIdentity) {
            beforeStoreCalls += 1
            lastAccountId = newAccountId
            keysPresentWhenCalled = File(tmp.root, "credentials.vault").exists()
        }
        override fun commit() {}
        override fun abandon() {}
    }

    @Test
    fun `the unset provider refuses the sign-in and writes nothing`() {
        val built = root()
        val failure = runCatching {
            built.authService.login("user", "a-very-long-password".toCharArray())
        }.exceptionOrNull()
        assertTrue("guard: the refusal must be an AuthFailure, got $failure", failure is AuthFailure)
        assertEquals(
            "guard: the refusal is the existing key-store failure",
            AuthFailureReason.KEY_STORE_FAILED,
            (failure as AuthFailure).reason,
        )
        assertFalse("guard: no keys file may appear", File(tmp.root, "credentials.vault").exists())
        assertFalse("guard: no session file may appear", File(tmp.root, "session.vault").exists())
        assertFalse(
            "guard: the sign-in marker must not be set, so no clear started",
            File(tmp.root, "signin-clear-marker").exists(),
        )
        assertFalse("guard: no owner may be recorded", File(tmp.root, LocalOwnerFile.FILE_NAME).exists())
        assertTrue("guard: the history must not be touched, calls were ${history.calls}", history.calls.isEmpty())
    }

    @Test
    fun `the provider is set once and a second set throws`() {
        val built = root()
        val first = RecordingGuard()
        built.accountChangeGuard = { first }
        assertSame("guard: the set provider must read back", first, built.accountChangeGuard())
        assertThrows(
            "guard: a second set must throw",
            IllegalStateException::class.java,
        ) { built.accountChangeGuard = { RecordingGuard() } }
        assertSame("guard: the first provider must stand", first, built.accountChangeGuard())
    }

    @Test
    fun `a set provider runs once before the keys land`() {
        val built = root()
        val guard = RecordingGuard()
        built.accountChangeGuard = { guard }
        assertNull("guard: no session before the sign-in", built.authService.currentSession())
        built.authService.login("user", "a-very-long-password".toCharArray())
        assertEquals("guard: the guard must run exactly once", 1, guard.beforeStoreCalls)
        assertEquals("guard: the guard must see the signing-in account", 1L, guard.lastAccountId)
        assertEquals(
            "guard: the keys must not be stored yet when the guard runs",
            false,
            guard.keysPresentWhenCalled,
        )
        assertTrue(
            "guard: the keys must be stored after the sign-in",
            File(tmp.root, "credentials.vault").isFile,
        )
    }

    /** A login http shaped like [hrLoginHttp] but with the account_id field removed from the login reply. */
    private fun noAccountLoginHttp(): HrHttp {
        val salt: String = java.util.Base64.getEncoder().encodeToString(ByteArray(16))
        val saltBody = "{\"salt\":\"$salt\",\"kdf_params\":{\"memory_kib\":65536,\"iterations\":3,\"parallelism\":1},\"kdf_version\":1}"
        val loginBody = "{\"token\":\"tok-1\",\"role\":\"admin\",\"key_version\":0}"
        return HrHttp { url ->
            when {
                url.contains("/v1/auth/salt") -> AuthHttpReply(200, saltBody.toByteArray())
                url.contains("/v1/auth/login") -> AuthHttpReply(200, loginBody.toByteArray())
                else -> AuthHttpReply(200, ByteArray(0))
            }
        }
    }

    @Test
    fun `T8 a sign-in reply with no account id never reaches the guard`() {
        val built = root(noAccountLoginHttp())
        val guard = RecordingGuard()
        built.accountChangeGuard = { guard }
        val failure = runCatching {
            built.authService.login("user", "a-very-long-password".toCharArray())
        }.exceptionOrNull()
        assertTrue("guard: the refusal must be an AuthFailure, got $failure", failure is AuthFailure)
        assertEquals(
            "guard: the refusal is the missing account id",
            AuthFailureReason.ACCOUNT_ID_MISSING,
            (failure as AuthFailure).reason,
        )
        assertEquals("guard: the guard must never run", 0, guard.beforeStoreCalls)
        assertFalse("guard: no keys file may appear", File(tmp.root, "credentials.vault").exists())
        assertFalse(
            "guard: the sign-in marker must not be set",
            File(tmp.root, "signin-clear-marker").exists(),
        )
        assertFalse("guard: no owner may be recorded", File(tmp.root, LocalOwnerFile.FILE_NAME).exists())
    }
}
